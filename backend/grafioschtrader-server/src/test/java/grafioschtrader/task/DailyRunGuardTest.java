package grafioschtrader.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.TimeZone;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.entities.TaskDataChange;
import grafiosch.types.ITaskType;
import grafioschtrader.task.DailyRunCatchUp.MissedRun;
import grafioschtrader.types.TaskTypeExtended;

/**
 * The time arithmetic of the catch-up of missed daily jobs: which scheduled instant is due, and when a made-up member
 * of the morning chain may start. The instants are computed against explicit UTC times, so the results must not
 * depend on the default zone of the JVM.
 */
class DailyRunGuardTest {

  private static final String EOD = "0 54 05 * * ?";

  private static final LocalDateTime EOD_DUE = LocalDateTime.of(2026, 3, 10, 5, 54);

  @Test
  @DisplayName("The latest instant of the last 24 hours is due, independent of the default zone")
  void latestDueInstantInOtherDefaultZone() {
    TimeZone saved = TimeZone.getDefault();
    try {
      TimeZone.setDefault(TimeZone.getTimeZone("America/Los_Angeles"));
      assertThat(DailyRunGuard.latestDueInstantOfCron(EOD, LocalDateTime.of(2026, 3, 10, 14, 0))).contains(EOD_DUE);
      assertThat(DailyRunGuard.latestDueInstantOfCron(EOD, LocalDateTime.of(2026, 3, 10, 5, 53)))
          .contains(EOD_DUE.minusDays(1));
      assertThat(DailyRunGuard.latestDueInstantOfCron(EOD, EOD_DUE)).contains(EOD_DUE);
    } finally {
      TimeZone.setDefault(saved);
    }
  }

  @Test
  @DisplayName("Of two daily instants the later passed one is due")
  void latestOfTwoDailyInstants() {
    String twice = "0 0 07,22 * * ?";
    assertThat(DailyRunGuard.latestDueInstantOfCron(twice, LocalDateTime.of(2026, 3, 10, 21, 0)))
        .contains(LocalDateTime.of(2026, 3, 10, 7, 0));
    assertThat(DailyRunGuard.latestDueInstantOfCron(twice, LocalDateTime.of(2026, 3, 10, 6, 0)))
        .contains(LocalDateTime.of(2026, 3, 9, 22, 0));
  }

  @Test
  @DisplayName("A weekly instant older than 24 hours is not due")
  void weeklyInstantOutsideWindow() {
    // 10 March 2026 is a Tuesday, the last Sunday instant lies two days back
    assertThat(DailyRunGuard.latestDueInstantOfCron("0 0 12 * * SUN", LocalDateTime.of(2026, 3, 10, 14, 0))).isEmpty();
  }

  @Test
  @DisplayName("A switched-off, blank or invalid cron expression has no due instant")
  void noInstantForDisabledOrInvalid() {
    LocalDateTime now = LocalDateTime.of(2026, 3, 10, 14, 0);
    assertThat(DailyRunGuard.latestDueInstantOfCron("-", now)).isEmpty();
    assertThat(DailyRunGuard.latestDueInstantOfCron(" ", now)).isEmpty();
    assertThat(DailyRunGuard.latestDueInstantOfCron(null, now)).isEmpty();
    assertThat(DailyRunGuard.latestDueInstantOfCron("not a cron", now)).isEmpty();
  }

  @Test
  @DisplayName("A chain member keeps its offset to the waiting price update")
  void chainMemberKeepsOffset() {
    LocalDateTime now = LocalDateTime.of(2026, 3, 10, 14, 0);
    LocalDateTime anchorStart = now.plusMinutes(5);
    MissedRun standingOrder = new MissedRun(new Trigger(true), LocalDateTime.of(2026, 3, 10, 6, 15));
    assertThat(DailyRunCatchUp.earliestStart(standingOrder, Optional.of(EOD_DUE), anchorStart, now))
        .isEqualTo(anchorStart.plusMinutes(21));
  }

  @Test
  @DisplayName("An independent job, a distant second instant and a member before the anchor start now")
  void otherJobsStartNow() {
    LocalDateTime now = LocalDateTime.of(2026, 3, 10, 23, 0);
    LocalDateTime anchorStart = now.plusMinutes(5);
    MissedRun ecb = new MissedRun(new Trigger(false), LocalDateTime.of(2026, 3, 10, 18, 0));
    MissedRun eveningTotal = new MissedRun(new Trigger(true), LocalDateTime.of(2026, 3, 10, 22, 0));
    MissedRun beforeAnchor = new MissedRun(new Trigger(true), EOD_DUE.minusMinutes(10));
    assertThat(DailyRunCatchUp.earliestStart(ecb, Optional.of(EOD_DUE), anchorStart, now)).isEqualTo(now);
    assertThat(DailyRunCatchUp.earliestStart(eveningTotal, Optional.of(EOD_DUE), anchorStart, now)).isEqualTo(now);
    assertThat(DailyRunCatchUp.earliestStart(beforeAnchor, Optional.of(EOD_DUE), anchorStart, now)).isEqualTo(now);
    assertThat(DailyRunCatchUp.earliestStart(eveningTotal, Optional.empty(), anchorStart, now)).isEqualTo(now);
  }

  private record Trigger(boolean chain) implements DailyScheduledTrigger {
    @Override
    public String getCronProperty() {
      return "unused";
    }

    @Override
    public ITaskType getTaskType() {
      return TaskTypeExtended.STANDING_ORDER_EXECUTION;
    }

    @Override
    public TaskDataChange createTaskDataChange() {
      return null;
    }

    @Override
    public boolean belongsToMorningChain() {
      return chain;
    }
  }
}
