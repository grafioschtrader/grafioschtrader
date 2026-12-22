package grafiosch.gnet;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.DataHelper;
import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.entities.GNetConfigEntity;
import grafiosch.entities.GNetEntity;
import grafiosch.entities.GNetMessage;
import grafiosch.entities.GNetMessageAttempt;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.gnet.GNetPeerTransportService.InboundTokenState;
import grafiosch.gnet.dataset.GNetDatasetRegistry;
import grafiosch.gnet.handler.GNetServerListImporter;
import grafiosch.gnet.m2m.model.GNetPublicDTO;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.gnet.model.GNetWithMessages;
import grafiosch.gnet.model.MsgRequest;
import grafiosch.gnet.model.MultiTargetMsgRequest;
import grafiosch.gnet.model.msg.FirstHandshakeMsg;
import grafiosch.m2m.GNetMessageHelper;
import grafiosch.m2m.client.BaseDataClient.SendResult;
import grafiosch.repository.GNetConfigJpaRepository;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GNetMessageAttemptJpaRepository;
import grafiosch.repository.GNetMessageJpaRepository;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.service.DailyLimitService;
import grafiosch.types.OperationType;
import grafiosch.types.TaskDataExecPriority;
import grafiosch.types.TaskTypeBase;
import tools.jackson.databind.ObjectMapper;

/**
 * Orchestrates outgoing GTNet messages initiated from the UI, lifecycle events, or background tasks.
 *
 * <p>
 * Handles command pre-validation, daily message budgets, synchronous vs. background delivery routing, and outgoing or
 * manual-response protocol side effects (exchange grants, server list sharing, revocations), delegating wire transport
 * and token management to {@link GNetPeerTransportService}.
 * </p>
 */
@Service
public class GNetMessageSubmissionService {

  private static final Logger log = LoggerFactory.getLogger(GNetMessageSubmissionService.class);

  /** Message codes for future-oriented messages that use background delivery. */
  private static final Set<GNetMessageCode> FUTURE_ORIENTED_MESSAGE_CODES = Set.of(
      GNetCoreMessageCode.GT_NET_MAINTENANCE_ALL_C, GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_ALL_C,
      GNetCoreMessageCode.GT_NET_MAINTENANCE_CANCEL_ALL_C,
      GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_CANCEL_ALL_C);

  private final GNetJpaRepository gnetJpaRepository;
  private final GNetConfigJpaRepository gnetConfigJpaRepository;
  private final GNetMessageJpaRepository gnetMessageJpaRepository;
  private final GNetMessageAttemptJpaRepository gnetMessageAttemptJpaRepository;
  private final GlobalparametersJpaRepository globalparametersJpaRepository;
  private final TaskDataChangeJpaRepository taskDataChangeJpaRepository;
  private final DailyLimitService dailyLimitService;
  private final GNetMessageCodeRegistry messageCodeRegistry;
  private final GNetCommandValidator commandValidator;
  private final GNetGrantService grantService;
  private final GNetServerListImporter serverListImporter;
  private final GNetMessageParamMapper paramMapper;
  private final GNetPeerTransportService peerTransportService;
  private final GNetDatasetRegistry datasetRegistry;
  private final ObjectMapper objectMapper;

  public GNetMessageSubmissionService(GNetJpaRepository gnetJpaRepository,
      GNetConfigJpaRepository gnetConfigJpaRepository, GNetMessageJpaRepository gnetMessageJpaRepository,
      GNetMessageAttemptJpaRepository gnetMessageAttemptJpaRepository,
      GlobalparametersJpaRepository globalparametersJpaRepository,
      TaskDataChangeJpaRepository taskDataChangeJpaRepository, DailyLimitService dailyLimitService,
      GNetMessageCodeRegistry messageCodeRegistry, GNetCommandValidator commandValidator, GNetGrantService grantService,
      GNetServerListImporter serverListImporter, GNetMessageParamMapper paramMapper,
      GNetPeerTransportService peerTransportService, GNetDatasetRegistry datasetRegistry, ObjectMapper objectMapper) {
    this.gnetJpaRepository = gnetJpaRepository;
    this.gnetConfigJpaRepository = gnetConfigJpaRepository;
    this.gnetMessageJpaRepository = gnetMessageJpaRepository;
    this.gnetMessageAttemptJpaRepository = gnetMessageAttemptJpaRepository;
    this.globalparametersJpaRepository = globalparametersJpaRepository;
    this.taskDataChangeJpaRepository = taskDataChangeJpaRepository;
    this.dailyLimitService = dailyLimitService;
    this.messageCodeRegistry = messageCodeRegistry;
    this.commandValidator = commandValidator;
    this.grantService = grantService;
    this.serverListImporter = serverListImporter;
    this.paramMapper = paramMapper;
    this.peerTransportService = peerTransportService;
    this.datasetRegistry = datasetRegistry;
    this.objectMapper = objectMapper;
  }

