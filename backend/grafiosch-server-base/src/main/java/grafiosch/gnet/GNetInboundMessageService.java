package grafiosch.gnet;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.entities.GNetMessage;
import grafiosch.entities.GNetMessageAnswer;
import grafiosch.gnet.handler.GNetCoolingOffService;
import grafiosch.gnet.handler.GNetMessageContext;
import grafiosch.gnet.handler.GNetMessageHandler;
import grafiosch.gnet.handler.GNetMessageHandlerRegistry;
import grafiosch.gnet.handler.HandlerResult;
import grafiosch.gnet.m2m.model.GNetPublicDTO;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.m2m.GNetMessageHelper;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GNetMessageAnswerJpaRepository;
import grafiosch.repository.GlobalparametersJpaRepository;
import tools.jackson.databind.ObjectMapper;

/**
 * Authenticates and dispatches incoming GTNet machine-to-machine (M2M) messages.
 *
 * <p>
 * Serves as the entry point behind {@code GNetM2MResource}, keeping handler-registry wiring out of
 * {@code GNetJpaRepositoryImpl} so the repository no longer forms a circular dependency with message handlers.
 * </p>
 */
@Service
public class GNetInboundMessageService {

  private static final Logger log = LoggerFactory.getLogger(GNetInboundMessageService.class);

  private final GNetJpaRepository gnetJpaRepository;
  private final GNetMessageAnswerJpaRepository gnetMessageAnswerJpaRepository;
  private final GlobalparametersJpaRepository globalparametersJpaRepository;
  private final GNetMessageHandlerRegistry handlerRegistry;
  private final GNetMessageCodeRegistry messageCodeRegistry;
  private final GNetEnvelopeValidator envelopeValidator;
  private final GNetIdempotencyService idempotencyService;
  private final GNetCoolingOffService coolingOffService;
  private final GNetRequestBudgetService requestBudgetService;
  private final GNetDomainService domainService;
  private final GNetPeerStateSyncService peerStateSyncService;
  private final ObjectMapper objectMapper;

  public GNetInboundMessageService(GNetJpaRepository gnetJpaRepository,
      GNetMessageAnswerJpaRepository gnetMessageAnswerJpaRepository,
      GlobalparametersJpaRepository globalparametersJpaRepository, @Lazy GNetMessageHandlerRegistry handlerRegistry,
      GNetMessageCodeRegistry messageCodeRegistry, GNetEnvelopeValidator envelopeValidator,
      GNetIdempotencyService idempotencyService, GNetCoolingOffService coolingOffService,
      GNetRequestBudgetService requestBudgetService, GNetDomainService domainService,
      GNetPeerStateSyncService peerStateSyncService, ObjectMapper objectMapper) {
    this.gnetJpaRepository = gnetJpaRepository;
    this.gnetMessageAnswerJpaRepository = gnetMessageAnswerJpaRepository;
    this.globalparametersJpaRepository = globalparametersJpaRepository;
    this.handlerRegistry = handlerRegistry;
    this.messageCodeRegistry = messageCodeRegistry;
    this.envelopeValidator = envelopeValidator;
    this.idempotencyService = idempotencyService;
    this.coolingOffService = coolingOffService;
    this.requestBudgetService = requestBudgetService;
    this.domainService = domainService;
    this.peerStateSyncService = peerStateSyncService;
    this.objectMapper = objectMapper;
  }

  /**
   * Validates the authentication token from an incoming M2M request.
   *
   * <p>
   * Compares the provided token against the {@code tokenThis} generated and sent to the remote domain during handshake,
   * or against {@code tokenThisPrevious} while a token-refresh overlap window is still active. If the tokens do not
   * match or the domain is unknown, throws {@link SecurityException} (mapped to HTTP 401 Unauthorized).
   * </p>
   *
   * @param sourceDomain the domain URL from the incoming message
   * @param authToken    the token from the Authorization header
   * @throws SecurityException if the token is invalid or missing
   */
  public void validateIncomingToken(String sourceDomain, String authToken) {
    if (authToken == null || authToken.isBlank()) {
      throw new SecurityException("Missing authentication token");
    }

    GNet remoteGNet = findPeerByDomain(sourceDomain);
    if (remoteGNet == null) {
      // The domain is caller-supplied; logging it verbatim would echo arbitrary text into the log.
      throw new SecurityException("Unknown source domain");
    }

    GNetConfig gnetConfig = remoteGNet.getGnetConfig();
    if (gnetConfig == null) {
      throw new SecurityException("Invalid authentication token");
    }
    if (tokenMatches(gnetConfig.getTokenThis(), authToken)) {
      return;
    }
    // A peer whose token refresh response was lost still holds the token we replaced. Accepting it for the bounded
    // overlap window is what lets that peer reach us at all, so that a retry can complete the rotation. The peer is
    // named by its id rather than by the caller-supplied domain, which must not be echoed into the log.
    if (gnetConfig.isPreviousTokenValid(GNetTime.now()) && tokenMatches(gnetConfig.getTokenThisPrevious(), authToken)) {
      log.warn("Peer {} authenticated with the superseded token; its token refresh has not completed",
          remoteGNet.getIdGNet());
      return;
    }
    throw new SecurityException("Invalid authentication token");
  }

