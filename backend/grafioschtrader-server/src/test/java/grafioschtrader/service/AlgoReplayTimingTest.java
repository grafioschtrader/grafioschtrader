package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.service.AlgoReplayTiming.Step;

class AlgoReplayTimingTest {

  @Test
  @DisplayName("A step started inside another one books its time to the outer step")
  void nestedStepBooksToTheOuterStep() {
    AlgoReplayTiming timing = new AlgoReplayTiming();

    timing.measure(Step.REBALANCING, () -> timing.measure(Step.VALUATION, () -> sleep(30)));

    assertThat(timing.millis(Step.REBALANCING)).isGreaterThanOrEqualTo(25);
    assertThat(timing.millis(Step.VALUATION)).isZero();
  }

  @Test
  @DisplayName("A failure names the outermost step it occurred in and still books that step's time")
  void failureNamesTheOuterStep() {
    AlgoReplayTiming timing = new AlgoReplayTiming();

    assertThatThrownBy(() -> timing.measure(Step.MEAN_REVERSION, () -> timing.measure(Step.VALUATION, () -> {
      sleep(20);
      throw new IllegalStateException("valuation failed");
    }))).isInstanceOf(IllegalStateException.class);
    timing.markFailed();

    assertThat(timing.failedStep()).isEqualTo(Step.MEAN_REVERSION);
    assertThat(timing.millis(Step.MEAN_REVERSION)).isGreaterThanOrEqualTo(15);
  }

  @Test
  @DisplayName("A failure while an explicitly begun step is open names that step")
  void failureInsideABegunStep() {
    AlgoReplayTiming timing = new AlgoReplayTiming();
    timing.begin(Step.INIT);

    timing.markFailed();

    assertThat(timing.failedStep()).isEqualTo(Step.INIT);
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
