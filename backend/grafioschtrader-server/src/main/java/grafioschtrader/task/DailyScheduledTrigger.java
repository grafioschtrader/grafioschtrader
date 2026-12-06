package grafioschtrader.task;

import grafiosch.entities.TaskDataChange;
import grafiosch.types.ITaskType;

/**
 * A daily job that is put into the task queue by a cron expression and whose missed scheduled instant is made up
 * within 24 hours by {@link DailyRunCatchUp}. The cron method of the job, the catch-up and the start-up price update
 * all enqueue through {@link DailyRunGuard}, which claims each scheduled instant at most once.
 */
public interface DailyScheduledTrigger {

  /**
   * Name of the property that holds the cron expression of the job, for example {@code gt.eod.cron.quotation}. The
   * value {@code -} switches the job off, as it does for {@code @Scheduled}.
   *
   * @return the property name
   */
  String getCronProperty();

  /**
   * The task type that is enqueued; also the key of the claim.
   *
   * @return the task type
   */
  ITaskType getTaskType();

  /**
   * Creates the task row with its priority, without saving it. The row targets no entity, so it is a run for all
   * tenants.
   *
   * @return the new task row
   */
  TaskDataChange createTaskDataChange();

  /**
   * Whether the job belongs to the morning chain whose members depend on the price update and must keep their time
   * offsets to it when they are made up.
   *
   * @return true for the six jobs of the morning chain, false for independent daily jobs
   */
  default boolean belongsToMorningChain() {
    return true;
  }

  /**
   * Whether the job is the price update that the other members of the morning chain depend on.
   *
   * @return true only for the price update
   */
  default boolean isChainAnchor() {
    return false;
  }
}
