package grafiosch.gnet;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import grafiosch.common.DataHelper;
import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.entities.GNetMessage;
import grafiosch.entities.GNetMessage.GNetMessageParam;
import grafiosch.exceptions.DataViolationException;
import grafiosch.gnet.m2m.model.GNetPublicDTO;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.gnet.model.msg.FirstHandshakeMsg;
import grafiosch.m2m.client.BaseDataClient;
import grafiosch.m2m.client.BaseDataClient.SendResult;
import grafiosch.repository.GNetConfigJpaRepository;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GNetMessageJpaRepository;
import grafiosch.repository.GlobalparametersJpaRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Handles outbound M2M message delivery to GTNet peers, including implicit first handshakes, optimistic token rotation
 * with rollback on rejection, delivery status tracking, and peer state synchronization from responses.
 */
@Service
public class GNetPeerTransportService {

  private static final Logger log = LoggerFactory.getLogger(GNetPeerTransportService.class);

  /** The inbound token of a peer and its overlap predecessor, captured before a refresh rotates them. */
  public record InboundTokenState(String tokenThis, String tokenThisPrevious, LocalDateTime previousValidUntil) {
  }

  private final GNetJpaRepository gnetJpaRepository;
  private final GNetConfigJpaRepository gnetConfigJpaRepository;
  private final GNetMessageJpaRepository gnetMessageJpaRepository;
  private final GlobalparametersJpaRepository globalparametersJpaRepository;
  private final BaseDataClient baseDataClient;
  private final GNetTokenRotationService tokenRotationService;
  private final GNetRequestBudgetService requestBudgetService;
  private final GNetPeerStateSyncService peerStateSyncService;
  private final GNetMessageParamMapper paramMapper;
  private final ObjectMapper objectMapper;

  public GNetPeerTransportService(GNetJpaRepository gnetJpaRepository, GNetConfigJpaRepository gnetConfigJpaRepository,
      GNetMessageJpaRepository gnetMessageJpaRepository, GlobalparametersJpaRepository globalparametersJpaRepository,
      BaseDataClient baseDataClient, GNetTokenRotationService tokenRotationService,
      GNetRequestBudgetService requestBudgetService, GNetPeerStateSyncService peerStateSyncService,
      GNetMessageParamMapper paramMapper, ObjectMapper objectMapper) {
    this.gnetJpaRepository = gnetJpaRepository;
    this.gnetConfigJpaRepository = gnetConfigJpaRepository;
    this.gnetMessageJpaRepository = gnetMessageJpaRepository;
    this.globalparametersJpaRepository = globalparametersJpaRepository;
    this.baseDataClient = baseDataClient;
    this.tokenRotationService = tokenRotationService;
    this.requestBudgetService = requestBudgetService;
    this.peerStateSyncService = peerStateSyncService;
    this.paramMapper = paramMapper;
    this.objectMapper = objectMapper;
  }

  /**
   * Whether we hold the token this peer expects from us. A configuration row alone is not a handshake: a reset clears
   * the tokens but keeps the row with its counters and settings.
   *
   * @param gnet the peer
   * @return true when messages to this peer can be authenticated
   */
  public static boolean hasCompletedHandshake(GNet gnet) {
    return gnet.getGnetConfig() != null && gnet.getGnetConfig().getTokenRemote() != null;
  }

  /**
   * Sends a message to a peer, creating the first handshake automatically if none exists yet (unless the message itself
   * is the first handshake).
   *
   * @param sourceGNet    the local GTNet entry
   * @param targetGNet    the remote GTNet entry
   * @param gnetMessage   the persisted outgoing message
   * @param payLoadObject optional payload object serialized into the envelope
   * @return the send result, or null if the implicit handshake failed
   */
  public SendResult sendMessageWithResult(GNet sourceGNet, GNet targetGNet, GNetMessage gnetMessage,
      Object payLoadObject) {
    if (gnetMessage.getMessageCodeValue() != GNetCoreMessageCode.GT_NET_FIRST_HANDSHAKE_SEL_RR_S.getValue()
        && !hasOrCreateFirstContact(sourceGNet, targetGNet)) {
      return null;
    }
    return sendMessageWithStatusUpdateResult(sourceGNet, targetGNet, gnetMessage, payLoadObject);
  }

