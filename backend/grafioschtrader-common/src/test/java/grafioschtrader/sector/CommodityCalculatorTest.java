package grafioschtrader.sector;

import static grafioschtrader.types.CommodityGroup.AGRICULTURE;
import static grafioschtrader.types.CommodityGroup.ENERGY;
import static grafioschtrader.types.CommodityGroup.INDUSTRIAL_METALS;
import static grafioschtrader.types.CommodityGroup.NON_COMMODITY;
import static grafioschtrader.types.CommodityGroup.PRECIOUS_METALS;
import static grafioschtrader.types.CommodityGroup.UNCLASSIFIED;
import static grafioschtrader.types.CommodityType.BRENT_CRUDE;
import static grafioschtrader.types.CommodityType.COPPER;
import static grafioschtrader.types.CommodityType.CORN;
import static grafioschtrader.types.CommodityType.GOLD;
import static grafioschtrader.types.CommodityType.NATURAL_GAS;
import static grafioschtrader.types.CommodityType.OTHER;
import static grafioschtrader.types.CommodityType.SILVER;
import static grafioschtrader.types.CommodityType.WTI_CRUDE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.connector.sector.CommodityContent;
import grafioschtrader.connector.sector.CommodityPayloadKind;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.RawCommodityPosition;
import grafioschtrader.connector.sector.RawCommodityWeight;
import grafioschtrader.dto.sector.SectorPanelRequest.CommodityWeightEntry;
import grafioschtrader.sector.SectorCalculation.CommodityKey;
import grafioschtrader.sector.SectorCalculation.CommodityWeight;
import grafioschtrader.sector.SectorCalculation.Distribution;
import grafioschtrader.sector.SectorCalculation.Weight;
import grafioschtrader.sector.SectorCalculation.WeightKey;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorQuality;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;

class CommodityCalculatorTest {

  private static final LocalDate AS_OF = LocalDate.of(2026, 3, 20);

  private static final CommodityMappings SAMPLE_MAPPINGS = new CommodityMappings(
      Map.of("energy", ENERGY, "precious metals", PRECIOUS_METALS, "industrial metals", INDUSTRIAL_METALS,
          "agriculture", AGRICULTURE, "unclassified", UNCLASSIFIED, "commodities, energy", ENERGY),
      Map.of("gold", GOLD, "silver", SILVER, "brent crude", BRENT_CRUDE, "wti crude oil", WTI_CRUDE, "natural gas",
          NATURAL_GAS, "copper", COPPER, "corn", CORN, "ice brent crude oil future", BRENT_CRUDE,
          "comex gold 100 troy ounces future", GOLD, "nymex light sweet crude oil future", WTI_CRUDE));

  private static CompositionAnswer answer(CommodityContent content, WeightUnit unit, LocalDate asOf) {
    return new CompositionAnswer(SectorOutcome.VALID, content, unit, WeightBasis.WHOLE_FUND, true, asOf, null,
        Replication.UNKNOWN, null, null, null, 200);
  }

  @Test
  @DisplayName("FUTURES_POSITIONS keeps unstretched future weights and books 1 - S_fut as NON_COMMODITY")
  void futuresPositionsCollateralAndUnstretched() {
    var content = new CommodityContent(CommodityPayloadKind.FUTURES_POSITIONS, List.of(), List.of(),
        List.of(new RawCommodityPosition("ICE Brent Crude Oil Future", 25.0),
            new RawCommodityPosition("ICE Brent Crude Oil Future", 15.0),
            new RawCommodityPosition("COMEX Gold 100 Troy Ounces Future", 50.0)));
    SectorCalculation result = CommodityCalculator.calculate(answer(content, WeightUnit.PERCENT, AS_OF),
        SAMPLE_MAPPINGS, AS_OF.minusDays(10));

    assertThat(result.outcome()).isEqualTo(SectorOutcome.VALID);
    assertThat(result.unmapped()).isEmpty();
    Distribution d = result.distribution();
    assertThat(d.compositionKind()).isEqualTo(CompositionKind.AGGREGATED);
    assertThat(d.sectorAssignment()).isEqualTo(SectorAssignment.PROVIDER);
    assertThat(d.quality()).isEqualTo(SectorQuality.VALID);
    assertThat(d.weights()).containsOnlyKeys(new WeightKey(SectorSleeve.HELD, EconomicSector.NON_EQUITY));
    assertThat(d.commodityWeights().get(new CommodityKey(ENERGY, BRENT_CRUDE)).weight()).isCloseTo(0.40, within(1e-12));
    assertThat(d.commodityWeights().get(new CommodityKey(PRECIOUS_METALS, GOLD)).weight()).isCloseTo(0.50,
        within(1e-12));
    assertThat(d.commodityWeights().get(new CommodityKey(NON_COMMODITY, OTHER)).weight()).isCloseTo(0.10,
        within(1e-12));
    assertThat(d.commodityWeights().values().stream().mapToDouble(CommodityWeight::weight).sum()).isCloseTo(1.0,
        within(1e-12));
  }

