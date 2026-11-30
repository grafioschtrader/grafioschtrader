package grafiosch.gnet.handler;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Autowired;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.entities.GNetMessage;
import grafiosch.entities.GNetMessage.GNetMessageParam;
import grafiosch.gnet.GNetGrantService;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.GNetTime;
import grafiosch.gnet.IExchangeKindType;
import grafiosch.gnet.IExchangeSyncTrigger;
import grafiosch.gnet.SendReceivedType;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.repository.GNetConfigJpaRepositoryBase;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GNetMessageJpaRepositoryBase;
import grafiosch.repository.GlobalparametersJpaRepository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Abstract base class providing common functionality for GTNet message handlers.
 *
 * Provides utility methods for:
 * <ul>
 * <li>Storing incoming messages</li>
 * <li>Building response envelopes</li>
 * <li>Converting between POJOs and parameter maps</li>
 * </ul>
 *
 * Subclasses should typically extend the more specialized {@link AbstractRequestHandler} or
 * {@link AbstractAnnouncementHandler} instead of this class directly.
 */
public abstract class AbstractGNetMessageHandler implements GNetMessageHandler {

  @Autowired
  protected ObjectMapper objectMapper;

  @Autowired
  protected GNetJpaRepository gnetJpaRepository;

  @Autowired
  protected GNetConfigJpaRepositoryBase gnetConfigJpaRepository;

  @Autowired
  protected GNetMessageJpaRepositoryBase gnetMessageJpaRepository;

  @Autowired
  protected GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  protected GNetGrantService grantService;

  /**
   * Present only when the application has something to synchronise after an exchange has been agreed. A second handler
   * bean for the same message code would be refused by the handler registry, so this seam is a bean rather than an
   * overridable method.
   */
  @Autowired(required = false)
  protected IExchangeSyncTrigger exchangeSyncTrigger;

  /**
   * Stores the incoming message in the database, or returns the row a previous delivery of the same message already
   * created.
   *
   * <p>
   * A redelivery is a normal event rather than an edge case: both delivery tasks re-send the same persisted
   * {@code GNetMessage} and the envelope carries its id unchanged, so a retry after a lost response is byte-identical.
   * {@code uk_g_net_message_source} makes a second insert a constraint violation, so the lookup comes first. Most
   * duplicates never reach a handler at all — they are answered from the stored outcome before dispatch — but a query
   * handler that is safe to re-run does reach this point, and must not insert again.
   * </p>
   *
   * <p>
   * A message that names a local one as what it answers is threaded under it. That is what makes the visibility of the
   * conversation apply to it: an inbound admin message used to be stored with {@code replyTo == null} whatever the peer
   * said it was answering, so a reply into an {@code ADMIN_ONLY} thread was stored with whatever visibility byte the
   * peer had chosen. The id is not taken on trust — the envelope validator has already resolved it against a local
   * message of this same peer, so it cannot thread under another peer's conversation.
   * </p>
   *
   * @param context the message context
   * @return the persisted GNetMessage entity, existing or new
   */
  protected GNetMessage storeIncomingMessage(GNetMessageContext context) {
    Integer idGNet = context.getRemoteGNet() != null ? context.getRemoteGNet().getIdGNet() : null;

    Optional<GNetMessage> alreadyStored = findPreviousDelivery(idGNet, context.getIdSourceGNetMessage());
    if (alreadyStored.isPresent()) {
      return alreadyStored.get();
    }

    GNetMessage message = new GNetMessage(idGNet, context.getTimestamp(), SendReceivedType.RECEIVED.getValue(),
        context.getReplyToSourceId(), context.getMessageCodeValue(), context.getMessage(), context.getParams());
    message.setIdSourceGNetMessage(context.getIdSourceGNetMessage());
    // The visibility the peer proposes. saveMsg overrides it when the thread it joins is ADMIN_ONLY.
    message.setVisibilityValue(context.getVisibility());

    return gnetMessageJpaRepository.saveMsg(message);
  }