  /**
   * Sends a response message to a remote GTNet server with {@code replyToSourceId} for correlation.
   *
   * @param sourceGNet      the local GTNet entry
   * @param targetGNet      the remote GTNet entry
   * @param gnetMessage     the persisted response message to send
   * @param replyToSourceId the original request's source ID for correlation
   * @param payload         optional payload to include in the envelope (can be null)
   * @return the peer's answer envelope, or null if the peer could not be contacted
   */
  public MessageEnvelope sendResponseMessage(GNet sourceGNet, GNet targetGNet, GNetMessage gnetMessage,
      Integer replyToSourceId, Object payload) {
    if (!hasOrCreateFirstContact(sourceGNet, targetGNet)) {
      return null;
    }
    MessageEnvelope meRequest = new MessageEnvelope(sourceGNet, gnetMessage);
    meRequest.replyToSourceId = replyToSourceId;
    if (payload != null) {
      meRequest.payload = objectMapper.convertValue(payload, JsonNode.class);
    }

    String tokenRemote = targetGNet.getGnetConfig() != null ? targetGNet.getGnetConfig().getTokenRemote() : null;
    SendResult result = baseDataClient.sendToMsgWithStatus(tokenRemote, targetGNet.getDomainRemoteName(), meRequest,
        GNetTimeoutHelper.resolveTimeout(targetGNet, globalparametersJpaRepository));

    updateDeliveryStatus(gnetMessage, result);

    if (result.isDelivered()) {
      peerStateSyncService.updateRemoteGNetFromEnvelope(targetGNet, result.response());
    } else if (!result.serverReachable()) {
      peerStateSyncService.markOfflineIfReachabilityLost(targetGNet);
    }
    // HTTP errors: server is reachable but returned error - don't change online status

    return result.response();
  }

  /**
   * Updates the deliveryStatus on a message based on the send result.
   *
   * @param message    the outgoing message to update
   * @param sendResult the transport result, may be null when no send was attempted
   */
  public void updateDeliveryStatus(GNetMessage message, SendResult sendResult) {
    if (sendResult == null || sendResult.isFailed() || sendResult.isRefused()) {
      // A refusal reached the peer but was not processed by it, so it is a failed delivery and not a delivered one.
      message.setDeliveryStatus(DeliveryStatus.FAILED);
    } else if (sendResult.isAccepted()) {
      message.setDeliveryStatus(DeliveryStatus.DELIVERED);
    }
    // PENDING status remains if result is unclear (e.g., awaiting retry)
    gnetMessageJpaRepository.save(message);
  }

  /**
   * Processes a handshake accept response from a user-initiated handshake. Creates or updates {@link GNetConfig} with
   * both tokens and imports the peer's published entity states from the response payload.
   */
  public void processHandshakeAcceptResponse(MessageEnvelope meResponse, GNet targetGNet, GNetMessage ourRequest) {
    FirstHandshakeMsg responseMsgData = paramMapper.convertMapToPojo(FirstHandshakeMsg.class,
        meResponse.gnetMessageParamMap);
    FirstHandshakeMsg ourRequestData = paramMapper.convertMapToPojo(FirstHandshakeMsg.class,
        ourRequest.getGnetMessageParamMap());

    GNetConfig gnetConfig = targetGNet.getGnetConfig();
    if (gnetConfig == null) {
      gnetConfig = new GNetConfig();
      gnetConfig.setIdGNet(targetGNet.getIdGNet());
    }
    gnetConfig.setTokenRemote(responseMsgData.tokenThis);
    gnetConfig.setTokenThis(ourRequestData.tokenThis);
    gnetConfig.setHandshakeTimestamp(GNetTime.now());
    gnetConfigJpaRepository.save(gnetConfig);
    targetGNet.setGnetConfig(gnetConfig);

    if (meResponse.payload != null && !meResponse.payload.isNull()) {
      try {
        GNetPublicDTO remoteGNetInfo = objectMapper.treeToValue(meResponse.payload, GNetPublicDTO.class);
        if (GNetPublishedStateSync.applyEntities(targetGNet, remoteGNetInfo.getGnetEntities())) {
          gnetJpaRepository.save(targetGNet);
        }
      } catch (Exception e) {
        log.warn("Failed to process remote GTNet payload from handshake accept: {}", e.getMessage());
      }
    }
    log.info("Handshake accepted by {}, tokens stored", targetGNet.getDomainRemoteName());
  }