  @Test
  @DisplayName("FUTURES_POSITIONS with empty list (e.g. PDBC) returns INSUFFICIENT, not INVALID")
  void futuresPositionsEmptyIsInsufficient() {
    var content = new CommodityContent(CommodityPayloadKind.FUTURES_POSITIONS, List.of(), List.of(), List.of());
    SectorCalculation result = CommodityCalculator.calculate(answer(content, WeightUnit.PERCENT, AS_OF),
        SAMPLE_MAPPINGS, null);

    assertThat(result.outcome()).isEqualTo(SectorOutcome.INSUFFICIENT);
    assertThat(result.distribution()).isNull();
  }

  @Test
  @DisplayName("FUTURES_POSITIONS accepts negative short contracts and rejects gross outside [0.50, 1.50]")
  void futuresPositionsNegativeAndBounds() {
    var shortContent = new CommodityContent(CommodityPayloadKind.FUTURES_POSITIONS, List.of(), List.of(),
        List.of(new RawCommodityPosition("COMEX Gold 100 Troy Ounces Future", 80.0),
            new RawCommodityPosition("ICE Brent Crude Oil Future", -20.0)));
    SectorCalculation shortResult = CommodityCalculator.calculate(answer(shortContent, WeightUnit.PERCENT, AS_OF),
        SAMPLE_MAPPINGS, null);

    assertThat(shortResult.outcome()).isEqualTo(SectorOutcome.VALID);
    Distribution d = shortResult.distribution();
    assertThat(d.commodityWeights().get(new CommodityKey(ENERGY, BRENT_CRUDE)).weight()).isCloseTo(-0.20,
        within(1e-12));
    assertThat(d.commodityWeights().get(new CommodityKey(ENERGY, BRENT_CRUDE)).grossWeight()).isCloseTo(0.20,
        within(1e-12));
    assertThat(d.commodityWeights().get(new CommodityKey(NON_COMMODITY, OTHER)).weight()).isCloseTo(0.40,
        within(1e-12));

    var tooLow = new CommodityContent(CommodityPayloadKind.FUTURES_POSITIONS, List.of(), List.of(),
        List.of(new RawCommodityPosition("COMEX Gold 100 Troy Ounces Future", 49.0)));
    assertThat(
        CommodityCalculator.calculate(answer(tooLow, WeightUnit.PERCENT, AS_OF), SAMPLE_MAPPINGS, null).outcome())
            .isEqualTo(SectorOutcome.INVALID);

    var tooHigh = new CommodityContent(CommodityPayloadKind.FUTURES_POSITIONS, List.of(), List.of(),
        List.of(new RawCommodityPosition("COMEX Gold 100 Troy Ounces Future", 151.0)));
    assertThat(
        CommodityCalculator.calculate(answer(tooHigh, WeightUnit.PERCENT, AS_OF), SAMPLE_MAPPINGS, null).outcome())
            .isEqualTo(SectorOutcome.INVALID);
  }

