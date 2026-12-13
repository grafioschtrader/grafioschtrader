package grafioschtrader.sector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.reportviews.securityaccount.LookThroughDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.ClosingRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.CompanyRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughOverlapDto.OverlapCellDto;
import grafioschtrader.sector.FundOverlapCalculator.OverlapFund;
import grafioschtrader.sector.LookThroughCalculator.Composition;
import grafioschtrader.sector.LookThroughCalculator.Holding;
import grafioschtrader.sector.LookThroughCalculator.Issue;
import grafioschtrader.sector.LookThroughCalculator.Position;
import grafioschtrader.sector.LookThroughCalculator.PositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.OverlapStatus;
import grafioschtrader.types.ReportRowType;

/** Fixed positions whose company, remainder and overlap figures were calculated by hand. */
class LookThroughCalculatorTest {

  private static final double EPS = 1e-9;
  private static final Issue SHARE_A = issue(1, "CH0012005267", null);
  private static final Issue SHARE_B = issue(2, "CH0038863350", null);
  private static final Issue ALPHABET_A = issue(3, "US02079K3059", CompanyKeys.cusipIssuer("US02079K3059"));
  private static final Issue ALPHABET_C = issue(4, "US02079K1079", CompanyKeys.cusipIssuer("US02079K1079"));
  private static final Map<Integer, Issue> ISSUES = Map.of(1, SHARE_A, 2, SHARE_B, 3, ALPHABET_A, 4, ALPHABET_C);

  @Test
  @DisplayName("A mixed fund of 1 000 CHF closes on its value: 500 identified, 100 remainder, 400 non-equity")
  void mixedFund() {
    LookThroughDto result = calculate(List.of(mixedFund(1.0)), false);
    assertEquals(1000.0, result.denominator(), EPS);
    assertEquals(300.0, company(result, SHARE_A).amount(), EPS);
    assertEquals(200.0, company(result, SHARE_B).amount(), EPS);
    assertEquals(100.0, closing(result, ReportRowType.FUND_REMAINDER).amount(), EPS);
    assertEquals(400.0, closing(result, ReportRowType.NON_EQUITY).amount(), EPS);
    assertNull(closing(result, ReportRowType.LEVERAGE_RESIDUAL));
    assertEquals(1000.0, LookThroughCalculator.summedRows(result), EPS);
    var fund = result.funds().getFirst();
    assertEquals(500.0, fund.identified(), EPS);
    assertEquals(100.0, fund.remainder(), EPS);
    assertEquals(400.0, fund.nonEquity(), EPS);
  }

  @Test
  @DisplayName("With leverage -1 the contributions of -1 000 and a residual of +2 000 still give 1 000 CHF")
  void shortLeverage() {
    LookThroughDto result = calculate(List.of(mixedFund(-1.0)), false);
    assertEquals(-300.0, company(result, SHARE_A).amount(), EPS);
    assertEquals(-200.0, company(result, SHARE_B).amount(), EPS);
    assertEquals(-100.0, closing(result, ReportRowType.FUND_REMAINDER).amount(), EPS);
    assertEquals(-400.0, closing(result, ReportRowType.NON_EQUITY).amount(), EPS);
    assertEquals(2000.0, closing(result, ReportRowType.LEVERAGE_RESIDUAL).amount(), EPS);
    assertEquals(1000.0, LookThroughCalculator.summedRows(result), EPS);
    assertEquals(0, result.concentration().companyCount());
    assertEquals(List.of(true, true), result.companies().stream().map(CompanyRowDto::netShort).toList());
  }

