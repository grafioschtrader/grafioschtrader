package grafioschtrader.repository;

import java.time.LocalDateTime;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.TaskDailyClaim;

/**
 * Claims of the scheduled instants of daily jobs, see {@link TaskDailyClaim}.
 *
 * <p>
 * A claim is made in two steps: {@link #ensureRow} creates a missing row in a transaction of its own, then
 * {@link #claim} updates the row inside the transaction of the caller, together with the task it enqueues. Creating
 * the row in the transaction of the caller would let two concurrent callers either both hold a lock on the same gap
 * (when the update of a missing row comes first) or a shared lock on the same new row (when the insert comes first),
 * and then wait for each other, which InnoDB resolves as a deadlock.
 * </p>
 */
public interface TaskDailyClaimJpaRepository extends JpaRepository<TaskDailyClaim, Byte> {

  /**
   * Creates the claim row of a daily job with an instant far in the past when it does not exist yet, and commits it
   * at once. Repeated and concurrent calls change nothing.
   *
   * @param idTask the {@code ITaskType} value of the daily job
   */
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  @Modifying
  @Query(value = "INSERT IGNORE INTO task_daily_claim (id_task, claimed_due) VALUES (?1, '1970-01-01')",
      nativeQuery = true)
  void ensureRow(byte idTask);

  /**
   * Claims a scheduled instant of a daily job whose claim row exists. The conditional update is atomic in the
   * database: of two callers that claim the same instant, exactly one changes the row; the other waits for the row
   * lock, re-evaluates the condition on the committed row and changes nothing.
   *
   * @param idTask the {@code ITaskType} value of the daily job
   * @param dueUtc the scheduled instant in UTC
   * @return 1 when this call claimed the instant, 0 when the same or a later instant was claimed before
   */
  @Modifying
  @Query(value = "UPDATE task_daily_claim SET claimed_due = ?2 WHERE id_task = ?1 AND claimed_due < ?2",
      nativeQuery = true)
  int claim(byte idTask, LocalDateTime dueUtc);

  /**
   * Returns the latest claimed instant of a daily job.
   *
   * @param idTask the {@code ITaskType} value of the daily job
   * @return the claimed instant in UTC, or null when the job has no claim row yet
   */
  @Query("SELECT c.claimedDue FROM TaskDailyClaim c WHERE c.idTask = ?1")
  LocalDateTime findClaimedDue(byte idTask);
}
