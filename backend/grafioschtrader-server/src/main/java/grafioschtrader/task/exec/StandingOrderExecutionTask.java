package grafioschtrader.task.exec;

import java.time.LocalDate;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import grafiosch.BaseConstants;
import grafiosch.entities.TaskDataChange;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.service.StandingOrderExecutionService;
import grafioschtrader.task.DailyRunGuard;
import grafioschtrader.task.DailyScheduledTrigger;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Scheduled task that processes due standing orders daily. Queries all active standing orders whose
 * {@code nextExecutionDate} has arrived and creates corresponding {@link grafioschtrader.entities.Transaction} entities
 * via the existing transaction pipeline.
 */
@Component
public class StandingOrderExecutionTask implements ITask, DailyScheduledTrigger {

  /** Property that holds the cron expression of this daily job; see {@link DailyScheduledTrigger}. */
  static final String CRON_PROPERTY = "gt.standing.order.execution";

  @Autowired
  private DailyRunGuard dailyRunGuard;

  @Autowired
  private StandingOrderExecutionService standingOrderExecutionService;

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.STANDING_ORDER_EXECUTION;
  }

  @Scheduled(cron = "${" + CRON_PROPERTY + "}", zone = BaseConstants.TIME_ZONE)
  public void triggerStandingOrderExecution() {
    dailyRunGuard.enqueueOnce(this, null);
  }

  @Override
  public String getCronProperty() {
    return CRON_PROPERTY;
  }

  @Override
  public TaskDataChange createTaskDataChange() {
    return new TaskDataChange(getTaskType(), TaskDataExecPriority.PRIO_NORMAL);
  }

  @Override
  public void doWork(TaskDataChange taskDataChange) throws TaskBackgroundException {
    standingOrderExecutionService.executeAllDueStandingOrders(LocalDate.now());
  }

  @Override
  public boolean canBeInterrupted() {
    return true;
  }

  @Override
  public long getTimeoutInSeconds() {
    return 1800;
  }
}
