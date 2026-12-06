package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Purchases of an exposure signal must leave the cash reserve of an AlgoTop below 100 % untouched; otherwise the reserve
 * is used up by buying dips and reinvesting income, and a later custody fee cannot be paid.
 */
class AlgoExposureBuyableTest {

  @Test
  @DisplayName("A top level of 98 % lets purchases spend only what lies below 98 % of net equity")
  void reserveIsKept() {
    // 100'000 equity, 97'000 invested, 3'000 cash: 98'000 may be invested, so 1'000 may still be bought.
    assertThat(AlgoRebalancingService.buyable(100_000, 97_000, 3_000, 98)).isCloseTo(1_000, within(1e-9));
    // Already at 98 %: nothing more, although 2'000 cash is there.
    assertThat(AlgoRebalancingService.buyable(100_000, 98_000, 2_000, 98)).isZero();
    // Above the limit after a rally: still nothing, never a negative amount.
    assertThat(AlgoRebalancingService.buyable(100_000, 99_000, 1_000, 98)).isZero();
  }

  @Test
  @DisplayName("At 100 % the cash alone limits purchases, as before the cap existed")
  void fullyInvestedTopSpendsAllCash() {
    assertThat(AlgoRebalancingService.buyable(100_000, 97_000, 3_000, 100)).isCloseTo(3_000, within(1e-9));
  }

  @Test
  @DisplayName("Without equity nothing may be bought")
  void noEquity() {
    assertThat(AlgoRebalancingService.buyable(-500, 0, 0, 98)).isZero();
  }
}
