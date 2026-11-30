package grafiosch.task.exec;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import grafiosch.BaseConstants;
import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.entities.GNetMessage;
import grafiosch.entities.GNetMessageAttempt;
import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.gnet.AcceptRequestTypes;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageAttemptService;
import grafiosch.gnet.GNetMessageCodeRegistry;
import grafiosch.gnet.GNetProtocolDescriptor;
import grafiosch.gnet.GNetServerOnlineStatusTypes;
import grafiosch.gnet.GNetServerStateTypes;
import grafiosch.gnet.GNetTimeoutHelper;
import grafiosch.gnet.MessageParamDateParser;
import grafiosch.gnet.SendReceivedType;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.m2m.client.BaseDataClient;
import grafiosch.m2m.client.BaseDataClient.SendResult;
import grafiosch.repository.GNetConfigJpaRepository;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GNetMessageAttemptJpaRepository;
import grafiosch.repository.GNetMessageJpaRepository;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafiosch.types.TaskDataExecPriority;
import grafiosch.types.TaskTypeBase;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Background task that delivers pending future-oriented GTNet messages and handles cleanup.
 *
 * <p>
 * This task handles delivery of broadcast messages that are future-oriented:
 * <ul>
 * <li>GT_NET_MAINTENANCE_ALL_C (24) - Maintenance window announcements</li>
 * <li>GT_NET_OPERATION_DISCONTINUED_ALL_C (25) - Server discontinuation notices</li>
 * <li>GT_NET_MAINTENANCE_CANCEL_ALL_C (26) - Cancellation of maintenance</li>
 * <li>GT_NET_OPERATION_DISCONTINUED_CANCEL_ALL_C (27) - Cancellation of discontinuation</li>
 * </ul>
 * </p>
 *
 * <p>
 * The task performs:
 * <ul>
 * <li>Scheduled execution every 5 hours (configurable via g.gnet.future.message.cron)</li>
 * <li>Immediate execution when any of the four message types is sent</li>
 * <li>Creates GNetMessageAttempt entries for remotes whose handshake completed after the message</li>
 * <li>Delivers pending messages (hasSend = false) to their targets</li>
 * <li>Handles cancellation logic - deletes pending attempts if original not yet delivered</li>
 * <li>Cleans up entries when message dates are in the past</li>
 * </ul>
 * </p>
 */
@Component
public class GNetFutureMessageDeliveryTask implements ITask {

  private static final Logger log = LoggerFactory.getLogger(GNetFutureMessageDeliveryTask.class);

  /** Message codes for future-oriented messages */
  private static final List<Byte> FUTURE_MESSAGE_CODES = List.of(
      GNetCoreMessageCode.GT_NET_MAINTENANCE_ALL_C.getValue(),
      GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_ALL_C.getValue(),
      GNetCoreMessageCode.GT_NET_MAINTENANCE_CANCEL_ALL_C.getValue(),
      GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_CANCEL_ALL_C.getValue());

  /** Message codes for original announcements (not cancellations) */
  private static final List<Byte> ANNOUNCEMENT_MESSAGE_CODES = List.of(
      GNetCoreMessageCode.GT_NET_MAINTENANCE_ALL_C.getValue(),
      GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_ALL_C.getValue());

  @Autowired
  private GNetMessageAttemptJpaRepository gnetMessageAttemptJpaRepository;

  @Autowired
  private GNetMessageJpaRepository gnetMessageJpaRepository;

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  private GNetConfigJpaRepository gnetConfigJpaRepository;

  @Autowired
  private GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeRepository;

  @Autowired
  private BaseDataClient baseDataClient;

  @Autowired
  private ObjectMapper objectMapper;

  @Autowired
  private GNetMessageCodeRegistry messageCodeRegistry;

  @Autowired
  private GNetMessageAttemptService messageAttemptService;

  @Override
  public ITaskType getTaskType() {
    return TaskTypeBase.GTNET_FUTURE_MESSAGE_DELIVERY;
  }

  /**
   * Scheduled method that creates the delivery task. Runs at the configured cron expression (default: every 5 hours).
   */
  @Scheduled(cron = "${g.gnet.future.message.cron:0 0 */5 * * ?}", zone = BaseConstants.TIME_ZONE)
  public void createDeliveryTask() {
    if (!globalparametersJpaRepository.isGNetOperational()) {
      log.debug("GTNet is disabled or has no own entry configured, skipping future message delivery");
      return;
    }
    log.info("Scheduling GTNet future message delivery task");
    TaskDataChange taskDataChange = new TaskDataChange(getTaskType(), TaskDataExecPriority.PRIO_NORMAL);
    taskDataChangeRepository.save(taskDataChange);
  }

