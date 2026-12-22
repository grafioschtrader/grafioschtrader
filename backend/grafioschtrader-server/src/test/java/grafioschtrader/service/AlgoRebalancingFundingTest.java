package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.algo.strategy.model.rebalacing.RebalancingTop;
import grafioschtrader.entities.AlgoAssetclass;

/**
 * Funding of a triggered purchase out of the overweight classes, with the numbers of a fully invested portfolio whose
 * overweight is spread over several classes that each stay inside the tolerance of 8 percentage points.
 */
class AlgoRebalancingFundingTest {

  private static final double EQUITY = 100_000;
  private final RebalancingTop config = config();

  @Test
  @DisplayName("An underweight beyond the tolerance is paid for by the overweight classes in proportion")
  void underweightIsFundedProportionallyFromOverweights() {
    // Bonds 30 % target, 20 % held: triggered. Equities +6, commodities +4: both inside the tolerance.
    var inputs = List.of(input(1, 30, 20_000), input(2, 30, 36_000), input(3, 20, 24_000), input(4, 20, 20_000));
    var sales = AlgoRebalancingPlanBuilder.fundingSales(inputs, EQUITY, EQUITY, config, Set.of(), 0);
    assertThat(sales).containsOnlyKeys(2, 3);
    assertThat(sales.get(2)).isCloseTo(6_000, within(1e-6));
    assertThat(sales.get(3)).isCloseTo(4_000, within(1e-6));
  }

  @Test
  @DisplayName("Cash is spent first; only the part it cannot cover is sold")
  void cashCoversPartOfThePurchase() {
    var inputs = List.of(input(1, 30, 20_000), input(2, 30, 34_000), input(3, 40, 42_000));
    var sales = AlgoRebalancingPlanBuilder.fundingSales(inputs, EQUITY, EQUITY, config, Set.of(), 4_000);
    assertThat(sales.get(2)).isCloseTo(4_000, within(1e-6));
    assertThat(sales.get(3)).isCloseTo(2_000, within(1e-6));
  }

  @Test
  @DisplayName("Nothing is sold when the cash suffices or no class is triggered")
  void noFundingWithoutShortfall() {
    var triggered = List.of(input(1, 30, 20_000), input(2, 70, 70_000));
    assertThat(AlgoRebalancingPlanBuilder.fundingSales(triggered, EQUITY, EQUITY, config, Set.of(), 10_000)).isEmpty();
    var inside = List.of(input(1, 30, 25_000), input(2, 70, 75_000));
    assertThat(AlgoRebalancingPlanBuilder.fundingSales(inside, EQUITY, EQUITY, config, Set.of(), 0)).isEmpty();
  }

  @Test
  @DisplayName("A class committed by the checkpoint counts as triggered although it is back inside its band")
  void committedClassIsFunded() {
    var inputs = List.of(input(1, 30, 25_000), input(2, 70, 75_000));
    var sales = AlgoRebalancingPlanBuilder.fundingSales(inputs, EQUITY, EQUITY, config, Set.of(1), 0);
    assertThat(sales.get(2)).isCloseTo(5_000, within(1e-6));
  }

  @Test
  @DisplayName("An owned class below its explicit lower limit is bought to that limit and funded by the overweight")
  void ownedClassIsBoughtToItsLowerLimit() {
    // Owned class: target 20 % of the budget, explicit lower 15 %, held 5,000: requested 10,000 up to 15,000.
    var owned = ranged(1, 20, 5_000, true, 15.0, null);
    // Strategic class: target 80 %, held 90,000; 10 points over target, inside a tolerance of 12.
    var strategic = input(2, 80, 90_000);
    RebalancingTop wide = config();
    wide.setThresholdPercentage(12);
    assertThat(AlgoRebalancingPlanBuilder.classRequest(owned, EQUITY, EQUITY, wide, false, false)).isCloseTo(10_000,
        within(1e-6));
    var sales = AlgoRebalancingPlanBuilder.fundingSales(List.of(owned, strategic), EQUITY, EQUITY, wide, Set.of(),
        5_000);
    assertThat(sales).containsOnlyKeys(2);
    assertThat(sales.get(2)).isCloseTo(5_000, within(1e-6));
  }

  @Test
  @DisplayName("An owned class inside its limits or with derived limits is never traded")
  void ownedClassInsideItsLimitsIsNotTraded() {
    assertThat(AlgoRebalancingPlanBuilder.classRequest(ranged(1, 20, 18_000, true, 15.0, null), EQUITY, EQUITY, config,
        true, true)).isNull();
    assertThat(
        AlgoRebalancingPlanBuilder.classRequest(ranged(1, 20, 0, true, null, null), EQUITY, EQUITY, config, true, true))
            .isNull();
  }