  /**
   * Submits a message from the UI or lifecycle listener to one or more remote domains.
   *
   * <p>
   * Intentionally not {@code @Transactional}: outbound HTTP calls must not hold a database transaction open, and
   * persisted outgoing messages remain recorded even if a peer is unreachable.
   * </p>
   *
   * @param msgRequest the message details from the UI or lifecycle caller
   * @return updated {@link GNetWithMessages} for UI refresh
   */
  public GNetWithMessages submitMsg(MsgRequest msgRequest) {
    GNetMessageCode messageCode = messageCodeRegistry.getByName(msgRequest.messageCode);
    if (messageCode == null) {
      throw new DataViolationException("message.code", "g.gtnet.invalid.message.code",
          new Object[] { msgRequest.messageCode });
    }

    // The shape of the command is checked before anything is written or sent: submitMsg picks its path from the
    // descriptor, so without this a response code reaches sendResponseMsg and runs the side effects of an answer even
    // when it answers nothing.
    commandValidator.validate(msgRequest, messageCode);
    validateBusinessPreconditions(msgRequest, messageCode);

    GNetProtocolDescriptor descriptor = messageCodeRegistry.getDescriptor(messageCode.getValue());
    List<GNet> gnetList = getTargetDomains(msgRequest, messageCode);
    GNet sourceGNet = gnetJpaRepository
        .findById(GNetMessageHelper.getGNetMyEntryIDOrThrow(globalparametersJpaRepository)).orElseThrow();

    // The GNetMessage rows this request is about to write are charged to today's budget as one unit, before the
    // first of them is saved. This mapping does not pass through UpdateCreate, so the seeded DAY_CUD|GNetMessage row
    // that bounds POST /api/gtnetmessage would otherwise never be consulted here.
    int messageCost = countMessagesToWrite(gnetList, messageCode);
    User user = getAuthenticatedUserOrNull();
    if (user != null) {
      dailyLimitService.check(user, GNetMessage.class.getSimpleName(), messageCost);
    }

    if (FUTURE_ORIENTED_MESSAGE_CODES.contains(messageCode)) {
      handleFutureOrientedBroadcast(sourceGNet, gnetList, descriptor, msgRequest, messageCode);
    } else if (descriptor.category() == MessageCategory.RESPONSE) {
      sendResponseMsg(sourceGNet, gnetList, msgRequest, messageCode);
    } else {
      sendAndSaveMsg(sourceGNet, gnetList, descriptor, msgRequest, messageCode);
    }

    // Future-oriented broadcasts already store their attempt-owning message under the own entry. Other broadcasts
    // still need a visibility copy because their actual messages are stored under the individual targets.
    if (messageCode.isBroadcast() && !FUTURE_ORIENTED_MESSAGE_CODES.contains(messageCode)) {
      saveBroadcastToOwnEntry(sourceGNet, msgRequest, messageCode);
    }

    if (user != null) {
      dailyLimitService.log(user.getIdUser(), GNetMessage.class.getSimpleName(), OperationType.ADD, messageCost);
    }
    return gnetJpaRepository.getAllGNetsWithMessages();
  }

  /**
   * Submits an admin message to multiple selected targets. Sends synchronously when only one valid target remains, or
   * queues background delivery via {@link GNetMessageAttempt} and {@code GTNET_ADMIN_MESSAGE_DELIVERY} otherwise.
   *
   * @param multiTargetMsgRequest the message details including list of target domain IDs
   * @return updated {@link GNetWithMessages} for UI refresh
   */
  @Transactional
  public GNetWithMessages submitMsgToMultiple(MultiTargetMsgRequest multiTargetMsgRequest) {
    if (multiTargetMsgRequest.idGNetTargetDomains == null || multiTargetMsgRequest.idGNetTargetDomains.isEmpty()) {
      throw new DataViolationException("id.gtnet.target.domains", "g.gtnet.multi.target.empty", null);
    }

    GNet sourceGNet = gnetJpaRepository
        .findById(GNetMessageHelper.getGNetMyEntryIDOrThrow(globalparametersJpaRepository)).orElseThrow();

    List<GNet> validTargets = collectValidAdminMessageTargets(sourceGNet, multiTargetMsgRequest.idGNetTargetDomains);
    if (validTargets.isEmpty()) {
      log.warn("No valid targets found for admin message delivery");
      return gnetJpaRepository.getAllGNetsWithMessages();
    }

    // One GNetMessage row per valid target, charged as one unit before the first is written, so a multi target
    // request that would cross the remaining budget is refused whole rather than delivered halfway.
    User user = getAuthenticatedUserOrNull();
    if (user != null) {
      dailyLimitService.check(user, GNetMessage.class.getSimpleName(), validTargets.size());
    }

    if (validTargets.size() == 1) {
      sendSingleAdminMessageSynchronously(sourceGNet, validTargets.get(0), multiTargetMsgRequest);
    } else {
      queueMultiTargetAdminMessages(validTargets, multiTargetMsgRequest);
    }

    if (user != null) {
      dailyLimitService.log(user.getIdUser(), GNetMessage.class.getSimpleName(), OperationType.ADD,
          validTargets.size());
    }
    return gnetJpaRepository.getAllGNetsWithMessages();
  }

