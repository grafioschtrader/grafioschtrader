package grafiosch.task.exec;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.gnet.GNetServerOnlineStatusTypes;
import grafiosch.gnet.GNetStatusCheckService;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafiosch.types.TaskTypeBase;

/**
 * Background task that refreshes the online status of every configured GTNet peer.
 *
 * <p>
 * Orchestration only — the actual probe and DB update logic lives in {@link GNetStatusCheckService} so that an
 * administrator can trigger the same check on a single peer from the UI without duplicating code.
 *
 * <p>
 * Scheduling: one run is queued 30 seconds after application startup (see {@code GNetLifecycleListener}). The task does
 * not schedule itself recurrently.
 */
@Component
public class GNetServerStatusCheckTask implements ITask {

  private static final Logger log = LoggerFactory.getLogger(GNetServerStatusCheckTask.class);

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  private GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  private GNetStatusCheckService statusCheckService;

  @Override
  public ITaskType getTaskType() {
    return TaskTypeBase.GTNET_SERVER_STATUS_CHECK;
  }

  @Override
  public void doWork(TaskDataChange taskDataChange) throws TaskBackgroundException {
    if (!globalparametersJpaRepository.isGNetOperational()) {
      log.debug("GTNet is disabled or has no own entry configured, skipping server status check");
      return;
    }

    Integer myEntryId = globalparametersJpaRepository.getGNetMyEntryID();
    GNet myGNet = gnetJpaRepository.findById(myEntryId).orElse(null);
    if (myGNet == null) {
      log.warn("GTNet my entry not found with ID: {}", myEntryId);
      return;
    }

    List<GNet> allPeers = gnetJpaRepository.findWithConfiguredExchange();
    log.info("Starting GTNet server status check for {} peers", allPeers.size());

    int checkedCount = 0;
    int onlineCount = 0;

    for (GNet peer : allPeers) {
      if (peer.getIdGNet().equals(myEntryId)) {
        continue;
      }
      if (peer.isOutOfService() || statusCheckService.isUnderMaintenance(peer)) {
        // Retired peers are gone for good and peers inside an announced window are deliberately left alone; counting
        // either of them as "checked" would misreport the result of this run.
        continue;
      }
      if (peer.getGnetConfig() == null || peer.getGnetConfig().getTokenRemote() == null) {
        // Outbound handshake incomplete — we cannot ping. Reset any stale ONLINE flag set
        // by an inbound handshake envelope so the UI does not show a false positive.
        statusCheckService.markUnverifiable(peer);
        continue;
      }
      checkedCount++;
      GNet updated = statusCheckService.checkAndUpdatePeer(peer, myGNet);
      if (updated.getServerOnline() == GNetServerOnlineStatusTypes.SOS_ONLINE) {
        onlineCount++;
      }
    }

    log.info("GTNet server status check completed: {}/{} peers online", onlineCount, checkedCount);
  }

  @Override
  public boolean removeAllOtherPendingJobsOfSameTask() {
    return true;
  }
}