  /**
   * Refuses a token refresh to a peer we hold no token for. A refresh is authenticated with the token the peer issued
   * to us, so without one it can only be refused by the peer, and installing our new token optimistically would leave a
   * half relationship behind. A peer whose tokens were reset or lost is reconnected with a first handshake instead.
   *
   * @param gnetList the targets of the refresh
   * @throws DataViolationException when a target has no completed handshake
   */
  public void rejectTokenRefreshWithoutHandshake(List<GNet> gnetList) {
    for (GNet targetGNet : gnetList) {
      if (!hasCompletedHandshake(targetGNet)) {
        throw new DataViolationException("g.net", "g.gtnet.token.refresh.requires.handshake",
            new Object[] { targetGNet.getDomainRemoteName() });
      }
    }
  }

  /**
   * Installs the token we are about to offer as our own inbound token before the request leaves.
   *
   * <p>
   * A token refresh has no moment at which both peers agree. The answerer commits our new token while it handles the
   * request and calls us with it from then on; if we waited for its response we would reject exactly those calls when
   * the response was lost. Rotating now instead keeps the token we are replacing acceptable for the overlap window, so
   * both the answerer's new-token calls and our own old-token calls succeed until one reply closes the rotation.
   * </p>
   *
   * @param gnetList       the targets of this refresh, in practice a single peer
   * @param tokenForRemote the token the peer is to use against us from now on
   * @return the inbound token state each target had before, by its idGNet, so a rejection can restore it
   */
  public Map<Integer, InboundTokenState> installRefreshedTokenOptimistically(List<GNet> gnetList,
      String tokenForRemote) {
    Map<Integer, InboundTokenState> replaced = new HashMap<>();
    for (GNet targetGNet : gnetList) {
      gnetConfigJpaRepository.findById(targetGNet.getIdGNet()).ifPresent(gnetConfig -> {
        replaced.put(targetGNet.getIdGNet(), new InboundTokenState(gnetConfig.getTokenThis(),
            gnetConfig.getTokenThisPrevious(), gnetConfig.getTokenThisPreviousValidUntil()));
        tokenRotationService.rotateTokenThis(gnetConfig, tokenForRemote);
        gnetConfigJpaRepository.save(gnetConfig);
        targetGNet.setGnetConfig(gnetConfig);
      });
    }
    return replaced;
  }

  /**
   * Undoes {@link #installRefreshedTokenOptimistically} for a peer that rejected the refresh. A rejecting peer keeps
   * calling us with the token it had, and that token is not necessarily still acceptable after the rotation: when an
   * earlier refresh is still inside its overlap window, {@code rotateTokenThis} keeps the older predecessor and drops
   * the token the peer actually holds, and otherwise the predecessor expires with the window. Either way the peer would
   * be answered with 401 from then on, so the state before the rotation is put back as it was.
   *
   * @param targetGNet the peer that rejected the refresh
   * @param before     its inbound token state before the rotation, null when it had no configuration
   */
  public void restoreReplacedToken(GNet targetGNet, InboundTokenState before) {
    if (before == null) {
      return;
    }
    gnetConfigJpaRepository.findById(targetGNet.getIdGNet()).ifPresent(gnetConfig -> {
      gnetConfig.setTokenThis(before.tokenThis());
      gnetConfig.setTokenThisPrevious(before.tokenThisPrevious());
      gnetConfig.setTokenThisPreviousValidUntil(before.previousValidUntil());
      gnetConfigJpaRepository.save(gnetConfig);
      targetGNet.setGnetConfig(gnetConfig);
      log.info("Peer {} rejected the token refresh, restored the inbound token it still uses",
          targetGNet.getDomainRemoteName());
    });
  }

  /**
   * Processes a token refresh accept response. The peer's new token is what we did not know yet; our own was already
   * installed before the request went out, and re-writing it here is an idempotent confirmation.
   *
   * <p>
   * The overlap is deliberately not cleared here. Messages the peer sent before it learned the new token may still be
   * in flight, and ending the window on the first reply would reject them. It expires on its own.
   * </p>
   */
  public void processTokenRefreshAcceptResponse(MessageEnvelope meResponse, GNet targetGNet, GNetMessage ourRequest) {
    FirstHandshakeMsg responseMsgData = paramMapper.convertMapToPojo(FirstHandshakeMsg.class,
        meResponse.gnetMessageParamMap);
    FirstHandshakeMsg ourRequestData = paramMapper.convertMapToPojo(FirstHandshakeMsg.class,
        ourRequest.getGnetMessageParamMap());

    GNetConfig gnetConfig = gnetConfigJpaRepository.findById(targetGNet.getIdGNet()).orElseThrow();
    gnetConfig.setTokenRemote(responseMsgData.tokenThis);
    gnetConfig.setTokenThis(ourRequestData.tokenThis);
    gnetConfigJpaRepository.save(gnetConfig);
    targetGNet.setGnetConfig(gnetConfig);
    log.info("Token refresh accepted by {}, tokens updated", targetGNet.getDomainRemoteName());
  }

