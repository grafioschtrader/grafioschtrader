package grafioschtrader.task.exec;

import java.util.List;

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
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.SecurityDividendPeerService;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Loads dividends from the GTNet peers: weekly for all securities without a working dividend connector whose dividends
 * are due, and for one security after it was created, lost its connector or its splits have changed. The cron
 * expression {@code -} turns the weekly run off. A peer that does not answer is no failure of the task. It has no
 * transaction, because it waits for other servers.
 */
@Component
public class SecurityDividendPeerLoadTask implements ITask {

  private final GlobalparametersJpaRepository globalparametersJpaRepository;
  private final TaskDataChangeJpaRepository tasks;
  private final SecurityDividendPeerService peerService;

  public SecurityDividendPeerLoadTask(GlobalparametersJpaRepository globalparametersJpaRepository,
      TaskDataChangeJpaRepository tasks, SecurityDividendPeerService peerService) {
    this.globalparametersJpaRepository = globalparametersJpaRepository;
    this.tasks = tasks;
    this.peerService = peerService;
  }

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.SECURITY_DIVIDEND_PEER_LOAD;
  }

  @Override
  public List<String> getAllowedEntities() {
    return List.of("", Security.class.getSimpleName());
  }

  @Override
  public boolean canBeInterrupted() {
    return true;
  }

  @Scheduled(cron = "${gt.dividend.peer.cron:0 33 6 * * SUN}", zone = BaseConstants.TIME_ZONE)
  public void enqueueLoad() {
    if (globalparametersJpaRepository.isGNetOperational()) {
      tasks.save(new TaskDataChange(getTaskType(), TaskDataExecPriority.PRIO_VERY_LOW));
    }
  }

  @Override
  public void doWork(TaskDataChange taskDataChange) throws TaskBackgroundException {
    Integer idSecuritycurrency = taskDataChange.getIdEntity();
    if (idSecuritycurrency == null) {
      peerService.loadDue();
    } else {
      // Needed without GTNet as well, because the splits may have changed
      peerService.adjustToSplits(idSecuritycurrency);
      peerService.load(List.of(idSecuritycurrency));
    }
  }
}
