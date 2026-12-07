package grafioschtrader.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;

import grafioschtrader.algo.strategy.model.AlgoStrategyImplementationType;
import grafioschtrader.dto.AlgoTopReadiness;
import grafioschtrader.dto.AlgoTopReadiness.Issue;
import grafioschtrader.entities.AlgoAssetclass;
import grafioschtrader.entities.AlgoSecurity;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityBondTerms;
import grafioschtrader.entities.SecuritySimulationMetadata;
import grafioschtrader.repository.AlgoAssetclassJpaRepository;
import grafioschtrader.repository.AlgoStrategyJpaRepository;
import grafioschtrader.repository.WatchlistJpaRepository;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.SpecialInvestmentInstruments;

/** One small hierarchy per finding, checked without Spring or a database. */
class AlgoTopReadinessServiceTest {
  private static final String REBALANCING_CONFIG = """
      {"timePeriodPerYear":4,"thresholdPercentage":5,"securityDeviationPercentage":5.0,"maxTradedSecuritiesPerAssetclass":3}""";

  private final AlgoStrategyJpaRepository strategyRepository = mock(AlgoStrategyJpaRepository.class);
  private final WatchlistJpaRepository watchlists = mock(WatchlistJpaRepository.class);
  private final AlgoTopReadinessService service = new AlgoTopReadinessService(mock(AlgoAssetclassJpaRepository.class),
      strategyRepository, watchlists, mock(MessageSource.class));
  private final List<AlgoStrategy> strategies = new ArrayList<>();
  private AlgoTop top;
  private AlgoAssetclass bucket;

  @BeforeEach
  void setup() {
    top = new AlgoTop();
    top.setIdAlgoAssetclassSecurity(1);
    top.setIdTenant(7);
    top.setName("R");
    top.setPercentage(AlgoTop.DEFAULT_PERCENTAGE);
    bucket = bucket(2, 100f, member(3, 100f, 30));
    strategies.add(strategy(1, AlgoStrategyImplementationType.AS_HOLDING_TOP_REBALANCING, REBALANCING_CONFIG));
    when(strategyRepository.findByIdTenantAndIdAlgoAssetclassSecurityInOrderByIdAlgoRuleStrategy(anyInt(), any()))
        .thenReturn(strategies);
  }

  @Test
  @DisplayName("A missing weighting or a maximum investment out of range blocks")
  void invalidWeights() {
    bucket.getAlgoSecurityList().getFirst().setPercentage(null);
    assertBlocked(check(bucket), AlgoTopReadinessService.WEIGHT_INVALID, 3);
    bucket.getAlgoSecurityList().getFirst().setPercentage(100f);
    top.setPercentage(null);
    assertBlocked(check(bucket), AlgoTopReadinessService.TOP_WEIGHT_INVALID, 1);
  }

  @Test
  @DisplayName("A top level that may invest 100 % is reported on its percentage, without blocking")
  void fullyInvestedTopIsReported() {
    top.setPercentage(100f);
    AlgoTopReadiness readiness = check(bucket);
    assertTrue(readiness.readyForReplay());
    assertTrue(readiness.readyForRebalancing());
    assertEquals(List.of(AlgoTopReadinessService.TOP_FULLY_INVESTED), codes(readiness));
    assertEquals("percentage", readiness.issues().getFirst().field());
    assertEquals(1, readiness.issues().getFirst().idNode());

    // A target below 100 keeps the reserve, unless an explicit upper limit lets the top level invest all of it again.
    top.setPercentage(AlgoTop.DEFAULT_PERCENTAGE);
    assertTrue(check(bucket).issues().isEmpty());
    top.setUpperPercentage(100.0);
    assertEquals(List.of(AlgoTopReadinessService.TOP_FULLY_INVESTED), codes(check(bucket)));
  }

  @Test
  @DisplayName("Without a portfolio rebalance a replay is possible, the comparison is not")
  void noRebalancing() {
    strategies.clear();
    AlgoTopReadiness readiness = check(bucket);
    assertTrue(readiness.readyForReplay());
    assertFalse(readiness.readyForRebalancing());
    assertEquals(List.of(AlgoTopReadinessService.REBALANCING_MISSING), codes(readiness));
  }