  @Test
  @DisplayName("An owned class above its explicit upper limit is sold to that limit, not to its target")
  void ownedClassIsSoldToItsUpperLimit() {
    assertThat(AlgoRebalancingPlanBuilder.classRequest(ranged(1, 20, 19_000, true, null, 15.0), EQUITY, EQUITY, config,
        false, false)).isCloseTo(-4_000, within(1e-6));
  }

  @Test
  @DisplayName("A strategic class above its explicit upper limit is sold back to its target")
  void strategicClassAboveExplicitUpperReturnsToTarget() {
    // Target 50 %, explicit upper 60 %, held 61,000: outside the upper limit, so the class returns to 50,000. The
    // configured tolerance of 20 would not have triggered it.
    var input = ranged(1, 50, 61_000, false, null, 60.0);
    RebalancingTop wide = config();
    wide.setThresholdPercentage(20);
    assertThat(AlgoRebalancingPlanBuilder.classRequest(input, EQUITY, EQUITY, wide, false, false)).isCloseTo(-11_000,
        within(1e-6));
    assertThat(AlgoRebalancingPlanBuilder.classRequest(ranged(1, 50, 59_000, false, null, 60.0), EQUITY, EQUITY, wide,
        false, false)).isNull();
  }

  @Test
  @DisplayName("Below the lower AlgoTop limit a strategic class below its target is triggered, one above it is not")
  void topBelowLowerLimitTriggersUnderweightStrategicClasses() {
    assertThat(AlgoRebalancingPlanBuilder.classRequest(input(1, 30, 27_000), EQUITY, EQUITY, config, false, true))
        .isCloseTo(3_000, within(1e-6));
    assertThat(AlgoRebalancingPlanBuilder.classRequest(input(1, 30, 27_000), EQUITY, EQUITY, config, false, false))
        .isNull();
    assertThat(AlgoRebalancingPlanBuilder.classRequest(input(2, 30, 33_000), EQUITY, EQUITY, config, false, true))
        .isNull();
  }

  @Test
  @DisplayName("The derived class range is exactly the trigger boundary, also for a range above 100 %")
  void derivedRangeIsTheTriggerBoundary() {
    RebalancingTop wide = config();
    wide.setThresholdPercentage(10);
    // Target 30 %, tolerance 10: the range is 20..40 % of the budget, so 20,000 holds and 19,999 trades.
    assertThat(AlgoRebalancingPlanBuilder.classRequest(input(1, 30, 20_000), EQUITY, EQUITY, wide, false, false))
        .isNull();
    assertThat(AlgoRebalancingPlanBuilder.classRequest(input(1, 30, 19_999), EQUITY, EQUITY, wide, false, false))
        .isCloseTo(10_001, within(1e-6));
    // Target 95 %, tolerance 10: the upper limit 105 % is not clamped, so 105,000 holds and 105,001 trades.
    assertThat(AlgoRebalancingPlanBuilder.classRequest(input(2, 95, 105_000), EQUITY, EQUITY, wide, false, false))
        .isNull();
    assertThat(AlgoRebalancingPlanBuilder.classRequest(input(2, 95, 105_001), EQUITY, EQUITY, wide, false, false))
        .isCloseTo(-10_001, within(1e-6));
  }

  private static AlgoRebalancingPlanBuilder.BucketInput ranged(int id, double targetPercentage, double actual,
      boolean owned, Double lower, Double upper) {
    AlgoAssetclass bucket = new AlgoAssetclass();
    bucket.setIdAlgoAssetclassSecurity(id);
    bucket.setPercentage((float) targetPercentage);
    bucket.setLowerPercentage(lower);
    bucket.setUpperPercentage(upper);
    return new AlgoRebalancingPlanBuilder.BucketInput(bucket, List.of(), owned, targetPercentage, actual,
        AlgoAllocationRange.classRange(bucket, targetPercentage, 1, owned, 8));
  }

  private static AlgoRebalancingPlanBuilder.BucketInput input(int id, double targetPercentage, double actual) {
    AlgoAssetclass bucket = new AlgoAssetclass();
    bucket.setIdAlgoAssetclassSecurity(id);
    return new AlgoRebalancingPlanBuilder.BucketInput(bucket, List.of(), false, targetPercentage, actual);
  }

  private static RebalancingTop config() {
    RebalancingTop config = new RebalancingTop();
    config.setThresholdPercentage(8);
    config.setTimePeriodPerYear(4);
    return config;
  }
}