  @Test
  @DisplayName("Share A held directly and through two ETFs totals 1 540 CHF in every import order")
  void acceptanceExample() {
    Position direct = new Position(10, "Share A", 1000.0, 1.0, PositionKind.DIRECT_EQUITY, SHARE_A.idEquityIssue(),
        null, Map.of(EconomicSector.HEALTH_CARE, 1.0), null, null);
    Position etf1 = fund(11, "ETF 1", 6000.0, 1.0, List.of(holding(SHARE_A, 0.05), holding(SHARE_B, 0.95)), 0.0);
    Position etf2 = fund(12, "ETF 2", 3000.0, 1.0, List.of(holding(SHARE_A, 0.08), holding(SHARE_B, 0.92)), 0.0);
    Position cash = new Position(-1, "CHF account", 1000.0, 1.0, PositionKind.CASH, null, null, Map.of(), null, null);

    LookThroughDto securities = calculate(List.of(direct, etf1, etf2, cash), false);
    CompanyRowDto rowA = company(securities, SHARE_A);
    assertEquals(1000.0, rowA.direct(), EPS);
    assertEquals(540.0, rowA.throughFunds(), EPS);
    assertEquals(1540.0, rowA.amount(), EPS);
    assertEquals(15.4, rowA.percentage(), EPS);
    assertEquals(List.of(1000.0, 300.0, 240.0), rowA.sources().stream().map(s -> s.amount()).toList());
    assertEquals(10000.0, LookThroughCalculator.summedRows(securities), EPS);

    LookThroughDto withCash = calculate(List.of(direct, etf1, etf2, cash), true);
    CompanyRowDto rowWithCash = company(withCash, SHARE_A);
    assertEquals(14.0, rowWithCash.percentage(), EPS);
    assertEquals(rowA.sources(), rowWithCash.sources());
    assertEquals(11000.0, LookThroughCalculator.summedRows(withCash), EPS);

    Position etf1Reordered = fund(11, "ETF 1", 6000.0, 1.0, List.of(holding(SHARE_B, 0.95), holding(SHARE_A, 0.05)),
        0.0);
    List<Position> reordered = new ArrayList<>(List.of(etf2, cash, etf1Reordered, direct));
    for (int i = 0; i < reordered.size(); i++) {
      Collections.rotate(reordered, 1);
      assertEquals(withCash, calculate(reordered, true));
    }
  }

  @Test
  @DisplayName("Two funds without common issues overlap by 0, never by a negative value")
  void overlapWithoutCommonIssue() {
    OverlapCellDto cell = overlap(new Composition(List.of(holding(SHARE_A, 0.6)), 0.0),
        new Composition(List.of(holding(SHARE_B, 0.7)), 0.0));
    assertEquals(OverlapStatus.COMPARABLE, cell.status());
    assertEquals(0.0, cell.companyOverlap(), EPS);
    assertEquals(0.0, cell.issueOverlap(), EPS);
    assertEquals(60.0, cell.bound(), EPS);
    assertEquals(List.of(), cell.commonCompanies());
  }

  @Test
  @DisplayName("A fund with a negative weight is not comparable, funds without holdings are listed once, in no pair")
  void overlapNotComparable() {
    OverlapCellDto shortCell = overlap(new Composition(List.of(holding(SHARE_A, 0.6)), 0.0),
        new Composition(List.of(holding(SHARE_A, 0.8), holding(SHARE_B, -0.1)), 0.0));
    assertEquals(OverlapStatus.NOT_COMPARABLE, shortCell.status());
    assertNull(shortCell.companyOverlap());

    var result = FundOverlapCalculator
        .calculate(List.of(new OverlapFund(21, "Fund A", new Composition(List.of(holding(SHARE_A, 0.6)), 0.0)),
            new OverlapFund(22, "Fund B", new Composition(List.of(holding(SHARE_B, 0.7)), 0.0)),
            new OverlapFund(23, "Bond ETF", new Composition(List.of(), 1.0)),
            new OverlapFund(24, "Aggregated ETF", new Composition(List.of(), 0.0))), ISSUES);
    assertEquals(List.of(21, 22), result.funds().stream().map(f -> f.idSecuritycurrency()).toList());
    assertEquals(1, result.cells().size());
    assertEquals(List.of("Aggregated ETF", "Bond ETF"), result.withoutHoldings().stream().map(f -> f.name()).toList());
  }