  /**
   * Broadcasts a settings update notification to all GTNet peers with configured exchange. Called by the background
   * task {@code GNetSettingsBroadcastTask} to avoid blocking the UI.
   */
  @Transactional
  public void broadcastSettingsUpdate() {
    Integer myEntryId = GNetMessageHelper.getGNetMyEntryIDOrThrow(globalparametersJpaRepository);
    GNet myGNet = gnetJpaRepository.findById(myEntryId)
        .orElseThrow(() -> new IllegalStateException("My GTNet entry not found with ID: " + myEntryId));

    sendSettingsUpdatedNotification(myGNet);
  }

  private void validateBusinessPreconditions(MsgRequest msgRequest, GNetMessageCode messageCode) {
    if (messageCode == GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_ALL_C) {
      Integer existingOpenDiscontinued = gnetMessageJpaRepository.findOpenDiscontinuedMessage(
          SendReceivedType.SEND.getValue(), GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_ALL_C.getValue(),
          GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_CANCEL_ALL_C.getValue());
      if (existingOpenDiscontinued != null) {
        throw new DataViolationException("message.code", "g.gtnet.discontinued.already.open", null);
      }
    }
    // Several maintenance windows may be announced, but they must not overlap: the recipients would not be able to
    // tell which of two overlapping announcements a later cancellation frees them from.
    if (messageCode == GNetCoreMessageCode.GT_NET_MAINTENANCE_ALL_C) {
      validateMaintenanceWindowFree(msgRequest);
    }
    rejectMessageToRetiredPeer(msgRequest, messageCode);
    rejectAdminMessageWithoutHandshake(msgRequest, messageCode);
  }

  private void sendSettingsUpdatedNotification(GNet myGNet) {
    GNetMessageCode messageCode = GNetCoreMessageCode.GT_NET_SETTINGS_UPDATED_ALL_C;
    MsgRequest msgRequest = new MsgRequest();
    msgRequest.messageCode = messageCode.name();
    GNetProtocolDescriptor descriptor = messageCodeRegistry.getDescriptor(messageCode.getValue());
    List<GNet> targets = getRemotePeersWithExchange();

    if (!targets.isEmpty()) {
      sendAndSaveMsg(myGNet, targets, descriptor, msgRequest, messageCode);
    }
    saveBroadcastToOwnEntry(myGNet, msgRequest, messageCode);
  }

  private List<GNet> collectValidAdminMessageTargets(GNet sourceGNet, List<Integer> targetIds) {
    List<GNet> validTargets = new ArrayList<>();
    for (Integer targetIdGNet : targetIds) {
      if (targetIdGNet.equals(sourceGNet.getIdGNet())) {
        continue;
      }
      GNet targetGNet = gnetJpaRepository.findById(targetIdGNet).orElse(null);
      if (targetGNet == null) {
        log.warn("Target GTNet {} not found, skipping", targetIdGNet);
        continue;
      }
      if (!GNetPeerTransportService.hasCompletedHandshake(targetGNet)) {
        log.warn("Target GTNet {} has no completed handshake, skipping", targetIdGNet);
        continue;
      }
      validTargets.add(targetGNet);
    }
    return validTargets;
  }

  private void sendSingleAdminMessageSynchronously(GNet sourceGNet, GNet targetGNet,
      MultiTargetMsgRequest multiTargetMsgRequest) {
    GNetMessage gnetMessage = new GNetMessage(targetGNet.getIdGNet(), GNetTime.now(), SendReceivedType.SEND.getValue(),
        null, GNetCoreMessageCode.GT_NET_ADMIN_MESSAGE_SEL_C.getValue(), multiTargetMsgRequest.message,
        multiTargetMsgRequest.gnetMessageParamMap);
    applyVisibility(gnetMessage, multiTargetMsgRequest.visibility);
    gnetMessage = gnetMessageJpaRepository.saveMsg(gnetMessage);

    SendResult sendResult = peerTransportService.sendMessageWithResult(sourceGNet, targetGNet, gnetMessage, null);
    peerTransportService.updateDeliveryStatus(gnetMessage, sendResult);

    log.info("Sent admin message {} synchronously to {}", gnetMessage.getIdGNetMessage(),
        targetGNet.getDomainRemoteName());
  }