  @Test
  @DisplayName("An incomplete portfolio rebalance and an invalid class band block")
  void rebalancingConfiguration() {
    strategies.set(0,
        strategy(1, AlgoStrategyImplementationType.AS_HOLDING_TOP_REBALANCING, "{\"timePeriodPerYear\":4}"));
    assertBlocked(check(bucket), AlgoTopReadinessService.REBALANCING_CONFIG, 1);
    strategies.set(0, strategy(1, AlgoStrategyImplementationType.AS_HOLDING_TOP_REBALANCING, REBALANCING_CONFIG));
    bucket.setMaxTradedSecuritiesPerAssetclass(0);
    assertBlocked(check(bucket), AlgoTopReadinessService.BAND_INVALID, 2);
  }

  @Test
  @DisplayName("A security in two asset classes blocks only when a Mean Reversion Dip decides for it")
  void ambiguousSecurity() {
    AlgoAssetclass second = bucket(4, 50f, member(5, 100f, 30));
    bucket.setPercentage(50f);
    AlgoTopReadiness readiness = check(bucket, second);
    assertTrue(readiness.readyForReplay());
    assertEquals(List.of(AlgoTopReadinessService.SECURITY_AMBIGUOUS), codes(readiness));

    strategies.add(strategy(3, AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_MEAN_REVERSION_DIP, "not json"));
    readiness = check(bucket, second);
    assertFalse(readiness.readyForReplay());
    Map<String, Boolean> blocking = readiness.issues().stream()
        .collect(Collectors.toMap(Issue::code, Issue::blocking, (a, _) -> a));
    assertTrue(blocking.get(AlgoTopReadinessService.SECURITY_AMBIGUOUS));
    assertTrue(blocking.get(AlgoTopReadinessService.MEAN_REVERSION_CONFIG));
    // No watchlist is linked, so the security cannot be on it.
    assertTrue(blocking.get(AlgoTopReadinessService.MEAN_REVERSION_WATCHLIST));
  }

  @Test
  @DisplayName("A direct bond without a coupon rate blocks; a zero coupon or an equity does not")
  void bondWithoutCouponRate() {
    Security security = bucket.getAlgoSecurityList().getFirst().getSecurity();
    security.getAssetClass().setCategoryType(AssetclassType.FIXED_INCOME);
    AlgoTopReadiness readiness = check(bucket);
    assertBlocked(readiness, AlgoTopReadinessService.BOND_COUPON_MISSING, 3);
    assertEquals(AlgoTopReadinessService.FIELD_DISTRIBUTION, readiness.issues().getFirst().field());

    SecurityBondTerms bondTerms = new SecurityBondTerms();
    bondTerms.setCouponRate(0.0);
    SecuritySimulationMetadata metadata = new SecuritySimulationMetadata();
    metadata.setBondTerms(bondTerms);
    security.setSimulationMetadata(metadata);
    assertTrue(check(bucket).issues().isEmpty());

    security.setSimulationMetadata(null);
    security.getAssetClass().setCategoryType(AssetclassType.EQUITIES);
    assertTrue(check(bucket).issues().isEmpty());
  }

  private AlgoTopReadiness check(AlgoAssetclass... buckets) {
    return service.check(top, List.of(buckets), Locale.ENGLISH);
  }

  @Test
  void exposureDraftDoesNotBlockButInvalidActiveConfigBlocksReplayAndMonitoring() {
    var exposure = strategy(top.getId(), AlgoStrategyImplementationType.AS_EXPOSURE_SIGNAL, "{}");
    exposure.setIdAlgoRuleStrategy(20);
    exposure.setActivatable(false);
    strategies.add(exposure);
    assertTrue(check(bucket).readyForReplay());
    exposure.setActivatable(true);
    var readiness = check(bucket);
    assertFalse(readiness.readyForReplay());
    assertFalse(readiness.readyForRebalancing(), "portfolio monitoring trades the signal, so it is blocked as well");
    assertTrue(codes(readiness).contains("algo.readiness.exposure.config"));
  }