  private boolean hasOrCreateFirstContact(GNet sourceGNet, GNet targetGNet) {
    if (hasCompletedHandshake(targetGNet)) {
      return true;
    }
    String tokenForRemote = DataHelper.generateGUID();
    Map<String, GNetMessageParam> msgMap = paramMapper.convertPojoToMap(new FirstHandshakeMsg(tokenForRemote));
    GNetMessage gnetMessageRequest = gnetMessageJpaRepository
        .saveMsg(new GNetMessage(targetGNet.getIdGNet(), GNetTime.now(), SendReceivedType.SEND.getValue(), null,
            GNetCoreMessageCode.GT_NET_FIRST_HANDSHAKE_SEL_RR_S.getValue(), null, msgMap));
    // Send what we publish about ourselves, not our entity: the receiver builds its row from these fields, and the
    // entity carries local state such as allowServerCreation that a peer has no business seeing or setting.
    SendResult sendResult = sendMessageWithResult(sourceGNet, targetGNet, gnetMessageRequest,
        new GNetPublicDTO(sourceGNet));
    MessageEnvelope meResponse = sendResult != null ? sendResult.response() : null;

    updateDeliveryStatus(gnetMessageRequest, sendResult);

    if (meResponse != null
        && meResponse.messageCode == GNetCoreMessageCode.GT_NET_FIRST_HANDSHAKE_ACCEPT_S.getValue()) {
      FirstHandshakeMsg responseMsgData = paramMapper.convertMapToPojo(FirstHandshakeMsg.class,
          meResponse.gnetMessageParamMap);
      // A reset handshake leaves its configuration row in place; reuse it so its settings and counters survive
      GNetConfig gnetConfig = targetGNet.getGnetConfig();
      if (gnetConfig == null) {
        gnetConfig = new GNetConfig();
        gnetConfig.setIdGNet(targetGNet.getIdGNet());
      }
      gnetConfig.setTokenRemote(responseMsgData.tokenThis);
      gnetConfig.setTokenThis(tokenForRemote);
      gnetConfigJpaRepository.save(gnetConfig);
      targetGNet.setGnetConfig(gnetConfig);

      GNetMessage gnetMessageResponse = new GNetMessage(targetGNet.getIdGNet(), meResponse.timestamp,
          SendReceivedType.RECEIVED.getValue(), gnetMessageRequest.getIdGNetMessage(), meResponse.messageCode,
          meResponse.message, meResponse.gnetMessageParamMap);
      gnetMessageResponse.setIdSourceGNetMessage(meResponse.idSourceGNetMessage);
      if (meResponse.waitDaysApply != null) {
        gnetMessageResponse.setWaitDaysApply(meResponse.waitDaysApply);
      }
      gnetMessageJpaRepository.saveMsg(gnetMessageResponse);
      return true;
    }
    return false;
  }

  private SendResult sendMessageWithStatusUpdateResult(GNet sourceGNet, GNet targetGNet, GNetMessage gnetMessage,
      Object payLoadObject) {
    MessageEnvelope meRequest = new MessageEnvelope(sourceGNet, gnetMessage);
    if (payLoadObject != null) {
      meRequest.payload = objectMapper.convertValue(payLoadObject, JsonNode.class);
    }

    if (!requestBudgetService.chargeOutgoing(targetGNet, gnetMessage.getMessageCodeValue())) {
      return SendResult.httpError(HttpStatus.TOO_MANY_REQUESTS.value(),
          "Daily request limit of " + targetGNet.getDomainRemoteName() + " is used up for today");
    }

    String tokenRemote = targetGNet.getGnetConfig() != null ? targetGNet.getGnetConfig().getTokenRemote() : null;
    SendResult result = baseDataClient.sendToMsgWithStatus(tokenRemote, targetGNet.getDomainRemoteName(), meRequest,
        GNetTimeoutHelper.resolveTimeout(targetGNet, globalparametersJpaRepository));

    if (result.isDelivered()) {
      peerStateSyncService.updateRemoteGNetFromEnvelope(targetGNet, result.response());
    } else if (!result.serverReachable()) {
      peerStateSyncService.markOfflineIfReachabilityLost(targetGNet);
    }
    // Note: HTTP errors (result.httpError()) mean server is reachable but returned error
    // We don't change online status for HTTP errors - server is technically online

    return result;
  }
}