  @Override
  public void doWork(TaskDataChange taskDataChange) throws TaskBackgroundException {
    if (!globalparametersJpaRepository.isGNetOperational()) {
      log.debug("GTNet is disabled or has no own entry configured, skipping future message delivery");
      return;
    }

    Integer myEntryId = globalparametersJpaRepository.getGNetMyEntryID();
    GNet myGNet = gnetJpaRepository.findById(myEntryId).orElse(null);
    if (myGNet == null) {
      log.warn("GTNet entry {} not found", myEntryId);
      return;
    }

    // Step 1: Create GNetMessageAttempt entries for new partners
    createAttemptsForNewPartners(myGNet);

    // Step 2: Process cancellation messages
    processCancellationMessages();

    // Step 3: Take peers out of service before delivery so no due peer is contacted once more
    int retired = applyAnnouncedShutdowns();

    // Step 4: Deliver pending messages
    int delivered = deliverPendingMessages(myGNet);

    // Step 5: Terminally classify attempts whose announcement is no longer effective
    int expired = expireAttemptsForExpiredMessages();

    log.info("GTNet future message delivery completed. Delivered: {}, Expired: {}, Out of service: {}", delivered,
        expired, retired);
  }

  /**
   * Puts every peer whose announced shutdown date has been reached permanently out of service.
   *
   * <p>
   * The date itself is cleared in the same step. It has served its purpose — the terminal status carries the fact from
   * here on — and leaving it would make an administrator who resets the status by hand be overruled at the next run.
   * All entity kinds of the peer are closed as well, so a supplier query that only looks at the per-kind state drops it
   * too.
   * </p>
   *
   * @return the number of peers taken out of service in this run
   */
  private int applyAnnouncedShutdowns() {
    List<GNet> due = gnetJpaRepository.findByCloseStartDateLessThanEqual(LocalDate.now());
    int retired = 0;
    for (GNet peer : due) {
      peer.setCloseStartDate(null);
      if (!peer.isOutOfService()) {
        peer.setServerOnline(GNetServerOnlineStatusTypes.SOS_OUT_OF_SERVICE);
        peer.getGnetEntities().forEach(entity -> {
          entity.setServerState(GNetServerStateTypes.SS_CLOSED);
          entity.setAcceptRequest(AcceptRequestTypes.AC_CLOSED);
        });
        retired++;
        log.info("Peer {} reached its announced shutdown date and is now out of service", peer.getDomainRemoteName());
      }
      gnetJpaRepository.save(peer);
    }
    return retired;
  }

  /**
   * Creates GNetMessageAttempt entries for remote instances whose handshake completed after a pending future-oriented
   * message was created.
   */
  private void createAttemptsForNewPartners(GNet myGNet) {
    // Get all future-oriented messages we sent that are still valid
    List<GNetMessage> futureMessages = gnetMessageJpaRepository
        .findBySendRecvAndMessageCodeIn(SendReceivedType.SEND.getValue(), ANNOUNCEMENT_MESSAGE_CODES);

    for (GNetMessage message : futureMessages) {
      // Skip if message dates are in the past
      if (isMessageExpired(message)) {
        continue;
      }

      LocalDateTime messageTimestamp = message.getTimestamp();

      // Find all GNetConfig entries (completed handshakes) that occurred after this message
      List<GNetConfig> newPartners = gnetConfigJpaRepository.findByHandshakeTimestampAfter(messageTimestamp);

      for (GNetConfig config : newPartners) {
        // Skip our own entry
        if (config.getIdGNet().equals(myGNet.getIdGNet())) {
          continue;
        }

        // Check if attempt already exists
        Optional<GNetMessageAttempt> existing = gnetMessageAttemptJpaRepository
            .findByIdGNetMessageAndIdGNet(message.getIdGNetMessage(), config.getIdGNet());

        if (existing.isEmpty()) {
          GNetMessageAttempt attempt = new GNetMessageAttempt(config.getIdGNet(), message.getIdGNetMessage());
          gnetMessageAttemptJpaRepository.save(attempt);
          log.info("Created GNetMessageAttempt for new partner {} for message {}", config.getIdGNet(),
              message.getIdGNetMessage());
        }
      }
    }
  }