  @Test
  void exposureRejectsParentChildOverlapAndMeanReversionOnControlledLeaf() {
    String config = "{\"signalBinding\":\"SIGNAL_OWN\",\"sampleFrequency\":\"SAMPLE_DAILY\","
        + "\"enterExpression\":\"PRICE > 100\",\"exitExpression\":\"PRICE < 100\"}";
    var parent = strategy(top.getId(), AlgoStrategyImplementationType.AS_EXPOSURE_SIGNAL, config);
    parent.setIdAlgoRuleStrategy(20);
    var leaf = strategy(3, AlgoStrategyImplementationType.AS_EXPOSURE_SIGNAL, config);
    leaf.setIdAlgoRuleStrategy(21);
    strategies.add(parent);
    strategies.add(leaf);
    assertTrue(codes(check(bucket)).contains("algo.readiness.exposure.overlap"));
    leaf.setAlgoStrategyImplementations(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_MEAN_REVERSION_DIP);
    assertTrue(codes(check(bucket)).contains("algo.readiness.exposure.overlap"));
  }

  @Test
  @DisplayName("A leaf controlled by a signal keeps lower ≤ upper ≤ weight; equal limits are only reported as inert")
  void signalLeafRangeOrderAndInertLimits() {
    String config = "{\"signalBinding\":\"SIGNAL_OWN\",\"sampleFrequency\":\"SAMPLE_DAILY\","
        + "\"enterExpression\":\"PRICE > 100\",\"exitExpression\":\"PRICE < 100\"}";
    var signal = strategy(2, AlgoStrategyImplementationType.AS_EXPOSURE_SIGNAL, config);
    signal.setIdAlgoRuleStrategy(20);
    strategies.add(signal);
    AlgoSecurity leaf = bucket.getAlgoSecurityList().getFirst();
    leaf.setLowerPercentage(20.0);
    leaf.setUpperPercentage(80.0);
    assertTrue(check(bucket).issues().isEmpty(), "a range below the weight is the signal order");

    leaf.setUpperPercentage(95.0);
    leaf.setPercentage(90f);
    assertBlocked(check(bucket), AlgoTopReadinessService.RANGE_ORDER, 3);

    leaf.setPercentage(100f);
    leaf.setLowerPercentage(60.0);
    leaf.setUpperPercentage(60.0);
    var readiness = check(bucket);
    assertTrue(readiness.readyForReplay());
    assertTrue(codes(readiness).contains(AlgoTopReadinessService.EXPOSURE_INERT));

    signal.setActivatable(false);
    leaf.setLowerPercentage(20.0);
    leaf.setUpperPercentage(80.0);
    assertBlocked(check(bucket), AlgoTopReadinessService.RANGE_ORDER, 3);
  }

  private static void assertBlocked(AlgoTopReadiness readiness, String code, int idNode) {
    assertFalse(readiness.readyForReplay());
    assertFalse(readiness.readyForRebalancing());
    assertTrue(readiness.issues().getFirst().blocking());
    assertTrue(
        readiness.issues().stream()
            .anyMatch(issue -> issue.blocking() && code.equals(issue.code()) && issue.idNode() == idNode),
        () -> code + " on " + idNode + " not in " + codes(readiness));
  }

  private static List<String> codes(AlgoTopReadiness readiness) {
    return readiness.issues().stream().map(Issue::code).toList();
  }

  private static AlgoAssetclass bucket(int id, float percentage, AlgoSecurity... members) {
    AlgoAssetclass bucket = new AlgoAssetclass();
    bucket.setIdAlgoAssetclassSecurity(id);
    bucket.setName("Bucket " + id);
    bucket.setPercentage(percentage);
    bucket.setAlgoSecurityList(List.of(members));
    return bucket;
  }

  private static AlgoSecurity member(int id, float percentage, int idSecurity) {
    Security security = new Security();
    security.setIdSecuritycurrency(idSecurity);
    security.setName("Security " + idSecurity);
    security.setLeverageFactor(1);
    Assetclass instrument = new Assetclass();
    instrument.setSpecialInvestmentInstrument(SpecialInvestmentInstruments.DIRECT_INVESTMENT);
    security.setAssetClass(instrument);
    AlgoSecurity member = new AlgoSecurity();
    member.setIdAlgoAssetclassSecurity(id);
    member.setSecurity(security);
    member.setPercentage(percentage);
    return member;
  }

  private static AlgoStrategy strategy(int idNode, AlgoStrategyImplementationType type, String config) {
    AlgoStrategy strategy = new AlgoStrategy();
    strategy.setIdAlgoAssetclassSecurity(idNode);
    strategy.setAlgoStrategyImplementations(type);
    strategy.setStrategyConfig(config);
    return strategy;
  }
}