  private void queueMultiTargetAdminMessages(List<GNet> validTargets, MultiTargetMsgRequest multiTargetMsgRequest) {
    int messagesCreated = 0;
    for (GNet targetGNet : validTargets) {
      GNetMessage gnetMessage = new GNetMessage(targetGNet.getIdGNet(), GNetTime.now(),
          SendReceivedType.SEND.getValue(), null, GNetCoreMessageCode.GT_NET_ADMIN_MESSAGE_SEL_C.getValue(),
          multiTargetMsgRequest.message, multiTargetMsgRequest.gnetMessageParamMap);
      applyVisibility(gnetMessage, multiTargetMsgRequest.visibility);
      gnetMessage = gnetMessageJpaRepository.saveMsg(gnetMessage);

      GNetMessageAttempt attempt = new GNetMessageAttempt(targetGNet.getIdGNet(), gnetMessage.getIdGNetMessage());
      gnetMessageAttemptJpaRepository.save(attempt);
      messagesCreated++;

      log.info("Created admin message {} for target {}", gnetMessage.getIdGNetMessage(),
          targetGNet.getDomainRemoteName());
    }

    log.info("Created {} admin messages for multi-target delivery", messagesCreated);

    taskDataChangeJpaRepository
        .save(new TaskDataChange(TaskTypeBase.GTNET_ADMIN_MESSAGE_DELIVERY, TaskDataExecPriority.PRIO_NORMAL));
    log.info("Scheduled GTNet admin message delivery task for immediate execution");
  }

  private void handleFutureOrientedBroadcast(GNet sourceGNet, List<GNet> gnetList, GNetProtocolDescriptor descriptor,
      MsgRequest msgRequest, GNetMessageCode messageCode) {
    if (descriptor != null && descriptor.model() != null && msgRequest.gnetMessageParamMap != null
        && !msgRequest.gnetMessageParamMap.isEmpty()) {
      Object payloadModel = paramMapper.convertMapToTypedModel(descriptor.model(), msgRequest.gnetMessageParamMap);
      paramMapper.validateModel(payloadModel);
    }

    // Create ONE message under sender's own entry (not per target)
    GNetMessage gnetMessage = new GNetMessage(sourceGNet.getIdGNet(), GNetTime.now(), SendReceivedType.SEND.getValue(),
        msgRequest.replyTo, messageCode.getValue(), msgRequest.message, msgRequest.gnetMessageParamMap);

    if (messageCode == GNetCoreMessageCode.GT_NET_MAINTENANCE_CANCEL_ALL_C
        || messageCode == GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_CANCEL_ALL_C) {
      gnetMessage.setIdOriginalMessage(msgRequest.idOriginalMessage);
    }

    gnetMessage = gnetMessageJpaRepository.saveMsg(gnetMessage);
    log.info("Created future-oriented broadcast message {} (code: {})", gnetMessage.getIdGNetMessage(), messageCode);

    int attemptsCreated = 0;
    for (GNet targetGNet : gnetList) {
      if (targetGNet.getIdGNet().equals(sourceGNet.getIdGNet())) {
        continue;
      }
      if (GNetPeerTransportService.hasCompletedHandshake(targetGNet)) {
        GNetMessageAttempt attempt = new GNetMessageAttempt(targetGNet.getIdGNet(), gnetMessage.getIdGNetMessage());
        gnetMessageAttemptJpaRepository.save(attempt);
        attemptsCreated++;
      }
    }

    log.info("Created {} GNetMessageAttempt entries for message {}", attemptsCreated, gnetMessage.getIdGNetMessage());

    taskDataChangeJpaRepository
        .save(new TaskDataChange(TaskTypeBase.GTNET_FUTURE_MESSAGE_DELIVERY, TaskDataExecPriority.PRIO_NORMAL));
    log.info("Scheduled GTNet future message delivery task for immediate execution");
  }

  private void saveBroadcastToOwnEntry(GNet sourceGNet, MsgRequest msgRequest, GNetMessageCode messageCode) {
    GNetMessage gnetMessage = new GNetMessage(sourceGNet.getIdGNet(), GNetTime.now(), SendReceivedType.SEND.getValue(),
        null, messageCode.getValue(), msgRequest.message, msgRequest.gnetMessageParamMap);
    applyVisibility(gnetMessage, msgRequest.visibility);
    gnetMessageJpaRepository.saveMsg(gnetMessage);
  }