  /**
   * The row an earlier delivery of the same message created, if there is one.
   *
   * @param idGNet               the peer the message came from, null when the peer is not known yet
   * @param idSourceGNetMessage the message id the sender assigned
   * @return the earlier row, empty when this is the first delivery or the identity is incomplete
   */
  protected Optional<GNetMessage> findPreviousDelivery(Integer idGNet, Integer idSourceGNetMessage) {
    if (idGNet == null || idSourceGNetMessage == null) {
      return Optional.empty();
    }
    return gnetMessageJpaRepository.findByIdGNetAndSendRecvAndIdSourceGNetMessage(idGNet,
        SendReceivedType.RECEIVED.getValue(), idSourceGNetMessage);
  }

  /**
   * Stores a response message in the database.
   *
   * @param context        the message context
   * @param responseCode   the response message code
   * @param message        optional text message
   * @param params         response parameters
   * @param replyToMessage the original request message this responds to
   * @return the persisted response GNetMessage entity
   */
  protected GNetMessage storeResponseMessage(GNetMessageContext context, GNetMessageCode responseCode, String message,
      Map<String, GNetMessageParam> params, GNetMessage replyToMessage) {
    Integer idGNet = context.getRemoteGNet() != null ? context.getRemoteGNet().getIdGNet() : null;

    GNetMessage responseMsg = new GNetMessage(idGNet, GNetTime.now(), SendReceivedType.SEND.getValue(),
        replyToMessage != null ? replyToMessage.getIdGNetMessage() : null, responseCode.getValue(), message, params);

    return gnetMessageJpaRepository.saveMsg(responseMsg);
  }

  /**
   * Creates a response envelope for sending back to the caller.
   *
   * @param context     the message context
   * @param responseMsg the response message entity
   * @return the MessageEnvelope ready for transmission
   */
  protected MessageEnvelope createResponseEnvelope(GNetMessageContext context, GNetMessage responseMsg) {
    return new MessageEnvelope(context.getMyGNet(), responseMsg);
  }

  /**
   * Creates a response envelope with a JSON payload.
   *
   * @param context     the message context
   * @param responseMsg the response message entity
   * @param payload     object to serialize as JSON payload
   * @return the MessageEnvelope with payload
   */
  protected MessageEnvelope createResponseEnvelopeWithPayload(GNetMessageContext context, GNetMessage responseMsg,
      Object payload) {
    MessageEnvelope envelope = createResponseEnvelope(context, responseMsg);
    envelope.payload = objectMapper.convertValue(payload, JsonNode.class);
    return envelope;
  }

  /**
   * Converts a POJO to a parameter map for message storage.
   *
   * @param pojo the object to convert
   * @return map of parameter names to GNetMessageParam values
   */
  protected Map<String, GNetMessageParam> convertPojoToParamMap(Object pojo) {
    Map<String, String> stringMap = objectMapper.convertValue(pojo, new TypeReference<Map<String, String>>() {
    });
    Map<String, GNetMessageParam> paramMap = new HashMap<>();
    for (Map.Entry<String, String> entry : stringMap.entrySet()) {
      paramMap.put(entry.getKey(), new GNetMessageParam(entry.getValue()));
    }
    return paramMap;
  }

  /**
   * Updates the GTNet entity for the remote server.
   *
   * @param remoteGNet the remote GTNet entity to update
   * @return the updated entity
   */
  protected GNet saveRemoteGNet(GNet remoteGNet) {
    return gnetJpaRepository.save(remoteGNet);
  }

  /**
   * Updates the GNetConfig entity for the remote server.
   *
   * @param gnetConfig the GNetConfig entity to update
   * @return the updated entity
   */
  protected GNetConfig saveGNetConfig(GNetConfig gnetConfig) {
    return gnetConfigJpaRepository.save(gnetConfig);
  }

  /**
   * Schedules the exchange configuration synchronisation after a data exchange has been agreed.
   *
   * <p>
   * Called from both sides of the negotiation, so a freshly accepted pair holds its supplier-detail rows without
   * waiting for the next daily run. Does nothing when the application publishes no {@link IExchangeSyncTrigger}, which
   * is the case for the library stack.
   * </p>
   *
   * @param context the message context of the accepted exchange
   */
  protected void triggerExchangeSyncTask(GNetMessageContext context) {
    if (exchangeSyncTrigger != null) {
      exchangeSyncTrigger.scheduleExchangeSync(context == null ? null : context.getRemoteGNet());
    }
  }