  @Test
  @DisplayName("FUTURES_POSITIONS marks >15% unmapped as PARTIAL and 100% unmapped as INSUFFICIENT")
  void futuresPositionsUnmappedThresholds() {
    var partial = new CommodityContent(CommodityPayloadKind.FUTURES_POSITIONS, List.of(), List.of(),
        List.of(new RawCommodityPosition("COMEX Gold 100 Troy Ounces Future", 80.0),
            new RawCommodityPosition("  Unknown  Future ", 20.0)));
    SectorCalculation partialResult = CommodityCalculator.calculate(answer(partial, WeightUnit.PERCENT, AS_OF),
        SAMPLE_MAPPINGS, null);

    assertThat(partialResult.outcome()).isEqualTo(SectorOutcome.PARTIAL);
    assertThat(partialResult.distribution().quality()).isEqualTo(SectorQuality.PARTIAL);
    assertThat(partialResult.unmapped()).singleElement().satisfies(u -> {
      assertThat(u.dataset()).isEqualTo(CommodityMappings.TYPE_DATASET);
      assertThat(u.key()).isEqualTo("unknown future");
      assertThat(u.weight()).isCloseTo(0.20, within(1e-12));
    });

    var onlyUnmapped = new CommodityContent(CommodityPayloadKind.FUTURES_POSITIONS, List.of(), List.of(),
        List.of(new RawCommodityPosition("Unknown Future", 100.0)));
    SectorCalculation noneResult = CommodityCalculator.calculate(answer(onlyUnmapped, WeightUnit.PERCENT, AS_OF),
        SAMPLE_MAPPINGS, null);
    assertThat(noneResult.outcome()).isEqualTo(SectorOutcome.INSUFFICIENT);
    assertThat(noneResult.distribution()).isNull();
    assertThat(noneResult.unmapped()).hasSize(1);
  }

  @Test
  @DisplayName("GROUP_AND_TOP_TYPES reconciles remainders, small rounding excess (22.4 vs 22.3) and missing groups")
  void groupAndTopTypesReconciliation() {
    var content = new CommodityContent(CommodityPayloadKind.GROUP_AND_TOP_TYPES,
        List.of(new RawCommodityWeight("Precious Metals", 22.3), new RawCommodityWeight("Energy", 47.7),
            new RawCommodityWeight("Industrial Metals", 25.0), new RawCommodityWeight("Unclassified", 5.0)),
        List.of(new RawCommodityWeight("Gold", 15.4), new RawCommodityWeight("Silver", 7.0),
            new RawCommodityWeight("Brent Crude", 20.0), new RawCommodityWeight("Natural Gas", 10.0),
            new RawCommodityWeight("Corn", 8.0), new RawCommodityWeight("Mystery Metal", 3.0)),
        List.of());
    SectorCalculation result = CommodityCalculator.calculate(answer(content, WeightUnit.PERCENT, AS_OF),
        SAMPLE_MAPPINGS, null);

    assertThat(result.outcome()).isEqualTo(SectorOutcome.VALID);
    Distribution d = result.distribution();
    // Precious metals: 15.4 + 7.0 = 22.4 > 22.3 by 0.001 <= 0.01 -> scaled proportionally, no OTHER
    assertThat(d.commodityWeights()).doesNotContainKey(new CommodityKey(PRECIOUS_METALS, OTHER));
    assertThat(d.commodityWeights().get(new CommodityKey(PRECIOUS_METALS, GOLD)).weight()
        + d.commodityWeights().get(new CommodityKey(PRECIOUS_METALS, SILVER)).weight()).isCloseTo(0.223, within(1e-12));
    // Energy: 20 + 10 = 30 <= 47.7 -> remainder 17.7 in (ENERGY, OTHER)
    assertThat(d.commodityWeights().get(new CommodityKey(ENERGY, OTHER)).weight()).isCloseTo(0.177, within(1e-12));
    // Industrial metals: no mapped concrete type -> 25.0 in (INDUSTRIAL_METALS, OTHER)
    assertThat(d.commodityWeights().get(new CommodityKey(INDUSTRIAL_METALS, OTHER)).weight()).isCloseTo(0.25,
        within(1e-12));
    // Unclassified mapped explicitly -> no UnmappedKey; Corn belongs to absent Agriculture group -> silently skipped
    assertThat(d.commodityWeights()).doesNotContainKey(new CommodityKey(AGRICULTURE, CORN));
    assertThat(result.unmapped()).singleElement().satisfies(u -> {
      assertThat(u.dataset()).isEqualTo(CommodityMappings.TYPE_DATASET);
      assertThat(u.key()).isEqualTo("mystery metal");
    });
  }

