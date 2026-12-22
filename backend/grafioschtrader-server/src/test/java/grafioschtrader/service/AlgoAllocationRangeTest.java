package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.entities.AlgoAssetclass;
import grafioschtrader.entities.AlgoSecurity;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.AlgoTopAssetSecurity;

/** Range resolution with figures computed by hand from the derivation table of the allocation ranges. */
class AlgoAllocationRangeTest {

  @Test
  @DisplayName("A derived class range is the class tolerance on both sides, also above 100 %")
  void derivedClassRangeIsTheToleranceUnclamped() {
    var range = AlgoAllocationRange.classRange(node(new AlgoAssetclass(), 95f, null, null), 95, 1, false, 10);
    assertThat(range.lower()).isEqualTo(85);
    assertThat(range.upper()).isEqualTo(105);
    assertThat(range.below()).isEqualTo(10);
    assertThat(range.above()).isEqualTo(10);
    assertThat(range.anyExplicit()).isFalse();
  }

  @Test
  @DisplayName("An explicit limit replaces the derived limit of its own side only")
  void explicitSideOverridesOnlyItsSide() {
    var range = AlgoAllocationRange.classRange(node(new AlgoAssetclass(), 50f, null, 70.0), 50, 1, false, 8);
    assertThat(range.lower()).isEqualTo(42);
    assertThat(range.upper()).isEqualTo(70);
    assertThat(range.lowerExplicit()).isFalse();
    assertThat(range.upperExplicit()).isTrue();
  }

  @Test
  @DisplayName("An owned class and the AlgoTop derive 0 up to their target")
  void ownedAndTopDeriveZeroToTarget() {
    var owned = AlgoAllocationRange.classRange(node(new AlgoAssetclass(), 30f, null, null), 30, 1, true, 8);
    assertThat(owned.lower()).isZero();
    assertThat(owned.upper()).isEqualTo(30);
    var top = AlgoAllocationRange.top(node(new AlgoTop(), 90f, 80.0, null));
    assertThat(top.lower()).isEqualTo(80);
    assertThat(top.upper()).isEqualTo(90);
  }

  @Test
  @DisplayName("A scaled class scales its explicit limits by the same factor as its target")
  void explicitLimitsFollowTheScaledTarget() {
    var range = AlgoAllocationRange.classRange(node(new AlgoAssetclass(), 40f, 30.0, 50.0), 20, 0.5, false, 8);
    assertThat(range.lower()).isEqualTo(15);
    assertThat(range.upper()).isEqualTo(25);
  }

  @Test
  @DisplayName("A signal leaf derives 0 up to its weight and keeps explicit limits as its regime targets")
  void signalLeafRange() {
    var derived = AlgoAllocationRange.signalLeafRange(node(new AlgoSecurity(), 10f, null, null));
    assertThat(derived.lower()).isZero();
    assertThat(derived.upper()).isEqualTo(10);
    var explicit = AlgoAllocationRange.signalLeafRange(node(new AlgoSecurity(), 10f, 2.0, 8.0));
    assertThat(explicit.lower()).isEqualTo(2);
    assertThat(explicit.upper()).isEqualTo(8);
    assertThat(AlgoAllocationRange.violation(node(new AlgoSecurity(), 10f, 2.0, 12.0), AlgoAllocationRange.Role.SIGNAL))
        .isEqualTo("lower ≤ upper ≤ percentage");
  }

  @Test
  @DisplayName("Converting a class range to shares of net equity multiplies target and widths by the top target")
  void onBaseConvertsToEquityShares() {
    var range = AlgoAllocationRange.classRange(node(new AlgoAssetclass(), 50f, 40.0, 70.0), 50, 1, false, 8).onBase(80);
    assertThat(range.target()).isEqualTo(40);
    assertThat(range.lower()).isCloseTo(32, within(1e-9));
    assertThat(range.upper()).isCloseTo(56, within(1e-9));
  }

  @Test
  @DisplayName("Readiness order: strategic keeps the target inside, owned uses it as the ceiling")
  void violationDependsOnTheRole() {
    var leaf = node(new AlgoSecurity(), 40f, 30.0, 50.0);
    assertThat(AlgoAllocationRange.violation(leaf, AlgoAllocationRange.Role.STRATEGIC)).isNull();
    assertThat(AlgoAllocationRange.violation(leaf, AlgoAllocationRange.Role.OWNED))
        .isEqualTo("lower ≤ upper ≤ percentage");
    var ceiling = node(new AlgoSecurity(), 40f, 10.0, 40.0);
    assertThat(AlgoAllocationRange.violation(ceiling, AlgoAllocationRange.Role.OWNED)).isNull();
    assertThat(
        AlgoAllocationRange.violation(node(new AlgoSecurity(), 40f, 45.0, null), AlgoAllocationRange.Role.STRATEGIC))
            .isEqualTo("lower ≤ percentage ≤ upper");
  }

  @Test
  @DisplayName("Save validation refuses a reversed range and a limit on a node without a target")
  void saveValidation() {
    assertThatThrownBy(() -> AlgoAllocationRange.validateLimits(node(new AlgoSecurity(), 40f, 60.0, 50.0)))
        .isInstanceOf(DataViolationException.class);
    assertThatThrownBy(() -> AlgoAllocationRange.validateLimits(node(new AlgoSecurity(), null, 10.0, null)))
        .isInstanceOf(DataViolationException.class);
    assertThatThrownBy(() -> AlgoAllocationRange.validateLimits(node(new AlgoSecurity(), 40f, null, 101.0)))
        .isInstanceOf(DataViolationException.class);
    AlgoAllocationRange.validateLimits(node(new AlgoSecurity(), 40f, 30.0, 50.0));
  }

  @Test
  @DisplayName("Normalising a weight rescales its explicit limits and clamps them to 0..100")
  void rescaleClamps() {
    var leaf = node(new AlgoSecurity(), 60f, 50.0, 80.0);
    AlgoAllocationRange.rescaleLimits(leaf, 1.5);
    assertThat(leaf.getLowerPercentage()).isEqualTo(75);
    assertThat(leaf.getUpperPercentage()).isEqualTo(100);
  }

  @Test
  @DisplayName("Mean Reversion caps equal the target amounts with derived limits and follow an explicit bucket upper")
  void meanReversionCaps() {
    var top = node(new AlgoTop(), 80f, null, null);
    var bucket = node(new AlgoAssetclass(), 25f, null, null);
    var member = node(new AlgoSecurity(), 50f, null, null);
    var caps = AlgoAllocationRange.meanReversionCaps(100_000, top, bucket, member);
    assertThat(caps.top()).isEqualTo(80_000);
    assertThat(caps.bucket()).isEqualTo(20_000);
    assertThat(caps.member()).isEqualTo(10_000);
    bucket.setUpperPercentage(20.0);
    assertThat(AlgoAllocationRange.meanReversionCaps(100_000, top, bucket, member).bucket()).isEqualTo(16_000);
  }

  private static <T extends AlgoTopAssetSecurity> T node(T node, Float percentage, Double lower, Double upper) {
    node.setPercentage(percentage);
    node.setLowerPercentage(lower);
    node.setUpperPercentage(upper);
    return node;
  }
}
