package grafioschtrader.task;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ProgressStateType;

/**
 * Makes up daily jobs whose scheduled instant passed without being enqueued, because the application did not run or
 * the computer slept at that time. A desktop installation is the typical case, but a server whose backend was down
 * during the morning window benefits in the same way.
 *
 * <p>
 * Every 15 minutes each {@link DailyScheduledTrigger} is checked: when its latest instant of the last 24 hours lies
 * more than five minutes in the past and has not been claimed, it is enqueued through {@link DailyRunGuard}. Only the
 * most recent missed instant of a job is made up.
 * </p>
 *
 * <p>
 * The members of the morning chain keep their time offsets to the price update, counted from the earliest start of a
 * price update that is still waiting (for example the one the start-up task scheduled five minutes ahead), or from now.
 * With one worker in the main queue and the high priority of the price update, this gives the same order as the
 * regular schedule. It does not wait for the price update to succeed; neither does the regular schedule.
 * </p>
 *
 * <p>
 * Switched off with {@code gt.schedule.catchup=false}, which the {@code e2e} and {@code test} profiles do because they
 * schedule their tasks themselves.
 * </p>
 */
@Component
@ConditionalOnProperty(name = "gt.schedule.catchup", havingValue = "true", matchIfMissing = true)
public class DailyRunCatchUp {

  /** Time the regular cron method has to enqueue its instant before the catch-up regards the instant as missed. */
  static final Duration GRACE = Duration.ofMinutes(5);

  /**
   * Largest distance between the instant of the price update and the instant of a chain member for which the member
   * keeps its offset. The morning chain spans 66 minutes; a second daily instant of a member, such as the evening run
   * of {@code gt.hold.daily.total.update}, lies far outside and is enqueued without an offset.
   */
  static final Duration MAX_CHAIN_OFFSET = Duration.ofHours(2);

  private static final Logger log = LoggerFactory.getLogger(DailyRunCatchUp.class);

  /** A daily job whose latest instant was missed. */
  record MissedRun(DailyScheduledTrigger trigger, LocalDateTime dueUtc) {
  }

  @Autowired
  private ObjectProvider<DailyScheduledTrigger> triggers;

  @Autowired
  private DailyRunGuard dailyRunGuard;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  /**
   * Checks all daily jobs and enqueues the missed ones. The initial delay only spreads the start-up load; correctness
   * comes from the claims, not from the order in which start-up listeners run.
   */
  @Scheduled(initialDelayString = "PT2M", fixedDelayString = "PT15M")
  public void catchUpMissedRuns() {
    LocalDateTime now = DailyRunGuard.nowUtc();
    List<DailyScheduledTrigger> allTriggers = triggers.orderedStream().toList();
    List<MissedRun> missedRuns = findMissedRuns(allTriggers, now);
    if (missedRuns.isEmpty()) {
      return;
    }
    Optional<DailyScheduledTrigger> anchor = allTriggers.stream().filter(DailyScheduledTrigger::isChainAnchor)
        .findFirst();
    Optional<LocalDateTime> anchorDue = anchor.flatMap(a -> dailyRunGuard.latestDueInstant(a, now));
    missedRuns.stream().filter(m -> m.trigger().isChainAnchor()).findFirst().ifPresent(m -> enqueue(m, null));
    LocalDateTime anchorStart = anchor.map(a -> waitingStartOf(a, now)).orElse(now);
    for (MissedRun missedRun : missedRuns) {
      if (!missedRun.trigger().isChainAnchor()) {
        enqueue(missedRun, earliestStart(missedRun, anchorDue, anchorStart, now));
      }
    }
  }

  /**
   * Collects the jobs whose latest instant lies more than {@link #GRACE} in the past and is not claimed yet, ordered by
   * that instant. A failing job does not keep the others from being checked.
   */
  private List<MissedRun> findMissedRuns(List<DailyScheduledTrigger> allTriggers, LocalDateTime now) {
    List<MissedRun> missedRuns = new ArrayList<>();
    for (DailyScheduledTrigger trigger : allTriggers) {
      try {
        dailyRunGuard.latestDueInstant(trigger, now)
            .filter(due -> due.isBefore(now.minus(GRACE)) && !dailyRunGuard.isClaimed(trigger, due))
            .ifPresent(due -> missedRuns.add(new MissedRun(trigger, due)));
      } catch (RuntimeException e) {
        log.error("Daily job {} could not be checked for a missed run", trigger.getTaskType(), e);
      }
    }
    missedRuns.sort(Comparator.comparing(MissedRun::dueUtc));
    return missedRuns;
  }

  /**
   * The point from which chain members count their offsets: the latest earliest start of a waiting price update
   * without entity, when it lies in the future, otherwise now.
   */
  private LocalDateTime waitingStartOf(DailyScheduledTrigger anchor, LocalDateTime now) {
    LocalDateTime waitingStart = taskDataChangeJpaRepository.findLatestEarliestStartOfUntargeted(
        anchor.getTaskType().getValue(), ProgressStateType.PROG_WAITING.getValue());
    return waitingStart != null && waitingStart.isAfter(now) ? waitingStart : now;
  }

  /**
   * Earliest start of a made-up job. A chain member keeps its regular offset to the price update when its instant lies
   * at most {@link #MAX_CHAIN_OFFSET} after the instant of the price update; any other job starts now.
   */
  static LocalDateTime earliestStart(MissedRun missedRun, Optional<LocalDateTime> anchorDue, LocalDateTime anchorStart,
      LocalDateTime now) {
    if (!missedRun.trigger().belongsToMorningChain() || anchorDue.isEmpty()) {
      return now;
    }
    Duration offset = Duration.between(anchorDue.get(), missedRun.dueUtc());
    if (offset.isNegative() || offset.compareTo(MAX_CHAIN_OFFSET) > 0) {
      return now;
    }
    return anchorStart.plus(offset);
  }

  private void enqueue(MissedRun missedRun, LocalDateTime earliestStart) {
    try {
      if (dailyRunGuard.enqueueOnce(missedRun.trigger(), earliestStart)) {
        log.info("Made up daily job {} of the missed instant {} UTC{}", missedRun.trigger().getTaskType(),
            missedRun.dueUtc(), earliestStart == null ? "" : ", earliest start " + earliestStart + " UTC");
      }
    } catch (RuntimeException e) {
      log.error("Daily job {} of the missed instant {} UTC could not be made up", missedRun.trigger().getTaskType(),
          missedRun.dueUtc(), e);
    }
  }
}
