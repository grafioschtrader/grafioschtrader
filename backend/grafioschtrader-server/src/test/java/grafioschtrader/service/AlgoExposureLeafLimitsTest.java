package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.algo.strategy.model.exposure.ExposureRegime;
import grafioschtrader.entities.AlgoSecurity;
import grafioschtrader.entities.Security;

/**
 * The fraction of its strategic weight an exposure signal leaves a leaf with. The rebalancing scales the leaf by it
 * after a fill, so it must equal the limit the signal booked to, and be exactly 1 and 0 for derived limits so a signal
 * without explicit limits behaves as before.
 */
class AlgoExposureLeafLimitsTest {

  @Test
  @DisplayName("A leaf of weight 10 with range 2..8 holds 20 % of its weight reduced and 80 % invested")
  void explicitLimitsAreFractionsOfTheWeight() {
    var limits = AlgoExposureSignalService.leafLimits(List.of(leaf(1, 10f, 2.0, 8.0))).get(1);
    assertThat(limits.of(ExposureRegime.REDUCED)).isEqualTo(0.2);
    assertThat(limits.of(ExposureRegime.INVESTED)).isEqualTo(0.8);
  }

  @Test
  @DisplayName("Derived limits give exactly 0 and 1, and a leaf weighted 0 holds nothing")
  void derivedLimitsAreExact() {
    var limits = AlgoExposureSignalService.leafLimits(List.of(leaf(1, 33.33f, null, null), leaf(2, 0f, null, null)));
    assertThat(limits.get(1).lower()).isZero();
    assertThat(limits.get(1).upper()).isEqualTo(1.0);
    assertThat(limits.get(2).upper()).isZero();
  }

  @Test
  @DisplayName("An instrument listed twice combines its rows like its strategic target")
  void duplicateRowsCombine() {
    var limits = AlgoExposureSignalService.leafLimits(List.of(leaf(1, 30f, null, 15.0), leaf(1, 10f, null, null)))
        .get(1);
    assertThat(limits.upper()).isEqualTo(25.0 / 40);
  }

  private static AlgoSecurity leaf(int idSecurity, float percentage, Double lower, Double upper) {
    Security security = new Security();
    security.setIdSecuritycurrency(idSecurity);
    AlgoSecurity leaf = new AlgoSecurity();
    leaf.setSecurity(security);
    leaf.setPercentage(percentage);
    leaf.setLowerPercentage(lower);
    leaf.setUpperPercentage(upper);
    return leaf;
  }
}
