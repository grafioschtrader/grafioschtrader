package grafioschtrader.sector;

import static grafioschtrader.types.CommodityGroup.AGRICULTURE;
import static grafioschtrader.types.CommodityGroup.ENERGY;
import static grafioschtrader.types.CommodityGroup.NON_COMMODITY;
import static grafioschtrader.types.CommodityGroup.PRECIOUS_METALS;
import static grafioschtrader.types.CommodityGroup.UNCLASSIFIED;
import static grafioschtrader.types.CommodityType.BRENT_CRUDE;
import static grafioschtrader.types.CommodityType.GOLD;
import static grafioschtrader.types.CommodityType.OTHER;
import static grafioschtrader.types.CommodityType.SILVER;
import static grafioschtrader.types.CommodityType.WHEAT;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.reportviews.securityaccount.CommodityStructureDto;
import grafioschtrader.reportviews.securityaccount.CommodityStructureDto.CommodityStructureRowDto;
import grafioschtrader.sector.CommodityStructureCalculator.CommodityPosition;
import grafioschtrader.sector.SectorCalculation.CommodityKey;
import grafioschtrader.sector.SectorCalculation.CommodityWeight;
import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;
import grafioschtrader.types.ReportRowType;

class CommodityStructureCalculatorTest {

  private static final double EPS = 1e-9;

  @Test
  @DisplayName("Detail and groupOnly modes reconcile with denominator, preserve sort order and populate groupTotals")
  void detailAndGroupOnlyReconcileAndSort() {
    var goldEtf = new CommodityPosition(10, "Gold ETF", 600.0, 1.0, 600.0, false,
        Map.of(new CommodityKey(PRECIOUS_METALS, GOLD), CommodityWeight.of(0.8),
            new CommodityKey(PRECIOUS_METALS, OTHER), CommodityWeight.of(0.2)));
    var leveragedEnergy = new CommodityPosition(20, "2x Brent ETC", 200.0, 2.0, 400.0, false,
        Map.of(new CommodityKey(ENERGY, BRENT_CRUDE), CommodityWeight.of(0.9), new CommodityKey(NON_COMMODITY, OTHER),
            CommodityWeight.of(0.1)));
    var unclassified = new CommodityPosition(30, "Unknown Basket", 100.0, 1.0, 100.0, false, Map.of());
    var outside = new CommodityPosition(40, "Commodity Index", 100.0, 1.0, 100.0, true, Map.of());

    List<CommodityPosition> positions = List.of(goldEtf, leveragedEnergy, unclassified, outside);

    CommodityStructureDto detail = CommodityStructureCalculator.calculate("CHF", positions, false, null);
    assertThat(detail.denominator()).isCloseTo(1000.0, within(EPS));
    assertThat(CommodityStructureCalculator.summedRows(detail)).isCloseTo(detail.denominator(), within(EPS));
    assertThat(detail.positiveTotal() + detail.negativeTotal() + detail.leverageResidual())
        .isCloseTo(detail.denominator(), within(EPS));
    assertThat(detail.leverageResidual()).isCloseTo(-200.0, within(EPS));

    assertThat(detail.rows()).extracting(CommodityStructureRowDto::rowId).containsExactly(
        "COMMODITIES/COMMODITY_TYPE/PRECIOUS_METALS/GOLD", "COMMODITIES/COMMODITY_TYPE/PRECIOUS_METALS/OTHER",
        "COMMODITIES/COMMODITY_TYPE/ENERGY/BRENT_CRUDE", "COMMODITIES/NON_COMMODITY", "COMMODITIES/UNCLASSIFIED",
        "COMMODITIES/LEVERAGE_RESIDUAL", "COMMODITIES/OUTSIDE_CLASSIFICATION");
    assertThat(detail.groupTotals()).extracting(t -> t.commodityGroup()).containsExactly(PRECIOUS_METALS, ENERGY);
    assertThat(detail.rows().get(0).percentageOfGroup()).isCloseTo(80.0, within(EPS));
    assertThat(detail.rows().get(1).percentageOfGroup()).isCloseTo(20.0, within(EPS));
    assertThat(detail.rows().get(3).percentageOfGroup()).isNull();

    // Gross classified exposure = 600 (goldEtf) + 400 (leveragedEnergy) + 100 (unclassified) = 1100 (excludes outside &
    // residual).
    // Economic gross = 600 + 360 = 960; concrete type gross = 480 + 360 = 840; non-commodity gross = 40.
    assertThat(detail.groupCoverage()).isCloseTo(960.0 * 100.0 / 1100.0, within(EPS));
    assertThat(detail.typeCoverage()).isCloseTo(840.0 * 100.0 / 1100.0, within(EPS));
    assertThat(detail.nonCommodityShare()).isCloseTo(40.0 * 100.0 / 1100.0, within(EPS));

    CommodityStructureDto grouped = CommodityStructureCalculator.calculate("CHF", positions, true, null);
    assertThat(grouped.groupOnly()).isTrue();
    assertThat(CommodityStructureCalculator.summedRows(grouped)).isCloseTo(grouped.denominator(), within(EPS));
    assertThat(grouped.rows()).extracting(CommodityStructureRowDto::rowId).containsExactly(
        "COMMODITIES/COMMODITY_GROUP/PRECIOUS_METALS", "COMMODITIES/COMMODITY_GROUP/ENERGY",
        "COMMODITIES/NON_COMMODITY", "COMMODITIES/UNCLASSIFIED", "COMMODITIES/LEVERAGE_RESIDUAL",
        "COMMODITIES/OUTSIDE_CLASSIFICATION");
    assertThat(grouped.groupTotals()).hasSize(2);
    assertThat(grouped.rows()).allSatisfy(r -> assertThat(r.percentageOfGroup()).isNull());
  }