  private void sendAndSaveMsg(GNet sourceGNet, List<GNet> gnetList, GNetProtocolDescriptor descriptor,
      MsgRequest msgRequest, GNetMessageCode messageCode) {
    Object payloadModel = null;
    if (descriptor != null && descriptor.model() != null && msgRequest.gnetMessageParamMap != null
        && !msgRequest.gnetMessageParamMap.isEmpty()) {
      payloadModel = paramMapper.convertMapToTypedModel(descriptor.model(), msgRequest.gnetMessageParamMap);
      paramMapper.validateModel(payloadModel);
    }

    // Both sides revoke exactly the kinds the message names and nothing when it names none, so such a revoke would be
    // stored and announced while ending no exchange at all.
    if (messageCode == GNetCoreMessageCode.GT_NET_DATA_REVOKE_SEL_C
        && paramMapper.parseEntityKinds(msgRequest.gnetMessageParamMap).isEmpty()) {
      throw new DataViolationException("message.code", "g.gtnet.revoke.requires.entity.kinds", null);
    }

    Map<Integer, InboundTokenState> replacedTokens = Map.of();
    if (messageCode == GNetCoreMessageCode.GT_NET_FIRST_HANDSHAKE_SEL_RR_S
        || messageCode == GNetCoreMessageCode.GT_NET_TOKEN_REFRESH_SEL_RR_C) {
      String tokenForRemote = DataHelper.generateGUID();
      msgRequest.gnetMessageParamMap = paramMapper.convertPojoToMap(new FirstHandshakeMsg(tokenForRemote));
      if (messageCode == GNetCoreMessageCode.GT_NET_FIRST_HANDSHAKE_SEL_RR_S) {
        payloadModel = new GNetPublicDTO(sourceGNet);
      } else {
        peerTransportService.rejectTokenRefreshWithoutHandshake(gnetList);
        replacedTokens = peerTransportService.installRefreshedTokenOptimistically(gnetList, tokenForRemote);
      }
    }

    for (GNet targetGNet : gnetList) {
      sendAndProcessTarget(sourceGNet, targetGNet, descriptor, msgRequest, messageCode, payloadModel, replacedTokens);
    }
  }

  private void sendAndProcessTarget(GNet sourceGNet, GNet targetGNet, GNetProtocolDescriptor descriptor,
      MsgRequest msgRequest, GNetMessageCode messageCode, Object payloadModel,
      Map<Integer, InboundTokenState> replacedTokens) {
    GNetMessage gnetMessage = new GNetMessage(targetGNet.getIdGNet(), GNetTime.now(), SendReceivedType.SEND.getValue(),
        msgRequest.replyTo, messageCode.getValue(), msgRequest.message, msgRequest.gnetMessageParamMap);
    applyVisibility(gnetMessage, msgRequest.visibility);
    gnetMessage = gnetMessageJpaRepository.saveMsg(gnetMessage);

    SendResult sendResult = peerTransportService.sendMessageWithResult(sourceGNet, targetGNet, gnetMessage,
        payloadModel);
    MessageEnvelope meResponse = sendResult != null ? sendResult.response() : null;
    peerTransportService.updateDeliveryStatus(gnetMessage, sendResult);

    // A synchronous body closes the request only when it is a registered answer to it. An acknowledgement, a
    // deferred acknowledgement and an error are outcomes of the transport: filing one as the reply would satisfy
    // the NOT EXISTS clause of GNetMessage.findUnansweredRequests, drop the request out of the pending map the
    // reply gate reads, lift the delete protection, and leave the real decision arriving later as a second child.
    if (descriptor != null && !descriptor.validResponses().isEmpty() && meResponse != null
        && messageCodeRegistry.isValidResponse(messageCode.getValue(), meResponse.messageCode)) {
      GNetMessage responseMsg = new GNetMessage(targetGNet.getIdGNet(), meResponse.timestamp,
          SendReceivedType.RECEIVED.getValue(), gnetMessage.getIdGNetMessage(), meResponse.messageCode,
          meResponse.message, meResponse.gnetMessageParamMap);
      responseMsg.setIdSourceGNetMessage(meResponse.idSourceGNetMessage);
      responseMsg.setErrorMsgCode(meResponse.errorMsgCode);
      if (meResponse.waitDaysApply != null) {
        responseMsg.setWaitDaysApply(meResponse.waitDaysApply);
      }
      gnetMessageJpaRepository.saveMsg(responseMsg);
      processSynchronousResponsePayload(sourceGNet, meResponse, targetGNet, gnetMessage);
    } else if (meResponse != null && meResponse.errorMsgCode != null) {
      gnetMessage.setErrorMsgCode(meResponse.errorMsgCode);
      gnetMessageJpaRepository.saveMsg(gnetMessage);
    }

    if (meResponse != null
        && meResponse.messageCode == GNetCoreMessageCode.GT_NET_TOKEN_REFRESH_REJECTED_S.getValue()) {
      peerTransportService.restoreReplacedToken(targetGNet, replacedTokens.get(targetGNet.getIdGNet()));
    }

    applyOutgoingSideEffects(targetGNet, msgRequest, messageCode);
  }

