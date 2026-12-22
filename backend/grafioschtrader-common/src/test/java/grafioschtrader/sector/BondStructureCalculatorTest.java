package grafioschtrader.sector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.reportviews.securityaccount.BondStructureDto;
import grafioschtrader.reportviews.securityaccount.BondStructureDto.BondStructureRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.AssetclassTotalDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.ClosingRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.CompanyRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.ConcentrationDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.IssueDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.SourceDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.UnreviewedIssuersDto;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.BondIssuerType;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.MarketClass;
import grafioschtrader.types.ReportRowType;

/**
 * Verifies bond issuer type and market class grouping, closing rows, coverage figures and reconciliation against the
 * look-through class totals.
 */
class BondStructureCalculatorTest {
  private static final double EPS = 1e-9;

  @Test
  @DisplayName("Groups fixed-income issuers by issuer type and market class, routes equities to NON_BOND and reconciles")
  void groupsIssuersAndReconciles() {
    // Fund 1 (value 600, leverage 1.0): 200 US Treasury (SOVEREIGN, DEVELOPED), 150 Brazil Gov (SOVEREIGN, EMERGING),
    // 100 EIB Agency (GOVERNMENT_RELATED, no country -> marketClass null), 80 Corporate Tech (CORPORATE, DEVELOPED),
    // 20 Equity listing inside bond class (NON_BOND), 50 FUND_REMAINDER.
    // Fund 2 (value 400, leverage 1.5 -> exposure 600, leverage residual -200): 300 US Treasury (SOVEREIGN, DEVELOPED),
    // 180 EM Corp (CORPORATE, EMERGING), 120 Unclassified issuer (UNKNOWN, DEVELOPED).
    // Total FIXED_INCOME = 600 + 400 = 1000. Also an EQUITIES class of 500 that must stay outside the Bonds tab.
    SourceDto f1SovUs = source(1, "Bond Fund 1", 600, 1.0, 600, 200.0 / 600.0, 200);
    SourceDto f1SovBr = source(1, "Bond Fund 1", 600, 1.0, 600, 150.0 / 600.0, 150);
    SourceDto f1Agency = source(1, "Bond Fund 1", 600, 1.0, 600, 100.0 / 600.0, 100);
    SourceDto f1CorpUs = source(1, "Bond Fund 1", 600, 1.0, 600, 80.0 / 600.0, 80);
    SourceDto f1Eq = source(1, "Bond Fund 1", 600, 1.0, 600, 20.0 / 600.0, 20);
    SourceDto f1Rem = source(1, "Bond Fund 1", 600, 1.0, 600, 50.0 / 600.0, 50);

    SourceDto f2SovUs = source(2, "Leveraged Bond Fund 2", 400, 1.5, 600, 300.0 / 600.0, 300);
    SourceDto f2CorpBr = source(2, "Leveraged Bond Fund 2", 400, 1.5, 600, 180.0 / 600.0, 180);
    SourceDto f2UnkCh = source(2, "Leveraged Bond Fund 2", 400, 1.5, 600, 120.0 / 600.0, 120);
    SourceDto f2Lev = source(2, "Leveraged Bond Fund 2", 400, 1.5, 600, null, -200);

    // CompanyRow combining a corporate bond and an equity listing in the same company key, verifying per-issue sources.
    IssueDto corpUsIssue = bondIssue(10, "US Corp", EconomicSector.TECHNOLOGY, "US", 80, List.of(f1CorpUs));
    IssueDto equityInBondClass = equityIssue(11, "US Corp Share", EconomicSector.TECHNOLOGY, "US", 20, List.of(f1Eq));

    List<CompanyRowDto> companies = List.of(
        companyRow(AssetclassType.EQUITIES, "EQUITIES/E:99", 500,
            List.of(equityIssue(99, "Equity Share", EconomicSector.TECHNOLOGY, "US", 500,
                List.of(source(9, "Equity", 500, 1.0, 500, null, 500))))),
        companyRow(AssetclassType.FIXED_INCOME, "FIXED_INCOME/B:1", 500,
            List.of(bondIssue(1, "US Treasury", EconomicSector.SOVEREIGN, "US", 500, 500.0, 0.0, 0.0,
                List.of(f1SovUs, f2SovUs)))),
        companyRow(AssetclassType.FIXED_INCOME, "FIXED_INCOME/B:2", 150,
            List.of(
                bondIssue(2, "Brazil Gov", EconomicSector.SOVEREIGN, "BR", 150, 100.0, 50.0, 0.0, List.of(f1SovBr)))),
        companyRow(AssetclassType.FIXED_INCOME, "FIXED_INCOME/B:3", 100,
            List.of(
                bondIssue(3, "EIB", EconomicSector.GOVERNMENT_RELATED, null, 100, 0.0, 0.0, 100.0, List.of(f1Agency)))),
        companyRow(AssetclassType.FIXED_INCOME, "FIXED_INCOME/K:USCORP", 100, List.of(corpUsIssue, equityInBondClass)),
        companyRow(AssetclassType.FIXED_INCOME, "FIXED_INCOME/B:4", 180,
            List.of(bondIssue(4, "Petrobras", EconomicSector.CORPORATE_UNSPECIFIED, "BR", 180, List.of(f2CorpBr)))),
        companyRow(AssetclassType.FIXED_INCOME, "FIXED_INCOME/B:5", 120,
            List.of(bondIssue(5, "Mystery Bond", null, "CH", 120, List.of(f2UnkCh)))));

    List<ClosingRowDto> closings = List.of(
        new ClosingRowDto("FIXED_INCOME/FUND_REMAINDER", AssetclassType.FIXED_INCOME, ReportRowType.FUND_REMAINDER,
            null, null, 50, 50.0 / 15.0, 5.0, List.of(f1Rem)),
        new ClosingRowDto("FIXED_INCOME/LEVERAGE_RESIDUAL", AssetclassType.FIXED_INCOME,
            ReportRowType.LEVERAGE_RESIDUAL, null, null, -200, -200.0 / 15.0, -20.0, List.of(f2Lev)));

    ConcentrationDto emptyConc = new ConcentrationDto(0, 0, null, null, null, 0, null, null, null);
    LookThroughDto lookThrough = new LookThroughDto("CHF", 1500, 1700, 0, 1700, 0, -200, false, companies,
        List.of(new AssetclassTotalDto(AssetclassType.EQUITIES, 500, 500.0 / 15.0, 500, 0, 0, emptyConc),
            new AssetclassTotalDto(AssetclassType.FIXED_INCOME, 1000, 1000.0 / 15.0, 1200, 0, -200, emptyConc)),
        List.of(), List.of(), closings, List.of(), emptyConc, new UnreviewedIssuersDto(0, 0), false, null);

    Map<String, MarketClass> markets = Map.of("US", MarketClass.DEVELOPED, "CH", MarketClass.DEVELOPED, "BR",
        MarketClass.EMERGING);
    BondStructureDto result = BondStructureCalculator.calculate(lookThrough, markets);

    assertEquals("CHF", result.currency());
    assertEquals(1000.0, result.denominator(), EPS);
    assertEquals(1200.0, result.positiveTotal(), EPS);
    assertEquals(0.0, result.negativeTotal(), EPS);
    assertEquals(-200.0, result.leverageResidual(), EPS);
    assertEquals(1, result.assetclassTotals().size());
    assertEquals(AssetclassType.FIXED_INCOME, result.assetclassTotals().getFirst().assetclassType());
    assertEquals(1000.0, result.assetclassTotals().getFirst().amount(), EPS);
    assertEquals(1000.0, BondStructureCalculator.summedClassRows(result, AssetclassType.FIXED_INCOME), EPS);

    // Ordering: SOVEREIGN (DEVELOPED, EMERGING), GOVERNMENT_RELATED (null), CORPORATE (DEVELOPED, EMERGING),
    // UNKNOWN (DEVELOPED), then NON_BOND, FUND_REMAINDER, LEVERAGE_RESIDUAL.
    assertEquals(9, result.rows().size());
    assertGroup(result.rows().get(0), BondIssuerType.SOVEREIGN, MarketClass.DEVELOPED, 500.0, 2);
    assertEquals(500.0, result.rows().get(0).localCurrencyAmount(), EPS);
    assertEquals(0.0, result.rows().get(0).hardCurrencyAmount(), EPS);
    assertEquals(0.0, result.rows().get(0).unknownCurrencyAmount(), EPS);
    assertGroup(result.rows().get(1), BondIssuerType.SOVEREIGN, MarketClass.EMERGING, 150.0, 1);
    assertEquals(100.0, result.rows().get(1).localCurrencyAmount(), EPS);
    assertEquals(50.0, result.rows().get(1).hardCurrencyAmount(), EPS);
    assertEquals(0.0, result.rows().get(1).unknownCurrencyAmount(), EPS);
    assertGroup(result.rows().get(2), BondIssuerType.GOVERNMENT_RELATED, null, 100.0, 1);
    assertEquals(0.0, result.rows().get(2).localCurrencyAmount(), EPS);
    assertEquals(0.0, result.rows().get(2).hardCurrencyAmount(), EPS);
    assertEquals(100.0, result.rows().get(2).unknownCurrencyAmount(), EPS);
    assertGroup(result.rows().get(3), BondIssuerType.CORPORATE, MarketClass.DEVELOPED, 80.0, 1);
    assertGroup(result.rows().get(4), BondIssuerType.CORPORATE, MarketClass.EMERGING, 180.0, 1);
    assertGroup(result.rows().get(5), BondIssuerType.UNKNOWN, MarketClass.DEVELOPED, 120.0, 1);
    assertClosing(result.rows().get(6), ReportRowType.NON_BOND, 20.0, 1);
    assertClosing(result.rows().get(7), ReportRowType.FUND_REMAINDER, 50.0, 1);
    assertClosing(result.rows().get(8), ReportRowType.LEVERAGE_RESIDUAL, -200.0, 1);

    // Sources of SOVEREIGN/DEVELOPED are sorted by descending |amount|: Fund 2 (300) before Fund 1 (200).
    assertEquals(List.of(2, 1), result.rows().get(0).sources().stream().map(SourceDto::idSecuritycurrency).toList());

    // Coverage over BOND_GROUP rows only: bondGroupGross = 500 + 150 + 100 + 80 + 180 + 120 = 1130.
    // Known issuerType = 1130 - 120 = 1010 -> 1010 / 1130 * 100.
    // Known marketClass = 1130 - 100 = 1030 -> 1030 / 1130 * 100.
    assertEquals(1010.0 * 100.0 / 1130.0, result.issuerTypeCoverage(), EPS);
    assertEquals(1030.0 * 100.0 / 1130.0, result.marketClassCoverage(), EPS);
  }

