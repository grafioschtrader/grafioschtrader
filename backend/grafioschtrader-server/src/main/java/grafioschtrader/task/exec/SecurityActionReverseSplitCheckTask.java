package grafioschtrader.task.exec;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import grafiosch.BaseConstants;
import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.securityaction.research.NasdaqNoticeFeedService;
import grafioschtrader.service.ReverseSplitHintService;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Looks daily for securities that still have the ISIN from before a reverse split and opens a case for each. It sends
 * the ISINs of these securities to the data providers of the trading venues; the cron expression {@code -} turns it
 * off.
 * <p>
 * Reads the current notices of Nasdaq before, when the operator has switched this on.
 */
@Component
public class SecurityActionReverseSplitCheckTask implements ITask {

  private final TaskDataChangeJpaRepository tasks;
  private final NasdaqNoticeFeedService nasdaqNoticeFeedService;
  private final ReverseSplitHintService reverseSplitHintService;

  public SecurityActionReverseSplitCheckTask(TaskDataChangeJpaRepository tasks,
      NasdaqNoticeFeedService nasdaqNoticeFeedService, ReverseSplitHintService reverseSplitHintService) {
    this.tasks = tasks;
    this.nasdaqNoticeFeedService = nasdaqNoticeFeedService;
    this.reverseSplitHintService = reverseSplitHintService;
  }

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.SECURITY_ACTION_REVERSE_SPLIT_CHECK;
  }

  @Scheduled(cron = "${gt.security.action.reverse.split.cron:0 43 7 * * ?}", zone = BaseConstants.TIME_ZONE)
  public void enqueueCheck() {
    tasks.save(new TaskDataChange(getTaskType(), TaskDataExecPriority.PRIO_VERY_LOW));
  }

  @Override
  public void doWork(TaskDataChange taskDataChange) throws TaskBackgroundException {
    // The notices name the new ISIN, so that the check of the recorded splits no longer has to open a case
    nasdaqNoticeFeedService.checkAll();
    reverseSplitHintService.checkAll();
  }

  @Override
  public boolean removeAllOtherPendingJobsOfSameTask() {
    return true;
  }
}