  private void processSynchronousResponsePayload(GNet myGNet, MessageEnvelope meResponse, GNet targetGNet,
      GNetMessage gnetMessage) {
    GNetMessageCode responseCode = messageCodeRegistry.getByValue(meResponse.messageCode);

    if (responseCode == GNetCoreMessageCode.GT_NET_UPDATE_SERVERLIST_ACCEPT_S) {
      serverListImporter.importServerList(myGNet, targetGNet.getDomainRemoteName(), meResponse.payload, objectMapper);
    } else if (responseCode == GNetCoreMessageCode.GT_NET_DATA_REQUEST_ACCEPT_S) {
      Set<IExchangeKindType> acceptedKinds = paramMapper.parseEntityKinds(gnetMessage.getGnetMessageParamMap());
      for (IExchangeKindType kind : acceptedKinds) {
        updateEntityForReceive(targetGNet, kind);
      }
      gnetJpaRepository.save(targetGNet);
      log.info("Created GNetConfigEntity with RECEIVE capability for {} entity kinds from {}", acceptedKinds.size(),
          targetGNet.getDomainRemoteName());
    } else if (responseCode == GNetCoreMessageCode.GT_NET_FIRST_HANDSHAKE_ACCEPT_S) {
      peerTransportService.processHandshakeAcceptResponse(meResponse, targetGNet, gnetMessage);
    } else if (responseCode == GNetCoreMessageCode.GT_NET_TOKEN_REFRESH_ACCEPT_S) {
      peerTransportService.processTokenRefreshAcceptResponse(meResponse, targetGNet, gnetMessage);
    }
  }

  private void updateEntityForReceive(GNet remoteGNet, IExchangeKindType kind) {
    GNetEntity entity = remoteGNet.getOrCreateEntityByKind(kind.getValue());
    entity.setServerState(GNetServerStateTypes.SS_OPEN);
    grantService.grant(entity);
  }

  private void applyOutgoingSideEffects(GNet targetGNet, MsgRequest msgRequest, GNetMessageCode messageCode) {
    if (messageCode == GNetCoreMessageCode.GT_NET_UPDATE_SERVERLIST_REVOKE_SEL_C) {
      GNetConfig config = targetGNet.getGnetConfig();
      if (config != null && config.isServerlistAccessGranted()) {
        config.setServerlistAccessGranted(false);
        gnetConfigJpaRepository.save(config);
        log.info("Withdrew server list access from {}", targetGNet.getDomainRemoteName());
      }
      return;
    }
    if (messageCode == GNetCoreMessageCode.GT_NET_DATA_REVOKE_SEL_C) {
      Set<IExchangeKindType> revokedKinds = paramMapper.parseEntityKinds(msgRequest.gnetMessageParamMap);
      for (IExchangeKindType kind : revokedKinds) {
        targetGNet.getEntityByKind(kind.getValue()).ifPresent(entity -> {
          GNetConfigEntity configEntity = entity.getGnetConfigEntity();
          if (configEntity != null) {
            configEntity.setExchange(false);
          }
        });
      }
      gnetJpaRepository.save(targetGNet);
    }
  }

  private void sendResponseMsg(GNet sourceGNet, List<GNet> gnetList, MsgRequest msgRequest,
      GNetMessageCode messageCode) {
    Integer replyToSourceId = null;
    if (msgRequest.replyTo != null) {
      GNetMessage originalRequest = gnetMessageJpaRepository.findById(msgRequest.replyTo).orElse(null);
      if (originalRequest != null) {
        replyToSourceId = originalRequest.getIdSourceGNetMessage();
      }
    }

    for (GNet targetGNet : gnetList) {
      GNetMessage gnetMessage = new GNetMessage(targetGNet.getIdGNet(), GNetTime.now(),
          SendReceivedType.SEND.getValue(), msgRequest.replyTo, messageCode.getValue(), msgRequest.message,
          msgRequest.gnetMessageParamMap);
      if (msgRequest.waitDaysApply != null) {
        gnetMessage.setWaitDaysApply(msgRequest.waitDaysApply);
      }
      applyVisibility(gnetMessage, msgRequest.visibility);
      gnetMessage = gnetMessageJpaRepository.saveMsg(gnetMessage);

      Object payload = buildManualResponsePayload(targetGNet, messageCode);
      MessageEnvelope peerAnswer = peerTransportService.sendResponseMessage(sourceGNet, targetGNet, gnetMessage,
          replyToSourceId, payload);

      // A grant is only real once the peer holds the answer that created it.
      if (peerAnswer != null) {
        applyManualResponseSideEffects(sourceGNet, targetGNet, msgRequest, messageCode);
      }
    }
  }