  @Test
  @DisplayName("Two share classes of one company overlap fully as company and not at all as issue")
  void overlapShareClasses() {
    OverlapCellDto cell = overlap(new Composition(List.of(holding(ALPHABET_A, 1.0)), 0.0),
        new Composition(List.of(holding(ALPHABET_C, 1.0)), 0.0));
    assertEquals(OverlapStatus.COMPARABLE, cell.status());
    assertEquals(100.0, cell.companyOverlap(), EPS);
    assertEquals(0.0, cell.issueOverlap(), EPS);
    assertEquals("02079K", cell.commonCompanies().getFirst().companyKey());
  }

  @Test
  @DisplayName("A direct bond closes as non-equity without entering funds and counts its business sector in concentration")
  void directNonEquityBond() {
    Position corporateBond = new Position(40, "Nvidia bond", 600.0, 1.0, PositionKind.DIRECT_NON_EQUITY, null, null,
        Map.of(EconomicSector.TECHNOLOGY, 1.0), null, "US");
    Position unknownBond = new Position(41, "Unclassified bond", 400.0, 1.0, PositionKind.DIRECT_NON_EQUITY, null, null,
        Map.of(EconomicSector.UNCLASSIFIED, 1.0), null, "CH");

    LookThroughDto result = calculate(List.of(corporateBond, unknownBond), false);
    assertEquals(1000.0, result.denominator(), EPS);
    assertEquals(List.of(), result.funds());
    assertEquals(false, result.singleHoldingsMissing());
    assertEquals(1000.0, closing(result, ReportRowType.NON_EQUITY).amount(), EPS);
    assertEquals(EconomicSector.TECHNOLOGY, result.concentration().largestSector());
    assertEquals(600.0, result.concentration().largestSectorAmount(), EPS);
    assertEquals(60.0, result.concentration().sectorCoverage(), EPS);
    assertEquals(1000.0, LookThroughCalculator.summedRows(result), EPS);
  }

  private static LookThroughDto calculate(List<Position> positions, boolean includeCash) {
    return LookThroughCalculator.calculate("CHF", positions, ISSUES, includeCash, _ -> null, null);
  }

  private static OverlapCellDto overlap(Composition a, Composition b) {
    var result = FundOverlapCalculator
        .calculate(List.of(new OverlapFund(21, "Fund A", a), new OverlapFund(22, "Fund B", b)), ISSUES);
    assertEquals(1, result.cells().size());
    return result.cells().getFirst();
  }

  /** 300 and 200 CHF identified, 100 CHF unidentified equities and 400 CHF bonds per 1 000 CHF. */
  private static Position mixedFund(double leverage) {
    return fund(30, "Mixed fund", 1000.0, leverage, List.of(holding(SHARE_A, 0.3), holding(SHARE_B, 0.2)), 0.4);
  }

  private static Position fund(int id, String name, double value, double leverage, List<Holding> holdings,
      double nonEquity) {
    return new Position(id, name, value, leverage, PositionKind.FUND, null, new Composition(holdings, nonEquity),
        Map.of(), null, null);
  }

  private static Holding holding(Issue issue, double weight) {
    return new Holding(issue.idEquityIssue(), weight, null, null);
  }

  private static Issue issue(int id, String isin, String companyKey) {
    return new Issue(id, isin, "Issue " + id, EconomicSector.TECHNOLOGY, companyKey, isin.substring(0, 2), false, null);
  }

  private static CompanyRowDto company(LookThroughDto result, Issue issue) {
    return result.companies().stream().filter(c -> c.idEquityIssue() == issue.idEquityIssue()).findFirst()
        .orElseThrow();
  }

  private static ClosingRowDto closing(LookThroughDto result, ReportRowType type) {
    return result.closingRows().stream().filter(r -> r.rowType() == type).findFirst().orElse(null);
  }
}
