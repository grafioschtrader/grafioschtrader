package grafioschtrader.entities;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * Scheduler bookkeeping: the latest scheduled instant of a daily job that has been put into the task queue. The cron
 * trigger of the job, the start-up price update and the catch-up of missed daily jobs all claim an instant through a
 * conditional update of this row, so an instant is enqueued at most once. The claim is independent of the rows in
 * {@code task_data_change}: a tenant-specific row of the same task type, or a row deleted in the task monitor, does not
 * change it.
 *
 * <p>
 * System state only. It has no REST access, is not exported and holds no user or tenant reference.
 * </p>
 */
@Entity
@Table(name = TaskDailyClaim.TABNAME)
public class TaskDailyClaim {

  public static final String TABNAME = "task_daily_claim";

  /** The {@code ITaskType} value of the daily job. */
  @Id
  @Column(name = "id_task")
  private byte idTask;

  /** The latest claimed scheduled instant, in UTC. */
  @Column(name = "claimed_due")
  private LocalDateTime claimedDue;

  public TaskDailyClaim() {
  }

  public byte getIdTask() {
    return idTask;
  }

  public LocalDateTime getClaimedDue() {
    return claimedDue;
  }

}