  @Test
  @DisplayName("GROUP_AND_TOP_TYPES falls back to group OTHER on excess > 0.01 and rejects negative weights")
  void groupAndTopTypesInconsistencyAndNegative() {
    var inconsistent = new CommodityContent(CommodityPayloadKind.GROUP_AND_TOP_TYPES,
        List.of(new RawCommodityWeight("Precious Metals", 20.0), new RawCommodityWeight("Energy", 80.0)),
        List.of(new RawCommodityWeight("Gold", 15.0), new RawCommodityWeight("Silver", 7.0)), List.of());
    SectorCalculation result = CommodityCalculator.calculate(answer(inconsistent, WeightUnit.PERCENT, AS_OF),
        SAMPLE_MAPPINGS, null);

    assertThat(result.outcome()).isEqualTo(SectorOutcome.VALID);
    assertThat(result.distribution().commodityWeights()).doesNotContainKey(new CommodityKey(PRECIOUS_METALS, GOLD));
    assertThat(result.distribution().commodityWeights().get(new CommodityKey(PRECIOUS_METALS, OTHER)).weight())
        .isCloseTo(0.20, within(1e-12));

    var negative = new CommodityContent(CommodityPayloadKind.GROUP_AND_TOP_TYPES,
        List.of(new RawCommodityWeight("Precious Metals", 105.0), new RawCommodityWeight("Energy", -5.0)), List.of(),
        List.of());
    assertThat(
        CommodityCalculator.calculate(answer(negative, WeightUnit.PERCENT, AS_OF), SAMPLE_MAPPINGS, null).outcome())
            .isEqualTo(SectorOutcome.INVALID);
  }

  @Test
  @DisplayName("SINGLE_CLASSIFICATION resolves type, group, broad baskets without unmapped, and admin overrides")
  void singleClassificationAndBroadBaskets() {
    SectorCalculation typeMatch = CommodityCalculator
        .calculate(answer(CommodityContent.single("  GOLD  "), WeightUnit.FRACTION, null), SAMPLE_MAPPINGS, null);
    assertThat(typeMatch.outcome()).isEqualTo(SectorOutcome.VALID);
    assertThat(typeMatch.distribution().commodityWeights())
        .containsOnly(Map.entry(new CommodityKey(PRECIOUS_METALS, GOLD), CommodityWeight.of(1.0)));

    SectorCalculation groupMatch = CommodityCalculator.calculate(
        answer(CommodityContent.single("Commodities, Energy"), WeightUnit.FRACTION, null), SAMPLE_MAPPINGS, null);
    assertThat(groupMatch.outcome()).isEqualTo(SectorOutcome.VALID);
    assertThat(groupMatch.distribution().commodityWeights())
        .containsOnly(Map.entry(new CommodityKey(ENERGY, OTHER), CommodityWeight.of(1.0)));

    for (String basket : List.of("Commodities, Broad Market", "Diversifiziert", "Bloomberg Commodity Index TR",
        "RICI Enhanced Agriculture")) {
      SectorCalculation basketResult = CommodityCalculator
          .calculate(answer(CommodityContent.single(basket), WeightUnit.FRACTION, null), SAMPLE_MAPPINGS, null);
      assertThat(basketResult.outcome()).as(basket).isEqualTo(SectorOutcome.INSUFFICIENT);
      assertThat(basketResult.unmapped()).as(basket).isEmpty();
    }

    // Admin override takes precedence over broad-basket suppression.
    var overrideMappings = new CommodityMappings(Map.of("rici enhanced agriculture", AGRICULTURE), Map.of());
    SectorCalculation overridden = CommodityCalculator.calculate(
        answer(CommodityContent.single("RICI Enhanced Agriculture"), WeightUnit.FRACTION, null), overrideMappings,
        null);
    assertThat(overridden.outcome()).isEqualTo(SectorOutcome.VALID);
    assertThat(overridden.distribution().commodityWeights())
        .containsOnly(Map.entry(new CommodityKey(AGRICULTURE, OTHER), CommodityWeight.of(1.0)));

    // Unknown non-basket key (including "Electricity" containing "rici" substring) records UnmappedKey.
    SectorCalculation unknown = CommodityCalculator.calculate(
        answer(CommodityContent.single("Electricity Futures"), WeightUnit.FRACTION, null), SAMPLE_MAPPINGS, null);
    assertThat(unknown.outcome()).isEqualTo(SectorOutcome.INSUFFICIENT);
    assertThat(unknown.unmapped()).singleElement().satisfies(u -> assertThat(u.key()).isEqualTo("electricity futures"));
  }

