package grafioschtrader.task.exec;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import grafiosch.BaseConstants;
import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.gtnet.SecurityActionPeerService;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Asks the GTNet peers weekly for security actions of the public instruments in use and of all unsettled cases. This
 * also finds actions no data provider has reported. The regular check names these instruments to every peer that offers
 * the dataset; the cron expression {@code -} turns it off.
 */
@Component
public class SecurityActionPeerCheckTask implements ITask {

  private final GlobalparametersJpaRepository globalparametersJpaRepository;
  private final TaskDataChangeJpaRepository tasks;
  private final SecurityActionPeerService peerService;

  public SecurityActionPeerCheckTask(GlobalparametersJpaRepository globalparametersJpaRepository,
      TaskDataChangeJpaRepository tasks, SecurityActionPeerService peerService) {
    this.globalparametersJpaRepository = globalparametersJpaRepository;
    this.tasks = tasks;
    this.peerService = peerService;
  }

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.SECURITY_ACTION_PEER_CHECK;
  }

  @Scheduled(cron = "${gt.security.action.peer.cron:0 13 5 * * SAT}", zone = BaseConstants.TIME_ZONE)
  public void enqueueCheck() {
    if (globalparametersJpaRepository.isGNetOperational()) {
      tasks.save(new TaskDataChange(getTaskType(), TaskDataExecPriority.PRIO_VERY_LOW));
    }
  }

  @Override
  public void doWork(TaskDataChange taskDataChange) throws TaskBackgroundException {
    peerService.checkAll();
  }

  @Override
  public boolean removeAllOtherPendingJobsOfSameTask() {
    return true;
  }
}