  private void applyManualResponseSideEffects(GNet sourceGNet, GNet targetGNet, MsgRequest msgRequest,
      GNetMessageCode responseCode) {
    if (responseCode == GNetCoreMessageCode.GT_NET_UPDATE_SERVERLIST_ACCEPT_S) {
      GNetConfig config = targetGNet.getGnetConfig();
      if (config != null && !config.isServerlistAccessGranted()) {
        config.setServerlistAccessGranted(true);
        gnetConfigJpaRepository.save(config);
        log.info("Granted server list access to {} via manual response", targetGNet.getDomainRemoteName());
      }
    } else if (responseCode == GNetCoreMessageCode.GT_NET_DATA_REQUEST_ACCEPT_S) {
      applyManualDataRequestAccept(sourceGNet, targetGNet, msgRequest.replyTo);
    } else if (responseCode == GNetCoreMessageCode.GT_NET_DATA_REQUEST_REJECTED_S) {
      applyManualDataRequestReject(targetGNet, msgRequest.replyTo);
    }
  }

  private void applyManualDataRequestAccept(GNet sourceGNet, GNet targetGNet, Integer replyToMessageId) {
    Set<IExchangeKindType> acceptedKinds = getEntityKindsFromOriginalRequest(replyToMessageId);

    // Step 1: Create/update GNetEntity without config entities to get IDs
    for (IExchangeKindType kind : acceptedKinds) {
      GNetEntity entity = targetGNet.getOrCreateEntityByKind(kind.getValue());
      entity.setServerState(GNetServerStateTypes.SS_OPEN);
    }
    targetGNet = gnetJpaRepository.save(targetGNet);

    // Step 2: Now add GNetConfigEntity with proper IDs
    for (IExchangeKindType kind : acceptedKinds) {
      targetGNet.getEntityByKind(kind.getValue()).ifPresent(grantService::grant);
    }
    gnetJpaRepository.save(targetGNet);
    log.info("Created GNetConfigEntity with SEND capability for {} entity kinds to {}", acceptedKinds.size(),
        targetGNet.getDomainRemoteName());

    for (IExchangeKindType kind : acceptedKinds) {
      updateMyEntityForAccept(sourceGNet, kind);
    }
    gnetJpaRepository.save(sourceGNet);
  }

  private void applyManualDataRequestReject(GNet targetGNet, Integer replyToMessageId) {
    Set<IExchangeKindType> rejectedKinds = getEntityKindsFromOriginalRequest(replyToMessageId);
    boolean changed = false;
    for (IExchangeKindType kind : rejectedKinds) {
      changed |= grantService.clearGrant(targetGNet, kind);
    }
    if (changed) {
      gnetJpaRepository.save(targetGNet);
      log.info("Ended the exchange grant for {} entity kinds with {} via manual rejection", rejectedKinds.size(),
          targetGNet.getDomainRemoteName());
    }
  }

  private Set<IExchangeKindType> getEntityKindsFromOriginalRequest(Integer replyToMessageId) {
    if (replyToMessageId == null) {
      return Set.of();
    }
    return gnetMessageJpaRepository.findById(replyToMessageId).map(GNetMessage::getGnetMessageParamMap)
        .map(paramMapper::parseEntityKinds).orElse(Set.of());
  }

  private void updateMyEntityForAccept(GNet myGNet, IExchangeKindType kind) {
    GNetEntity entity = myGNet.getOrCreateEntityByKind(kind.getValue());
    if (!entity.isAccepting()) {
      entity.setAcceptRequest(AcceptRequestTypes.AC_OPEN);
    }
    entity.setServerState(GNetServerStateTypes.SS_OPEN);
    datasetRegistry.publish(myGNet);
  }

  private Object buildManualResponsePayload(GNet targetGNet, GNetMessageCode responseCode) {
    if (responseCode == GNetCoreMessageCode.GT_NET_UPDATE_SERVERLIST_ACCEPT_S) {
      List<GNet> shareableServers = gnetJpaRepository.findShareableServers(targetGNet.getIdGNet());
      List<GNetPublicDTO> serverList = shareableServers.stream().map(GNetPublicDTO::new).collect(Collectors.toList());
      log.info("Including {} servers in manual server list response to {}", serverList.size(),
          targetGNet.getDomainRemoteName());
      return serverList;
    }
    return null;
  }