  /**
   * Processes an incoming GTNet message and returns the appropriate response envelope.
   *
   * <p>
   * Validates the envelope, synchronizes the peer's published state for authenticated messages, handles idempotent
   * redeliveries, enforces cooling-off periods and daily request budgets, and delegates business handling to the
   * registered {@link GNetMessageHandler}.
   * </p>
   *
   * @param me the incoming message envelope
   * @return the response envelope to send back to the caller
   * @throws Exception if message processing fails
   */
  public MessageEnvelope getMsgResponse(MessageEnvelope me) throws Exception {
    GNet myGNet = gnetJpaRepository
        .getReferenceById(GNetMessageHelper.getGNetMyEntryIDOrThrow(globalparametersJpaRepository));

    GNetMessageCode messageCode = messageCodeRegistry.getByValue(me.messageCode);
    if (messageCode == null) {
      log.warn("Unknown message code received: {}", me.messageCode);
      return buildErrorResponse(myGNet, "UNKNOWN_MESSAGE_CODE", "Unknown message code: " + me.messageCode);
    }

    if (!handlerRegistry.hasHandler(me.messageCode)) {
      log.warn("No handler registered for message code: {}", messageCode);
      return buildErrorResponse(myGNet, "NO_HANDLER", "No handler for message code: " + messageCode);
    }

    GNet remoteGNet = findPeerByDomain(me.sourceDomain);

    // The envelope is bounded before anything is synchronized, charged or stored, so an over-long text, an over-sized
    // payload, an implausible timestamp or a correlation that points at another peer is a protocol rejection the
    // sender can read rather than a DataException and an HTTP 500 out of the persistence layer.
    var envelopeViolation = envelopeValidator.validate(me, remoteGNet);
    if (envelopeViolation.isPresent()) {
      var violation = envelopeViolation.get();
      log.warn("Rejected envelope of code {} from peer {}: {}", me.messageCode,
          remoteGNet != null ? remoteGNet.getIdGNet() : null, violation.errorMsgCode());
      return buildErrorResponse(myGNet, violation.errorMsgCode(), violation.reason());
    }

    // Synchronize the peer's published state only for a message whose token was validated. The first handshake is the
    // one code that reaches this point unauthenticated, and anybody may name an existing domain in it, so its envelope
    // must not be allowed to rewrite that peer's online state, capabilities, limits or entity settings.
    if (remoteGNet != null && !isUnauthenticatedCode(me.messageCode)) {
      peerStateSyncService.updateRemoteGNetFromEnvelope(remoteGNet, me);
    }

    // A delivery we have already processed is answered from what the first one produced. It comes before the
    // cooling-off check and the budget charge on purpose: a repeat must repeat no side effect and no charge, and it
    // must not be judged against a cooling-off period that the original processing itself established. The status
    // synchronization above stays in front of it, because it is idempotent and recording that the peer is reachable is
    // correct for a repeat too.
    boolean duplicateDelivery = false;
    if (!isUnauthenticatedCode(me.messageCode)) {
      var previousDelivery = idempotencyService.findPreviousDelivery(remoteGNet, me);
      if (previousDelivery.isPresent()) {
        duplicateDelivery = true;
        if (!idempotencyService.prefersReprocessing(me.messageCode)) {
          log.info("Message {} from {} was already delivered, answering from the stored outcome", messageCode,
              me.sourceDomain);
          return addServerBusyToResponse(
              idempotencyService.replayOutcome(myGNet, previousDelivery.get(), me.messageCode), myGNet);
        }
        log.info("Message {} from {} was already delivered, re-running it as a side-effect-free query", messageCode,
            me.sourceDomain);
      }
    }

    MessageEnvelope guardRefusal = checkCoolingOffAndBudget(myGNet, remoteGNet, me, duplicateDelivery);
    if (guardRefusal != null) {
      return guardRefusal;
    }

    return dispatchToHandler(myGNet, remoteGNet, me, messageCode);
  }