  @Test
  @DisplayName("Returns empty structure and null coverages when no bond classes are held")
  void emptyWithoutBondClasses() {
    ConcentrationDto emptyConc = new ConcentrationDto(0, 0, null, null, null, 0, null, null, null);
    LookThroughDto lookThrough = new LookThroughDto("CHF", 500, 500, 0, 500, 0, 0, false, List.of(),
        List.of(new AssetclassTotalDto(AssetclassType.EQUITIES, 500, 100.0, 500, 0, 0, emptyConc)), List.of(),
        List.of(), List.of(), List.of(), emptyConc, new UnreviewedIssuersDto(0, 0), false, null);

    BondStructureDto result = BondStructureCalculator.calculate(lookThrough, Map.of());
    assertEquals(List.of(), result.rows());
    assertEquals(List.of(), result.assetclassTotals());
    assertEquals(0.0, result.denominator(), EPS);
    assertNull(result.issuerTypeCoverage());
    assertNull(result.marketClassCoverage());
  }

  private static void assertGroup(BondStructureRowDto row, BondIssuerType issuerType, MarketClass marketClass,
      double amount, int sourceCount) {
    assertEquals(ReportRowType.BOND_GROUP, row.rowType());
    assertEquals(issuerType, row.issuerType());
    assertEquals(marketClass, row.marketClass());
    assertEquals(amount, row.amount(), EPS);
    assertEquals(sourceCount, row.sources().size());
  }