  @Test
  @DisplayName("manual normalises within 1e-8, rejects larger deviations, invalid pairs and non-economic inputs")
  void manualValidationAndNormalisation() {
    Distribution accepted = CommodityCalculator
        .manual(List.of(new CommodityWeightEntry(PRECIOUS_METALS, GOLD, 0.700000004),
            new CommodityWeightEntry(PRECIOUS_METALS, SILVER, 0.3)));
    assertThat(accepted).isNotNull();
    assertThat(accepted.compositionKind()).isEqualTo(CompositionKind.MANUAL);
    assertThat(accepted.sectorAssignment()).isEqualTo(SectorAssignment.MANUAL);
    assertThat(accepted.quality()).isEqualTo(SectorQuality.VALID);
    assertThat(accepted.commodityWeights().values().stream().mapToDouble(CommodityWeight::weight).sum()).isCloseTo(1.0,
        within(1e-12));
    assertThat(accepted.weights()).containsOnlyKeys(new WeightKey(SectorSleeve.HELD, EconomicSector.NON_EQUITY));

    assertThat(CommodityCalculator.manual(List.of(new CommodityWeightEntry(PRECIOUS_METALS, GOLD, 1.0000001))))
        .isNull();
    assertThat(CommodityCalculator.manual(List.of(new CommodityWeightEntry(UNCLASSIFIED, OTHER, 1.0)))).isNull();
    assertThat(CommodityCalculator.manual(List.of(new CommodityWeightEntry(NON_COMMODITY, OTHER, 1.0)))).isNull();
    assertThat(CommodityCalculator.manual(List.of(new CommodityWeightEntry(ENERGY, GOLD, 1.0)))).isNull();
    assertThat(CommodityCalculator.manual(List.of(new CommodityWeightEntry(PRECIOUS_METALS, GOLD, 0.5),
        new CommodityWeightEntry(PRECIOUS_METALS, GOLD, 0.5)))).isNull();
  }

  @Test
  @DisplayName("derived, proxyFallback and SectorContentHash keep non-commodity hashes bit-identical")
  void derivedProxyFallbackAndContentHash() {
    Distribution derived = CommodityCalculator.derived();
    assertThat(derived.compositionKind()).isEqualTo(CompositionKind.CATEGORY);
    assertThat(derived.quality()).isEqualTo(SectorQuality.PARTIAL);
    assertThat(derived.weights()).containsOnlyKeys(new WeightKey(SectorSleeve.HELD, EconomicSector.NON_EQUITY));
    assertThat(derived.commodityWeights())
        .containsOnly(Map.entry(new CommodityKey(UNCLASSIFIED, OTHER), CommodityWeight.of(1.0)));

    Distribution fallback = CommodityCalculator.proxyFallback();
    assertThat(fallback.weights()).containsOnlyKeys(new WeightKey(SectorSleeve.HELD, EconomicSector.UNCLASSIFIED));
    assertThat(fallback.commodityWeights())
        .containsOnly(Map.entry(new CommodityKey(UNCLASSIFIED, OTHER), CommodityWeight.of(1.0)));

    Map<WeightKey, Weight> sectorWeights = Map.of(new WeightKey(SectorSleeve.HELD, EconomicSector.NON_EQUITY),
        Weight.of(1.0, SectorAssignment.MANUAL));
    assertThat(SectorContentHash.calculate(List.of(), List.of(), sectorWeights, Map.of()))
        .isEqualTo(SectorContentHash.calculate(List.of(), List.of(), sectorWeights));
    assertThat(SectorContentHash.calculate(List.of(), List.of(), sectorWeights,
        Map.of(new CommodityKey(PRECIOUS_METALS, GOLD), CommodityWeight.of(1.0))))
            .isNotEqualTo(SectorContentHash.calculate(List.of(), List.of(), sectorWeights));
  }
}