  /**
   * Records that the peer sent more than the entity's {@code maxLimit} allows.
   *
   * <p>
   * The counter saturates at 99 and is what {@link #isBlockedByRequestViolations(GNetMessageContext)} reads, so a peer
   * that keeps overshooting eventually stops being served until an administrator resets it. Call it once per refused
   * request, never per over-limit element.
   * </p>
   *
   * @param context the message context of the incoming request
   */
  protected void recordLimitViolation(GNetMessageContext context) {
    if (context.getRemoteGNet() == null || context.getRemoteGNet().getGnetConfig() == null) {
      return;
    }
    GNetConfig gnetConfig = context.getRemoteGNet().getGnetConfig();
    gnetConfig.incrementRequestViolationCount();
    gnetConfigJpaRepository.save(gnetConfig);
  }

  /**
   * Whether the peer holds an accepted, unrevoked grant for this exchange kind.
   *
   * <p>
   * Callers apply this directly after their own accept-flag check. The accept flag says whether this instance serves
   * the kind at all; the grant says whether it serves it to <em>this</em> peer. Both are required, and a missing grant
   * is answered with the code's own refusal where it has one, otherwise as a {@code ProcessingError} carrying
   * {@link GNetGrantService#NO_GRANT}, which reaches the peer as {@code GT_NET_ERROR_S}.
   * </p>
   *
   * @param context the message context of the incoming request
   * @param kind    the exchange kind being asked for
   * @return true when the peer may be served this kind
   */
  protected boolean hasExchangeGrant(GNetMessageContext context, IExchangeKindType kind) {
    return grantService.hasGrant(context.getRemoteGNet(), kind);
  }

  /**
   * Whether the peer holds a grant for at least one syncable kind, which is what a request covering every kind at once
   * needs.
   *
   * @param context the message context of the incoming request
   * @return true when at least one syncable kind is granted to this peer
   */
  protected boolean hasAnyExchangeGrant(GNetMessageContext context) {
    return grantService.hasAnyGrant(context.getRemoteGNet());
  }

  /**
   * The refusal for a peer without a grant, in the shape every handler without a dedicated refusal code uses.
   *
   * @param kind the exchange kind that was asked for, may be null for a request covering every kind
   * @return the processing error that becomes {@code GT_NET_ERROR_S} with {@link GNetGrantService#NO_GRANT}
   */
  protected HandlerResult<GNetMessage, MessageEnvelope> noGrantResult(IExchangeKindType kind) {
    return new HandlerResult.ProcessingError<>(GNetGrantService.NO_GRANT,
        "No accepted data exchange for " + (kind == null ? "any syncable kind" : kind.name()));
  }

  /**
   * Reports whether the remote server has run up so many request violations that its requests are no longer served.
   *
   * A violation is recorded by {@link GNetConfig#incrementRequestViolationCount()} whenever the remote exceeds the
   * max_limit configured for an exchange kind. The counter saturates at 99 and is compared against the global parameter
   * <code>g.max.limit.request.exceeded.count</code> (default 20). Once the threshold is reached the remote stays
   * refused until an administrator resets the counter through the GTNet configuration dialog, which is why
   * {@link GNetConfig#requestViolationCount} is updatable.
   *
   * Callers apply this guard directly after their own accept check and answer with the limit-exceeded code of their
   * exchange kind, without incrementing the counter any further.
   *
   * @param context the message context of the incoming request
   * @return true when the remote is over its violation budget and the request must not be served
   */
  protected boolean isBlockedByRequestViolations(GNetMessageContext context) {
    if (context.getRemoteGNet() == null || context.getRemoteGNet().getGnetConfig() == null) {
      return false;
    }
    Byte violations = context.getRemoteGNet().getGnetConfig().getRequestViolationCount();
    return violations != null && violations >= globalparametersJpaRepository.getMaxLimitExceededCount();
  }
}