  private static void assertClosing(BondStructureRowDto row, ReportRowType rowType, double amount, int sourceCount) {
    assertEquals(rowType, row.rowType());
    assertNull(row.issuerType());
    assertNull(row.marketClass());
    assertNull(row.localCurrencyAmount());
    assertNull(row.hardCurrencyAmount());
    assertNull(row.unknownCurrencyAmount());
    assertEquals(amount, row.amount(), EPS);
    assertEquals(sourceCount, row.sources().size());
  }

  private static SourceDto source(int id, String name, double value, double leverage, double exposure, Double weight,
      double amount) {
    return new SourceDto(id, name, value, leverage, exposure, weight, amount);
  }

  private static IssueDto bondIssue(int id, String name, EconomicSector sector, String country, double amount,
      List<SourceDto> sources) {
    return bondIssue(id, name, sector, country, amount, 0.0, 0.0, amount, sources);
  }

  private static IssueDto bondIssue(int id, String name, EconomicSector sector, String country, double amount,
      double local, double hard, double unknown, List<SourceDto> sources) {
    return new IssueDto("B:" + id, ReportRowType.BOND_ISSUER, null, id, null, name, sector, country, null, 0, amount,
        amount, local, hard, unknown, sources);
  }

  private static IssueDto equityIssue(int id, String name, EconomicSector sector, String country, double amount,
      List<SourceDto> sources) {
    return new IssueDto("E:" + id, ReportRowType.LISTING, id, null, null, name, sector, country, null, 0, amount,
        amount, null, null, null, sources);
  }

  private static CompanyRowDto companyRow(AssetclassType cls, String rowId, double amount, List<IssueDto> issues) {
    return new CompanyRowDto(rowId, cls, ReportRowType.BOND_ISSUER, 1, amount < 0, null, null, null, null, "Row", null,
        false, null, null, null, 0, amount, amount, null, null, List.of(), issues, List.of());
  }
}