  private MessageEnvelope checkCoolingOffAndBudget(GNet myGNet, GNet remoteGNet, MessageEnvelope me,
      boolean duplicateDelivery) {
    var coolingOffPeriod = coolingOffService.findActive(remoteGNet, me.messageCode);
    if (coolingOffPeriod.isPresent()) {
      var period = coolingOffPeriod.get();
      GNetMessage refusal = new GNetMessage(remoteGNet.getIdGNet(), GNetTime.now(), SendReceivedType.ANSWER.getValue(),
          null, period.responseCode().getValue(),
          "Cooling-off period active: " + period.remainingDays() + " day(s) remaining", null);
      refusal.setErrorMsgCode("COOLING_OFF_ACTIVE");
      return new MessageEnvelope(myGNet, refusal);
    }

    // Charge the request against the daily budget we grant this peer, before the rules are evaluated so that an
    // auto-answer rule reading dailyCount sees the request it is deciding about. A repeat of a delivery already
    // charged is not charged again, whether it is replayed or re-run.
    if (!duplicateDelivery && !requestBudgetService.chargeIncoming(remoteGNet, myGNet, me.messageCode)) {
      GNetMessage refusal = new GNetMessage(remoteGNet.getIdGNet(), GNetTime.now(), SendReceivedType.ANSWER.getValue(),
          null, GNetCoreMessageCode.GT_NET_DAILY_REQUEST_LIMIT_EXCEEDED_S.getValue(),
          "Daily request limit of " + myGNet.getDailyRequestLimit() + " reached", null);
      refusal.setErrorMsgCode("DAILY_LIMIT_EXCEEDED");
      return new MessageEnvelope(myGNet, refusal);
    }
    return null;
  }

  private MessageEnvelope dispatchToHandler(GNet myGNet, GNet remoteGNet, MessageEnvelope me,
      GNetMessageCode messageCode) throws Exception {
    List<GNetMessageAnswer> autoResponseRules = gnetMessageAnswerJpaRepository
        .findByRequestMsgCodeOrderByPriority(me.messageCode);
    GNetMessageContext context = new GNetMessageContext(myGNet, remoteGNet, me, autoResponseRules, objectMapper);
    GNetMessageHandler handler = handlerRegistry.getHandler(me.messageCode);
    HandlerResult<GNetMessage, MessageEnvelope> result = handler.handle(context);

    return switch (result) {
    case HandlerResult.ImmediateResponse(var response) -> addServerBusyToResponse((MessageEnvelope) response, myGNet);
    case HandlerResult.AwaitingManualResponse(var _) -> {
      log.info("Message {} from {} awaiting manual response", messageCode, me.sourceDomain);
      yield buildDeferredResponse(myGNet);
    }
    case HandlerResult.NoResponseNeeded() -> buildAckResponse(myGNet);
    case HandlerResult.ProcessingError(var errorCode, var message) -> {
      log.error("Error processing message {}: {} - {}", messageCode, errorCode, message);
      yield buildErrorResponse(myGNet, errorCode, message);
    }
    };
  }

  private MessageEnvelope addServerBusyToResponse(MessageEnvelope response, GNet myGNet) {
    if (response != null) {
      response.serverBusy = myGNet.isServerBusy();
      if (response.sourceGNet == null) {
        response.sourceGNet = new GNetPublicDTO(myGNet);
      }
    }
    return response;
  }

  private MessageEnvelope buildErrorResponse(GNet myGNet, String errorCode, String message) {
    GNetMessage errorMsg = new GNetMessage(null, GNetTime.now(), SendReceivedType.ANSWER.getValue(), null,
        GNetCoreMessageCode.GT_NET_ERROR_S.getValue(), message, null);
    errorMsg.setErrorMsgCode(errorCode);
    return new MessageEnvelope(myGNet, errorMsg);
  }

  private MessageEnvelope buildAckResponse(GNet myGNet) {
    GNetMessage ackMsg = new GNetMessage(null, GNetTime.now(), SendReceivedType.ANSWER.getValue(), null,
        GNetCoreMessageCode.GT_NET_ACK_S.getValue(), null, null);
    return new MessageEnvelope(myGNet, ackMsg);
  }

  private MessageEnvelope buildDeferredResponse(GNet myGNet) {
    GNetMessage deferredMsg = new GNetMessage(null, GNetTime.now(), SendReceivedType.ANSWER.getValue(), null,
        GNetCoreMessageCode.GT_NET_DEFERRED_S.getValue(), null, null);
    return new MessageEnvelope(myGNet, deferredMsg);
  }

  /**
   * Whether a message code reaches {@code getMsgResponse} without a validated token. Only the first handshake does,
   * because the caller has no token yet; every other code passed {@code validateIncomingToken} in the M2M resource.
   */
  private boolean isUnauthenticatedCode(byte messageCode) {
    return messageCode == GNetCoreMessageCode.GT_NET_FIRST_HANDSHAKE_SEL_RR_S.getValue();
  }

  /**
   * Finds the peer entry for a domain supplied by a caller. The stored value is matched as it is first, so entries
   * written before domains were canonicalized keep resolving, and only then by canonical form.
   */
  private GNet findPeerByDomain(String domain) {
    if (domain == null || domain.isBlank()) {
      return null;
    }
    GNet peer = gnetJpaRepository.findByDomainRemoteName(domain);
    if (peer != null) {
      return peer;
    }
    String canonical = domainService.canonicalize(domain);
    return canonical == null || canonical.equals(domain) ? null : gnetJpaRepository.findByDomainRemoteName(canonical);
  }

  private static boolean tokenMatches(String expectedToken, String authToken) {
    return expectedToken != null && MessageDigest.isEqual(expectedToken.getBytes(StandardCharsets.UTF_8),
        authToken.getBytes(StandardCharsets.UTF_8));
  }
}