  private void rejectMessageToRetiredPeer(MsgRequest msgRequest, GNetMessageCode messageCode) {
    if (messageCode.isBroadcast() || msgRequest.idGNetTargetDomain == null) {
      return;
    }
    gnetJpaRepository.findById(msgRequest.idGNetTargetDomain).filter(GNet::isOutOfService).ifPresent(peer -> {
      throw new DataViolationException("g.net", "g.gtnet.peer.out.of.service",
          new Object[] { peer.getDomainRemoteName() });
    });
  }

  private void rejectAdminMessageWithoutHandshake(MsgRequest msgRequest, GNetMessageCode messageCode) {
    if (messageCode != GNetCoreMessageCode.GT_NET_ADMIN_MESSAGE_SEL_C || msgRequest.idGNetTargetDomain == null) {
      return;
    }
    gnetJpaRepository.findById(msgRequest.idGNetTargetDomain)
        .filter(peer -> !GNetPeerTransportService.hasCompletedHandshake(peer)).ifPresent(peer -> {
          throw new DataViolationException("g.net", "g.gtnet.admin.message.no.handshake",
              new Object[] { peer.getDomainRemoteName() });
        });
  }

  private void validateMaintenanceWindowFree(MsgRequest msgRequest) {
    LocalDateTime from = MessageParamDateParser.parseDateTime(msgRequest.gnetMessageParamMap, "fromDateTime");
    LocalDateTime to = MessageParamDateParser.parseDateTime(msgRequest.gnetMessageParamMap, "toDateTime");
    if (from == null || to == null) {
      return;
    }
    List<Integer> openIds = gnetMessageJpaRepository.findOpenMaintenanceMessages(SendReceivedType.SEND.getValue(),
        GNetCoreMessageCode.GT_NET_MAINTENANCE_ALL_C.getValue(),
        GNetCoreMessageCode.GT_NET_MAINTENANCE_CANCEL_ALL_C.getValue());
    for (Integer openId : openIds) {
      GNetMessage open = gnetMessageJpaRepository.findById(openId).orElse(null);
      if (open == null) {
        continue;
      }
      LocalDateTime openFrom = MessageParamDateParser.parseDateTime(open.getGnetMessageParamMap(), "fromDateTime");
      LocalDateTime openTo = MessageParamDateParser.parseDateTime(open.getGnetMessageParamMap(), "toDateTime");
      if (openFrom != null && openTo != null && from.isBefore(openTo) && openFrom.isBefore(to)) {
        throw new DataViolationException("message.code", "g.gtnet.maintenance.window.overlap",
            new Object[] { openFrom, openTo });
      }
    }
  }

  private List<GNet> getTargetDomains(MsgRequest msgRequest, GNetMessageCode messageCode) {
    if (messageCode.isBroadcast()) {
      if (messageCode == GNetCoreMessageCode.GT_NET_OFFLINE_ALL_C
          || FUTURE_ORIENTED_MESSAGE_CODES.contains(messageCode)) {
        return getRemotePeersWithExchange();
      }
      return List.of();
    }
    List<GNet> gnetList = new ArrayList<>();
    gnetJpaRepository.findById(msgRequest.idGNetTargetDomain).ifPresent(gnetList::add);
    return gnetList;
  }

  private List<GNet> getRemotePeersWithExchange() {
    Integer myEntryId = globalparametersJpaRepository.getGNetMyEntryID();
    List<GNet> allPeers = gnetJpaRepository.findWithConfiguredExchange().stream().filter(peer -> !peer.isOutOfService())
        .toList();
    if (myEntryId == null) {
      return allPeers;
    }
    return allPeers.stream().filter(peer -> !peer.getIdGNet().equals(myEntryId)).collect(Collectors.toList());
  }

  private int countMessagesToWrite(List<GNet> gnetList, GNetMessageCode messageCode) {
    int cost = FUTURE_ORIENTED_MESSAGE_CODES.contains(messageCode) ? 1 : gnetList.size();
    if (messageCode.isBroadcast() && !FUTURE_ORIENTED_MESSAGE_CODES.contains(messageCode)) {
      cost++;
    }
    return Math.max(cost, 1);
  }

  private void applyVisibility(GNetMessage message, String visibility) {
    if (visibility != null && !visibility.isBlank()) {
      try {
        message.setVisibility(MessageVisibility.valueOf(visibility));
      } catch (IllegalArgumentException _) {
        throw new DataViolationException("visibility", "g.gtnet.invalid.visibility", new Object[] { visibility });
      }
    }
  }

  private User getAuthenticatedUserOrNull() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    return authentication != null && authentication.getDetails() instanceof User user ? user : null;
  }
}