  @Test
  @DisplayName("Gross coverage stays 100% when long and short positions net to zero, and non-positive totals yield null percentages")
  void grossCoverageWithShortsAndNonPositiveTotals() {
    var longGold = new CommodityPosition(1, "Long Gold", 500.0, 1.0, 500.0, false,
        Map.of(new CommodityKey(PRECIOUS_METALS, GOLD), CommodityWeight.of(1.0)));
    var shortGold = new CommodityPosition(2, "Short Gold", -500.0, 1.0, -500.0, false,
        Map.of(new CommodityKey(PRECIOUS_METALS, GOLD), CommodityWeight.of(1.0)));

    CommodityStructureDto netZero = CommodityStructureCalculator.calculate("USD", List.of(longGold, shortGold), false,
        null);
    assertThat(netZero.denominator()).isCloseTo(0.0, within(EPS));
    assertThat(netZero.groupCoverage()).isCloseTo(100.0, within(EPS));
    assertThat(netZero.typeCoverage()).isCloseTo(100.0, within(EPS));
    assertThat(netZero.nonCommodityShare()).isCloseTo(0.0, within(EPS));
    assertThat(netZero.rows()).singleElement().satisfies(r -> {
      assertThat(r.amount()).isCloseTo(0.0, within(EPS));
      assertThat(r.percentage()).isNull();
      assertThat(r.percentageOfGroup()).isNull();
    });

    // Net negative group total inside a positive portfolio yields null percentageOfGroup.
    var longWheat = new CommodityPosition(3, "Wheat", 1000.0, 1.0, 1000.0, false,
        Map.of(new CommodityKey(AGRICULTURE, WHEAT), CommodityWeight.of(1.0)));
    var shortSilver = new CommodityPosition(4, "Short Silver", -200.0, 1.0, -200.0, false,
        Map.of(new CommodityKey(PRECIOUS_METALS, SILVER), CommodityWeight.of(1.0)));
    CommodityStructureDto mixed = CommodityStructureCalculator.calculate("USD", List.of(longWheat, shortSilver), false,
        null);
    assertThat(mixed.denominator()).isCloseTo(800.0, within(EPS));
    CommodityStructureRowDto silverRow = mixed.rows().stream().filter(r -> r.commodityType() == CommodityType.SILVER)
        .findFirst().orElseThrow();
    assertThat(silverRow.percentage()).isCloseTo(-25.0, within(EPS));
    assertThat(silverRow.percentageOfGroup()).isNull();
    assertThat(mixed.groupTotals().stream().filter(t -> t.commodityGroup() == CommodityGroup.PRECIOUS_METALS)
        .findFirst().orElseThrow().negativeAmount()).isCloseTo(-200.0, within(EPS));
  }

  @Test
  @DisplayName("Multiple accounts holding the same security are combined and empty inputs yield null coverages")
  void combinesDuplicateSecurityAndHandlesEmptyInput() {
    var acc1 = new CommodityPosition(7, "Gold ETF", 300.0, 1.0, 300.0, false,
        Map.of(new CommodityKey(PRECIOUS_METALS, GOLD), CommodityWeight.of(1.0)));
    var acc2 = new CommodityPosition(7, "Gold ETF", 200.0, 1.0, 200.0, false,
        Map.of(new CommodityKey(PRECIOUS_METALS, GOLD), CommodityWeight.of(1.0)));
    var zero = new CommodityPosition(8, "Closed", 0.0, 1.0, 0.0, false,
        Map.of(new CommodityKey(UNCLASSIFIED, OTHER), CommodityWeight.of(1.0)));

    CommodityStructureDto dto = CommodityStructureCalculator.calculate("EUR", List.of(acc1, acc2, zero), false, null);
    assertThat(dto.denominator()).isCloseTo(500.0, within(EPS));
    assertThat(dto.rows()).singleElement().satisfies(r -> {
      assertThat(r.rowType()).isEqualTo(ReportRowType.COMMODITY_TYPE);
      assertThat(r.sources()).hasSize(1);
      assertThat(r.sources().getFirst().amount()).isCloseTo(500.0, within(EPS));
    });

    CommodityStructureDto empty = CommodityStructureCalculator.calculate("EUR", List.of(), false, null);
    assertThat(empty.rows()).isEmpty();
    assertThat(empty.groupCoverage()).isNull();
    assertThat(empty.typeCoverage()).isNull();
    assertThat(empty.nonCommodityShare()).isNull();
  }
}
