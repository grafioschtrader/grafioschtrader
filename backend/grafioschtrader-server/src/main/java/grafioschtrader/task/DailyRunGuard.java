package grafioschtrader.task;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.TaskDataChange;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ITaskType;
import grafioschtrader.repository.TaskDailyClaimJpaRepository;

/**
 * Enqueues each scheduled instant of a daily job at most once. The cron method of a {@link DailyScheduledTrigger}, the
 * start-up price update and {@link DailyRunCatchUp} all go through this class. An instant is claimed in
 * {@code task_daily_claim} in the same transaction in which the task row is saved, so a concurrent caller, a
 * tenant-specific row of the same task type or a row deleted in the task monitor cannot lead to a second run of the
 * same instant.
 *
 * <p>
 * All instants are UTC, as are the cron expressions ({@code zone = BaseConstants.TIME_ZONE} on every
 * {@code @Scheduled}). The clock is read with an explicit UTC offset, independent of the JVM default zone.
 * </p>
 */
@Component
public class DailyRunGuard {

  /** How far back a missed scheduled instant is still made up. */
  static final Duration LOOK_BACK = Duration.ofHours(24);

  /**
   * Added to the clock when the latest due instant is determined, so that a cron method that the scheduler starts a
   * few milliseconds before its instant still finds that instant and not the one of the day before.
   */
  static final Duration ON_TIME_TOLERANCE = Duration.ofSeconds(5);

  private static final Logger log = LoggerFactory.getLogger(DailyRunGuard.class);

  @Autowired
  private TaskDailyClaimJpaRepository taskDailyClaimJpaRepository;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Autowired
  private Environment environment;

  /**
   * The current time in UTC.
   *
   * @return now, in UTC
   */
  public static LocalDateTime nowUtc() {
    return LocalDateTime.now(ZoneOffset.UTC);
  }

  /**
   * Determines the latest scheduled instant of a cron expression within the last 24 hours.
   *
   * @param cron   the cron expression in Spring syntax, {@code -} or blank for a switched-off job
   * @param nowUtc the reference time in UTC
   * @return the latest instant in {@code (nowUtc - 24 h, nowUtc]}, or empty when the job is switched off, the
   *         expression does not parse or it has no instant in that window
   */
  public static Optional<LocalDateTime> latestDueInstantOfCron(String cron, LocalDateTime nowUtc) {
    if (cron == null || cron.isBlank() || Scheduled.CRON_DISABLED.equals(cron.trim())) {
      return Optional.empty();
    }
    CronExpression expression;
    try {
      expression = CronExpression.parse(cron.trim());
    } catch (IllegalArgumentException e) {
      log.warn("Cron expression '{}' cannot be parsed, its daily job is not made up: {}", cron, e.getMessage());
      return Optional.empty();
    }
    LocalDateTime latest = null;
    LocalDateTime candidate = expression.next(nowUtc.minus(LOOK_BACK));
    while (candidate != null && !candidate.isAfter(nowUtc)) {
      latest = candidate;
      candidate = expression.next(candidate);
    }
    return Optional.ofNullable(latest);
  }

  /**
   * Determines the latest scheduled instant of a daily job within the last 24 hours, reading its cron expression from
   * the environment.
   *
   * @param trigger the daily job
   * @param nowUtc  the reference time in UTC
   * @return the latest instant, or empty when there is none
   */
  public Optional<LocalDateTime> latestDueInstant(DailyScheduledTrigger trigger, LocalDateTime nowUtc) {
    return latestDueInstantOfCron(environment.getProperty(trigger.getCronProperty()), nowUtc);
  }

  /**
   * Tells whether the given instant, or a later one, of a daily job has been claimed already.
   *
   * @param trigger the daily job
   * @param dueUtc  the scheduled instant in UTC
   * @return true when the instant is claimed
   */
  public boolean isClaimed(DailyScheduledTrigger trigger, LocalDateTime dueUtc) {
    LocalDateTime claimedDue = taskDailyClaimJpaRepository.findClaimedDue(trigger.getTaskType().getValue());
    return claimedDue != null && !claimedDue.isBefore(dueUtc);
  }

  /**
   * Enqueues the latest scheduled instant of a daily job, unless that instant has been claimed already. Called by the
   * cron method of the job and by the catch-up.
   *
   * @param trigger       the daily job
   * @param earliestStart the earliest start time of the new task, or null for immediately
   * @return true when a task was enqueued
   */
  @Transactional
  public boolean enqueueOnce(DailyScheduledTrigger trigger, LocalDateTime earliestStart) {
    Optional<LocalDateTime> due = latestDueInstant(trigger, nowUtc().plus(ON_TIME_TOLERANCE));
    if (due.isEmpty() || !claim(trigger.getTaskType(), due.get())) {
      return false;
    }
    TaskDataChange taskDataChange = trigger.createTaskDataChange();
    if (earliestStart != null) {
      taskDataChange.setEarliestStartTime(earliestStart);
    }
    taskDataChangeJpaRepository.save(taskDataChange);
    return true;
  }

  /**
   * Saves a task that a caller enqueues on its own conditions and claims the latest scheduled instant of the daily
   * job it stands for, in one transaction. The start-up price update uses it, so that the catch-up does not add a
   * second price update for the morning instant the start-up task already covers. The task is saved even when the
   * instant was claimed before.
   *
   * @param trigger        the daily job the task stands for
   * @param taskDataChange the task to save
   */
  @Transactional
  public void saveClaimingLatestDue(DailyScheduledTrigger trigger, TaskDataChange taskDataChange) {
    latestDueInstant(trigger, nowUtc()).ifPresent(due -> claim(trigger.getTaskType(), due));
    taskDataChangeJpaRepository.save(taskDataChange);
  }

  /**
   * Claims a scheduled instant. A missing claim row is created and committed first in a transaction of its own, the
   * conditional update then joins the transaction of the caller; see {@link TaskDailyClaimJpaRepository} for why.
   *
   * @param taskType the task type of the daily job
   * @param dueUtc   the scheduled instant in UTC
   * @return true when this call claimed the instant
   */
  private boolean claim(ITaskType taskType, LocalDateTime dueUtc) {
    byte idTask = taskType.getValue();
    taskDailyClaimJpaRepository.ensureRow(idTask);
    return taskDailyClaimJpaRepository.claim(idTask, dueUtc) == 1;
  }
}
