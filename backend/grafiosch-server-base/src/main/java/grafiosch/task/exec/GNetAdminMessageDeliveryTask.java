package grafiosch.task.exec;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMessage;
import grafiosch.entities.GNetMessageAttempt;
import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageAttemptService;
import grafiosch.gnet.GNetTimeoutHelper;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.m2m.client.BaseDataClient;
import grafiosch.m2m.client.BaseDataClient.SendResult;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GNetMessageAttemptJpaRepository;
import grafiosch.repository.GNetMessageJpaRepository;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafiosch.types.TaskTypeBase;

/**
 * Background task that delivers pending GTNet admin messages to multiple targets.
 *
 * <p>
 * This task handles delivery of admin messages (GT_NET_ADMIN_MESSAGE_SEL_C) that were created via multi-select in the
 * GNetAdminMessagesComponent. Unlike immediate delivery, this allows the UI to respond quickly while delivery happens
 * asynchronously.
 * </p>
 *
 * <p>
 * The task performs:
 * <ul>
 * <li>Immediate execution when triggered by submitMsgToMultiple()</li>
 * <li>Queries pending GNetMessageAttempt entries for admin messages</li>
 * <li>Delivers messages via BaseDataClient.sendToMsgWithStatus()</li>
 * <li>Marks entries as hasSend=true on successful delivery</li>
 * </ul>
 * </p>
 */
@Component
public class GNetAdminMessageDeliveryTask implements ITask {

  private static final Logger log = LoggerFactory.getLogger(GNetAdminMessageDeliveryTask.class);

  /** Message code for admin messages */
  private static final List<Byte> ADMIN_MESSAGE_CODES = List
      .of(GNetCoreMessageCode.GT_NET_ADMIN_MESSAGE_SEL_C.getValue());

  @Autowired
  private GNetMessageAttemptJpaRepository gnetMessageAttemptJpaRepository;

  @Autowired
  private GNetMessageJpaRepository gnetMessageJpaRepository;

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  private GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  private BaseDataClient baseDataClient;

  @Autowired
  private GNetMessageAttemptService messageAttemptService;

  @Override
  public ITaskType getTaskType() {
    return TaskTypeBase.GTNET_ADMIN_MESSAGE_DELIVERY;
  }

  @Override
  public void doWork(TaskDataChange taskDataChange) throws TaskBackgroundException {
    if (!globalparametersJpaRepository.isGNetOperational()) {
      log.debug("GTNet is disabled or has no own entry configured, skipping admin message delivery");
      return;
    }

    Integer myEntryId = globalparametersJpaRepository.getGNetMyEntryID();
    GNet myGNet = gnetJpaRepository.findById(myEntryId).orElse(null);
    if (myGNet == null) {
      log.warn("GTNet entry {} not found", myEntryId);
      return;
    }

    // Deliver pending admin messages
    int delivered = deliverPendingMessages(myGNet);

    log.info("GTNet admin message delivery completed. Delivered: {}", delivered);
  }

  /**
   * Delivers pending admin messages to their targets.
   *
   * @return number of messages successfully delivered
   */
  private int deliverPendingMessages(GNet myGNet) {
    List<GNetMessageAttempt> pendingAttempts = gnetMessageAttemptJpaRepository
        .findPendingFutureMessages(ADMIN_MESSAGE_CODES);

    int delivered = 0;

    // Group attempts by message for efficient processing
    Map<Integer, List<GNetMessageAttempt>> attemptsByMessage = pendingAttempts.stream()
        .collect(Collectors.groupingBy(GNetMessageAttempt::getIdGNetMessage));

    for (Map.Entry<Integer, List<GNetMessageAttempt>> entry : attemptsByMessage.entrySet()) {
      Integer messageId = entry.getKey();
      List<GNetMessageAttempt> attempts = entry.getValue();

      Optional<GNetMessage> messageOpt = gnetMessageJpaRepository.findById(messageId);
      if (messageOpt.isEmpty()) {
        log.warn("Message {} not found, skipping {} attempts", messageId, attempts.size());
        continue;
      }

      GNetMessage message = messageOpt.get();

      for (GNetMessageAttempt attempt : attempts) {
        Optional<GNet> targetOpt = gnetJpaRepository.findById(attempt.getIdGNet());
        if (targetOpt.isEmpty()) {
          continue;
        }

        GNet targetGNet = targetOpt.get();

        if (targetGNet.isOutOfService()) {
          attempt.markPeerOutOfService();
          gnetMessageAttemptJpaRepository.save(attempt);
          continue;
        }

        // Check if handshake is complete (tokenRemote exists)
        if (targetGNet.getGnetConfig() == null || targetGNet.getGnetConfig().getTokenRemote() == null) {
          log.debug("Target {} has no completed handshake, skipping", targetGNet.getDomainRemoteName());
          attempt.markWaitingForHandshake();
          gnetMessageAttemptJpaRepository.save(attempt);
          continue;
        }

        String failure = sendMessageToTarget(myGNet, targetGNet, message);
        if (failure == null) {
          attempt.recordSuccessfulTry();
          delivered++;
          log.info("Delivered admin message {} to target {}", messageId, targetGNet.getDomainRemoteName());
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
  private String sendMessageToTarget(GNet myGNet, GNet targetGNet, GNetMessage message) {
    try {
      MessageEnvelope envelope = new MessageEnvelope(myGNet, message);

      String tokenRemote = targetGNet.getGnetConfig().getTokenRemote();
      SendResult result = baseDataClient.sendToMsgWithStatus(tokenRemote, targetGNet.getDomainRemoteName(), envelope,
          GNetTimeoutHelper.resolveTimeout(targetGNet, globalparametersJpaRepository));

      if (result.isFailed()) {
        log.warn("Failed to deliver admin message {} to {}: httpError={}, statusCode={}, reachable={}, errorMsg={}",
            message.getIdGNetMessage(), targetGNet.getDomainRemoteName(), result.httpError(), result.httpStatusCode(),
            result.serverReachable(), result.errorMessage());
        return GNetMessageAttemptService.describeFailure(result);
      }

      if (!result.isAccepted()) {
        // The bytes may well have arrived: the HTTP status is 200 for every protocol outcome, so a refusal shows only
        // in the answering code. Counting one as sent would retire an attempt the peer never processed.
        log.warn("Admin message {} to {} not accepted: response was null, invalid, or an error ({})",
            message.getIdGNetMessage(), targetGNet.getDomainRemoteName(),
            result.response() != null ? result.response().errorMsgCode : null);
        return GNetMessageAttemptService.describeFailure(result);
      }

      return null;
    } catch (Exception e) {
      log.warn("Failed to send admin message {} to {}: {}", message.getIdGNetMessage(),
          targetGNet.getDomainRemoteName(), e.getMessage());
      return GNetMessageAttemptService.describeFailure(e);
    }
  }

  @Override
  public boolean removeAllOtherPendingJobsOfSameTask() {
    return true;
  }
}