  /**
   * Processes cancellation messages. For recipients who haven't received the original message, both attempts are
   * deleted. For recipients who received the original, the cancellation is queued for delivery.
   */
  private void processCancellationMessages() {
    List<GNetMessage> cancellationMessages = gnetMessageJpaRepository.findBySendRecvAndMessageCodeIn(
        SendReceivedType.SEND.getValue(), List.of(GNetCoreMessageCode.GT_NET_MAINTENANCE_CANCEL_ALL_C.getValue(),
            GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_CANCEL_ALL_C.getValue()));

    for (GNetMessage cancellation : cancellationMessages) {
      Integer originalMessageId = cancellation.getIdOriginalMessage();
      if (originalMessageId == null) {
        continue;
      }

      List<GNetMessageAttempt> cancellationAttempts = gnetMessageAttemptJpaRepository
          .findByIdGNetMessageAndHasSendFalse(cancellation.getIdGNetMessage());

      for (GNetMessageAttempt cancellationAttempt : cancellationAttempts) {
        // Check if the original message was delivered to this target
        Optional<GNetMessageAttempt> originalAttempt = gnetMessageAttemptJpaRepository
            .findByIdGNetMessageAndIdGNet(originalMessageId, cancellationAttempt.getIdGNet());

        if (originalAttempt.isPresent()) {
          if (!originalAttempt.get().isHasSend()) {
            // Original not yet delivered - delete both attempts, send neither
            gnetMessageAttemptJpaRepository.deleteByIdGNetMessageAndIdGNet(originalMessageId,
                cancellationAttempt.getIdGNet());
            gnetMessageAttemptJpaRepository.deleteByIdGNetMessageAndIdGNet(cancellation.getIdGNetMessage(),
                cancellationAttempt.getIdGNet());
            log.info("Deleted pending original {} and cancellation {} for target {} (neither sent)", originalMessageId,
                cancellation.getIdGNetMessage(), cancellationAttempt.getIdGNet());
          }
          // If original was delivered (hasSend = true), keep cancellation for delivery
        }
      }
    }
  }

  /**
   * Delivers pending messages to their targets.
   *
   * @return number of messages successfully delivered
   */
  private int deliverPendingMessages(GNet myGNet) {
    List<GNetMessageAttempt> pendingAttempts = gnetMessageAttemptJpaRepository
        .findPendingFutureMessages(FUTURE_MESSAGE_CODES);

    int delivered = 0;

    // Group attempts by message for efficient processing
    Map<Integer, List<GNetMessageAttempt>> attemptsByMessage = pendingAttempts.stream()
        .collect(Collectors.groupingBy(GNetMessageAttempt::getIdGNetMessage));

    for (Map.Entry<Integer, List<GNetMessageAttempt>> entry : attemptsByMessage.entrySet()) {
      Integer messageId = entry.getKey();
      List<GNetMessageAttempt> attempts = entry.getValue();

      Optional<GNetMessage> messageOpt = gnetMessageJpaRepository.findById(messageId);
      if (messageOpt.isEmpty()) {
        continue;
      }

      GNetMessage message = messageOpt.get();

      // Skip if message is expired (only for non-cancellation messages)
      if (isAnnouncementMessage(message) && isMessageExpired(message)) {
        continue;
      }

      // Build the payload model for the message
      Object payloadModel = buildPayloadModel(message);

      for (GNetMessageAttempt attempt : attempts) {
        Optional<GNet> targetOpt = gnetJpaRepository.findById(attempt.getIdGNet());
        if (targetOpt.isEmpty()) {
          continue;
        }

        GNet targetGNet = targetOpt.get();

        // A peer that has gone out of service is never contacted again.
        if (targetGNet.isOutOfService()) {
          attempt.markPeerOutOfService();
          gnetMessageAttemptJpaRepository.save(attempt);
          continue;
        }

        // Check if handshake is complete (tokenRemote exists)
        if (targetGNet.getGnetConfig() == null || targetGNet.getGnetConfig().getTokenRemote() == null) {
          attempt.markWaitingForHandshake();
          gnetMessageAttemptJpaRepository.save(attempt);
          continue;
        }

        String failure = sendMessageToTarget(myGNet, targetGNet, message, payloadModel);
        if (failure == null) {
          attempt.recordSuccessfulTry();
          delivered++;
          log.info("Delivered message {} to target {}", messageId, targetGNet.getDomainRemoteName());
        } else {
          attempt.recordFailedTry(failure);
        }
        gnetMessageAttemptJpaRepository.save(attempt);
      }

      messageAttemptService.refreshDeliveryStatus(message);
    }

    return delivered;
  }

