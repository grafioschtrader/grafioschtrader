package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.webpush.WebPushOutcome;
import grafioschtrader.service.AlgoAlarmPushProgress.Outcome;

/** Per-device progress of the push step of an alarm: what a retry addresses and how the step ends. */
class AlgoAlarmPushProgressTest {

  @Test
  @DisplayName("One device 201, another 503: only the second stays pending, and the retry completes as ACCEPTED")
  void retryAddressesOnlyPendingDevice() {
    AlgoAlarmPushProgress first = AlgoAlarmPushProgress.start(List.of(1, 2))
        .apply(Map.of(1, WebPushOutcome.ACCEPTED, 2, WebPushOutcome.TRANSIENT));
    assertThat(first.done()).isFalse();
    assertThat(first.pending()).containsExactly(2);
    AlgoAlarmPushProgress restored = AlgoAlarmPushProgress.fromJson(first.toJson());
    assertThat(restored).isEqualTo(first);
    AlgoAlarmPushProgress second = restored.apply(Map.of(2, WebPushOutcome.ACCEPTED));
    assertThat(second.done()).isTrue();
    assertThat(second.completedOutcome()).isEqualTo(Outcome.ACCEPTED);
  }

  @Test
  @DisplayName("Gone, rejected and vanished devices are dropped; with one acceptance the step is PARTIAL")
  void droppedDevices() {
    AlgoAlarmPushProgress progress = AlgoAlarmPushProgress.start(List.of(1, 2, 3, 4))
        .apply(Map.of(1, WebPushOutcome.ACCEPTED, 2, WebPushOutcome.GONE, 3, WebPushOutcome.REJECTED));
    assertThat(progress.done()).isTrue();
    assertThat(progress.dropped()).containsExactly(2, 3, 4);
    assertThat(progress.completedOutcome()).isEqualTo(Outcome.PARTIAL);
    assertThat(AlgoAlarmPushProgress.start(List.of(5)).apply(Map.of(5, WebPushOutcome.REJECTED)).completedOutcome())
        .isEqualTo(Outcome.REJECTED);
  }

  @Test
  @DisplayName("The TTL is the time remaining to 24 hours after the alarm; an older alarm has none left")
  void remainingWindow() {
    LocalDateTime alert = LocalDateTime.of(2026, 12, 7, 8, 0);
    assertThat(AlgoAlarmPushProgress.remaining(alert, alert.plusHours(3))).isEqualTo(Duration.ofHours(21));
    assertThat(AlgoAlarmPushProgress.remaining(alert, alert.plusHours(25))).isNegative();
  }

  @Test
  @DisplayName("A retry restarts the push step only after NO_DEVICE, DISABLED or REJECTED")
  void retryReset() {
    assertThat(AlgoAlarmPushProgress.resetsOnRetry("NO_DEVICE")).isTrue();
    assertThat(AlgoAlarmPushProgress.resetsOnRetry("DISABLED")).isTrue();
    assertThat(AlgoAlarmPushProgress.resetsOnRetry("REJECTED")).isTrue();
    assertThat(AlgoAlarmPushProgress.resetsOnRetry("ACCEPTED")).isFalse();
    assertThat(AlgoAlarmPushProgress.resetsOnRetry("EXPIRED")).isFalse();
    assertThat(AlgoAlarmPushProgress.isSuccess("PARTIAL")).isTrue();
    assertThat(AlgoAlarmPushProgress.isSuccess("NO_DEVICE")).isFalse();
  }
}
