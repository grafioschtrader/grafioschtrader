package grafiosch.gnet;

import java.time.LocalDateTime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Lazy;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.entities.TaskDataChange;
import grafiosch.gnet.dataset.GNetDatasetRegistry;
import grafiosch.gnet.model.MsgRequest;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.TaskDataExecPriority;
import grafiosch.types.TaskTypeBase;

/**
 * Lifecycle listener for GTNet that handles startup and shutdown tasks.
 *
 * On startup, schedules a background task to check peer status via ping. When peers respond to pings, both sides
 * automatically update each other's online status - no explicit online announcement is needed.
 *
 * On shutdown, broadcasts GT_NET_OFFLINE_ALL_C to inform peers the server is going offline (immediate notification is
 * needed since failed pings would take too long to detect).
 *
 * Both handlers only execute when GTNet is enabled and set up, which requires all of: the deployment property
 * {@code g.use.gtnet} (default true), the global parameter {@code g.gnet.use} in the database, and a configured
 * {@code g.gnet.my.entry.id}.
 *
 * The shutdown broadcast can additionally be suppressed on its own with {@code g.gnet.offline.announce=false}, which
 * leaves GTNet fully usable during the run. It is worth setting during development because the broadcast contacts every
 * peer sequentially and blocks the shutdown thread for up to {@code g.gnet.connection.timeout} seconds per peer.
 *
 * @see GNetCoreMessageCode#GT_NET_OFFLINE_ALL_C
 */
@Component
public class GNetLifecycleListener {

  private static final Logger log = LoggerFactory.getLogger(GNetLifecycleListener.class);

  /** Delay in seconds before the GTNet server status check task runs after startup. */
  private static final int STARTUP_DELAY_SECONDS = 30;

  @Autowired
  @Lazy
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  @Lazy
  private GNetMessageSubmissionService messageSubmissionService;

  @Autowired
  @Lazy
  private GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Autowired
  private GNetDatasetRegistry datasetRegistry;

  /**
   * Whether the offline announcement is sent on shutdown. Set to false to skip the blocking peer broadcast for a faster
   * shutdown; GTNet stays fully usable during the run.
   */
  @Value("${g.gnet.offline.announce:true}")
  private boolean offlineAnnounce;

  /**
   * Schedules the GTNet server status check task when the application is fully started.
   *
   * Instead of directly checking peer status (which would block startup), this method schedules a background task to
   * run after a 30-second delay. This ensures:
   * <ul>
   * <li>The server is fully accessible from outside before checking peers</li>
   * <li>Users can access the UI immediately without waiting for network operations</li>
   * <li>Unreachable peers don't delay application startup</li>
   * </ul>
   *
   * @param event the application ready event
   */
  @EventListener(ApplicationReadyEvent.class)
  public void onApplicationReady(ApplicationReadyEvent event) {
    if (checkGNetIsUsedAndSetup()) {
      try {
        // Ensure local server shows as online
        ensureLocalServerOnlineStatus();
        publishDatasets();

        log.info("Scheduling GTNet server status check task to run in {} seconds", STARTUP_DELAY_SECONDS);
        TaskDataChange taskDataChange = new TaskDataChange(TaskTypeBase.GTNET_SERVER_STATUS_CHECK,
            TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now().plusSeconds(STARTUP_DELAY_SECONDS));
        taskDataChangeJpaRepository.save(taskDataChange);
        log.info("GTNet server status check task scheduled successfully");
      } catch (Exception e) {
        log.error("Failed to schedule GTNet server status check task", e);
      }
    }
  }

  /**
   * Ensures the local GTNet server entry has SOS_ONLINE status. The local server is always online when the application
   * is running.
   */
  private void ensureLocalServerOnlineStatus() {
    Integer myEntryId = globalparametersJpaRepository.getGNetMyEntryID();
    if (myEntryId != null) {
      GNet myGNet = gnetJpaRepository.findById(myEntryId).orElse(null);
      if (myGNet != null && myGNet.getServerOnline() != GNetServerOnlineStatusTypes.SOS_ONLINE) {
        myGNet.setServerOnline(GNetServerOnlineStatusTypes.SOS_ONLINE);
        gnetJpaRepository.save(myGNet);
        log.info("Set local GTNet server status to ONLINE");
      }
    }
  }

  /**
   * Announces the datasets this version of the application can answer. It runs before the status check, whose ping
   * carries the announcement to every peer, so an update or a changed deployment switch becomes known with the start.
   */
  private void publishDatasets() {
    gnetJpaRepository.findById(globalparametersJpaRepository.getGNetMyEntryID()).filter(datasetRegistry::publish)
        .ifPresent(gnetJpaRepository::save);
  }

  /**
   * Publishes GT_NET_OFFLINE_ALL_C when the application is shutting down.
   *
   * Uses ContextClosedEvent to send the offline announcement before Spring context destruction begins. This gives peers
   * advance notice that the server is going offline.
   *
   * Skipped entirely when {@code g.gnet.offline.announce} is false, without even querying the global parameters.
   *
   * @param event the context closed event
   */
  @EventListener(ContextClosedEvent.class)
  public void onContextClosed(ContextClosedEvent event) {
    if (!offlineAnnounce) {
      log.info("GTNet offline announcement disabled by g.gnet.offline.announce=false, skipping");
      return;
    }
    if (checkGNetIsUsedAndSetup()) {
      try {
        log.info("Publishing GT_NET_OFFLINE_ALL_C to all peers");
        MsgRequest msgRequest = new MsgRequest();
        msgRequest.messageCode = GNetCoreMessageCode.GT_NET_OFFLINE_ALL_C.name();
        messageSubmissionService.submitMsg(msgRequest);
        log.info("Successfully published offline announcement to GTNet peers");
      } catch (Exception e) {
        log.error("Failed to publish offline announcement to GTNet peers", e);
      }
    }
  }

  private boolean checkGNetIsUsedAndSetup() {
    if (!globalparametersJpaRepository.isGNetOperational()) {
      log.debug("GTNet is disabled or has no own entry configured, skipping GTNet lifecycle handling");
      return false;
    }
    return true;
  }
}