  /**
   * Sends a message to a specific target.
   *
   * @return null on success, otherwise a bounded diagnostic for the persisted attempt
   */
  private String sendMessageToTarget(GNet myGNet, GNet targetGNet, GNetMessage message, Object payloadModel) {
    try {
      MessageEnvelope envelope = new MessageEnvelope(myGNet, message);
      if (payloadModel != null) {
        envelope.payload = objectMapper.convertValue(payloadModel, JsonNode.class);
      }

      String tokenRemote = targetGNet.getGnetConfig().getTokenRemote();
      SendResult result = baseDataClient.sendToMsgWithStatus(tokenRemote, targetGNet.getDomainRemoteName(), envelope,
          GNetTimeoutHelper.resolveTimeout(targetGNet, globalparametersJpaRepository));

      if (result.isFailed()) {
        log.warn("Failed to deliver message {} to {}: httpError={}, statusCode={}, reachable={}, errorMsg={}",
            message.getIdGNetMessage(), targetGNet.getDomainRemoteName(), result.httpError(), result.httpStatusCode(),
            result.serverReachable(), result.errorMessage());
        return GNetMessageAttemptService.describeFailure(result);
      }

      if (!result.isAccepted()) {
        // The bytes may well have arrived: the HTTP status is 200 for every protocol outcome, so a refusal shows only
        // in the answering code. Counting one as sent would retire an attempt the peer never processed.
        log.warn("Message {} to {} not accepted: response was null, invalid, or an error ({})",
            message.getIdGNetMessage(), targetGNet.getDomainRemoteName(),
            result.response() != null ? result.response().errorMsgCode : null);
        return GNetMessageAttemptService.describeFailure(result);
      }

      return null;
    } catch (Exception e) {
      log.warn("Failed to send message {} to {}: {}", message.getIdGNetMessage(), targetGNet.getDomainRemoteName(),
          e.getMessage());
      return GNetMessageAttemptService.describeFailure(e);
    }
  }

  /**
   * Builds the payload model for a message based on its parameters. Converts message parameters to a Map that can be
   * serialized as JSON payload.
   */
  private Object buildPayloadModel(GNetMessage message) {
    GNetProtocolDescriptor descriptor = messageCodeRegistry.getDescriptor(message.getMessageCodeValue());

    if (descriptor == null || descriptor.model() == null) {
      return null;
    }

    try {
      // Convert GNetMessageParam map to simple String map for JSON serialization
      Map<String, String> paramValues = message.getGnetMessageParamMap().entrySet().stream()
          .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().getParamValue()));

      // Convert the map to the typed model class using ObjectMapper
      return objectMapper.convertValue(paramValues, descriptor.model());
    } catch (Exception e) {
      log.warn("Failed to build payload model for message {}: {}", message.getIdGNetMessage(), e.getMessage());
      return null;
    }
  }

  /**
   * Stops retrying attempts for announcements whose effective dates have passed while retaining their outcome until the
   * parent message reaches the normal message-retention threshold.
   *
   * @return number of entries newly classified as expired
   */
  private int expireAttemptsForExpiredMessages() {
    int expired = 0;

    // Find all announcement messages we sent
    List<GNetMessage> announcementMessages = gnetMessageJpaRepository
        .findBySendRecvAndMessageCodeIn(SendReceivedType.SEND.getValue(), ANNOUNCEMENT_MESSAGE_CODES);

    for (GNetMessage message : announcementMessages) {
      if (isMessageExpired(message)) {
        List<GNetMessageAttempt> attempts = gnetMessageAttemptJpaRepository
            .findByIdGNetMessage(message.getIdGNetMessage());
        for (GNetMessageAttempt attempt : attempts) {
          if (!attempt.getAttemptStatus().isTerminal()) {
            attempt.markExpired();
            gnetMessageAttemptJpaRepository.save(attempt);
            expired++;
          }
        }
        messageAttemptService.refreshDeliveryStatus(message);
      }
    }

    return expired;
  }

  /**
   * Checks if a message is expired (its effective date has passed).
   *
   * @param message the sent announcement to test
   * @return true when the window has ended or the shutdown date has passed
   */
  private boolean isMessageExpired(GNetMessage message) {
    return MessageParamDateParser.isAnnouncementExpired(message);
  }

  /**
   * Checks if a message is an announcement (not a cancellation).
   */
  private boolean isAnnouncementMessage(GNetMessage message) {
    byte code = message.getMessageCodeValue();
    return ANNOUNCEMENT_MESSAGE_CODES.contains(code);
  }

  @Override
  public boolean removeAllOtherPendingJobsOfSameTask() {
    return true;
  }
}
