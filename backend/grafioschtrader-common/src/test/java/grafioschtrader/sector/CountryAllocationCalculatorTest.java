package grafioschtrader.sector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.reportviews.securityaccount.CountryAllocationDto;
import grafioschtrader.reportviews.securityaccount.CountryAllocationDto.CountryRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.ClosingRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.SourceDto;
import grafioschtrader.sector.LookThroughCalculator.Composition;
import grafioschtrader.sector.LookThroughCalculator.Holding;
import grafioschtrader.sector.LookThroughCalculator.Issue;
import grafioschtrader.sector.LookThroughCalculator.Position;
import grafioschtrader.sector.LookThroughCalculator.PositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.ReportRowType;

/** Fixed positions whose country amounts were calculated by hand. */
class CountryAllocationCalculatorTest {

  private static final double EPS = 1e-9;
  private static final Issue NESTLE = issue(1, "CH0038863350", "CH", false);
  private static final Issue APPLE = issue(2, "US0378331005", "US", false);
  /** Incorporated in Ireland; only a holdings file names a country, its location of risk. */
  private static final Issue MEDTRONIC = issue(3, "IE00BTN1Y115", "US", true);
  private static final Issue NO_COUNTRY = issue(4, "KYG875721634", null, false);
  private static final Map<Integer, Issue> ISSUES = Map.of(1, NESTLE, 2, APPLE, 3, MEDTRONIC, 4, NO_COUNTRY);

  @Test
  @DisplayName("A SIX share, a world ETF and a US ETF give 7 200 US, 1 600 CH and 1 200 unknown of 10 000 CHF")
  void directShareAndTwoEtfs() {
    Position nestle = direct(10, "Nestlé", 1000.0, NESTLE, "CH");
    // Domiciled in Ireland; 5% non-equity and 10% without country fall into the unknown country with the rest.
    Position world = fund(11, "World ETF", 6000.0, 1.0,
        List.of(holding(APPLE, 0.6), holding(NESTLE, 0.1), holding(MEDTRONIC, 0.1), holding(NO_COUNTRY, 0.1)), 0.05);
    Position us = fund(12, "US ETF", 3000.0, 1.0, List.of(holding(APPLE, 0.9), holding(MEDTRONIC, 0.1)), 0.0);
    Position cash = new Position(-1, "CHF account", 1000.0, 1.0, PositionKind.CASH, null, null, Map.of(), null, null);

    CountryAllocationDto result = calculate(List.of(nestle, world, us, cash), false);
    assertEquals(10000.0, result.denominator(), EPS);
    assertEquals(List.of("US", "CH"), result.countries().stream().map(CountryRowDto::countryCode).toList());
    CountryRowDto usRow = country(result, "US");
    assertEquals(7200.0, usRow.amount(), EPS);
    assertEquals(72.0, usRow.percentage(), EPS);
    assertEquals(900.0, usRow.locationOfRiskAmount(), EPS);
    assertEquals(List.of(4200.0, 3000.0), usRow.sources().stream().map(SourceDto::amount).toList());
    assertEquals(0.7, usRow.sources().getFirst().weight(), EPS);
    CountryRowDto chRow = country(result, "CH");
    assertEquals(1600.0, chRow.amount(), EPS);
    assertEquals(0.0, chRow.locationOfRiskAmount(), EPS);
    assertNull(chRow.sources().getFirst().weight());
    assertEquals(1200.0, closing(result, ReportRowType.UNKNOWN_COUNTRY).amount(), EPS);
    assertEquals(88.0, result.countryCoverage(), EPS);
    assertEquals(9.0, result.locationOfRiskPercentage(), EPS);
    assertNull(closing(result, ReportRowType.CASH));
    assertEquals(10000.0, CountryAllocationCalculator.summedRows(result), EPS);

    CountryAllocationDto withCash = calculate(List.of(nestle, world, us, cash), true);
    assertEquals(1000.0, closing(withCash, ReportRowType.CASH).amount(), EPS);
    assertEquals(11000.0, CountryAllocationCalculator.summedRows(withCash), EPS);
    List<Position> reordered = new ArrayList<>(List.of(us, cash, world, nestle));
    for (int i = 0; i < reordered.size(); i++) {
      Collections.rotate(reordered, 1);
      assertEquals(withCash, calculate(reordered, true));
    }
  }

  @Test
  @DisplayName("One ISIN bought on two exchanges forms one country row with both listings as sources")
  void oneIsinTwoExchanges() {
    CountryAllocationDto result = calculate(
        List.of(direct(20, "Nestlé SIX", 500.0, NESTLE, null), direct(21, "Nestlé OTC", 300.0, NESTLE, null)), false);
    assertEquals(1, result.countries().size());
    assertEquals(800.0, country(result, "CH").amount(), EPS);
    assertEquals(List.of(20, 21), country(result, "CH").sources().stream().map(SourceDto::idSecuritycurrency).toList());
  }

  @Test
  @DisplayName("Missing data is unknown, never the domicile; issuer countries count for direct holdings and bonds")
  void missingDataAndIssuerCountries() {
    // A fund carries no issuer country: its domicile must not become a country row.
    Position noComposition = fund(30, "Fund without holdings", 2000.0, 1.0, null, 0.0);
    Position unlinked = direct(31, "Unlinked share", 500.0, null, "DE");
    Position unknown = direct(32, "Share without country", 400.0, null, null);
    Position privateShare = new Position(33, "Private AG", 300.0, 1.0, PositionKind.PRIVATE_EQUITY, null, null,
        Map.of(), null, "CH");
    Position bond = new Position(34, "Apple bond", 1000.0, 1.0, PositionKind.DIRECT_NON_EQUITY, null, null, Map.of(),
        null, "US");
    Position cfd = new Position(35, "CFD", 200.0, 1.0, PositionKind.MARGIN, null, null, Map.of(), null, null);
    Position leveraged = fund(36, "2x fund", 1000.0, 2.0, List.of(holding(APPLE, 0.5)), 0.0);

    CountryAllocationDto result = calculate(
        List.of(noComposition, unlinked, unknown, privateShare, bond, cfd, leveraged), false);
    assertEquals(5400.0, result.denominator(), EPS);
    assertEquals(List.of("US", "DE", "CH"), result.countries().stream().map(CountryRowDto::countryCode).toList());
    assertEquals(2000.0, country(result, "US").amount(), EPS);
    assertEquals(500.0, country(result, "DE").amount(), EPS);
    assertEquals(300.0, country(result, "CH").amount(), EPS);
    ClosingRowDto unknownRow = closing(result, ReportRowType.UNKNOWN_COUNTRY);
    assertEquals(3400.0, unknownRow.amount(), EPS);
    assertEquals(List.of(2000.0, 400.0, 1000.0), unknownRow.sources().stream().map(SourceDto::amount).toList());
    assertEquals(-1000.0, closing(result, ReportRowType.LEVERAGE_RESIDUAL).amount(), EPS);
    assertEquals(200.0, closing(result, ReportRowType.OUTSIDE_CLASSIFICATION).amount(), EPS);
    assertEquals(
        List.of(ReportRowType.UNKNOWN_COUNTRY, ReportRowType.LEVERAGE_RESIDUAL, ReportRowType.OUTSIDE_CLASSIFICATION),
        result.closingRows().stream().map(ClosingRowDto::rowType).toList());
    assertEquals(5400.0, CountryAllocationCalculator.summedRows(result), EPS);
  }

  private static CountryAllocationDto calculate(List<Position> positions, boolean includeCash) {
    return CountryAllocationCalculator.calculate("CHF", positions, ISSUES, includeCash, null);
  }

  private static Position direct(int id, String name, double value, Issue issue, String issuerCountry) {
    return new Position(id, name, value, 1.0, PositionKind.DIRECT_EQUITY, issue == null ? null : issue.idEquityIssue(),
        null, Map.of(EconomicSector.CONSUMER_DEFENSIVE, 1.0), null, issuerCountry);
  }

  private static Position fund(int id, String name, double value, double leverage, List<Holding> holdings,
      double nonEquity) {
    return new Position(id, name, value, leverage, PositionKind.FUND, null,
        holdings == null ? null : new Composition(holdings, nonEquity), Map.of(), null, null);
  }

  private static Holding holding(Issue issue, double weight) {
    return new Holding(issue.idEquityIssue(), weight, null, null);
  }

  private static Issue issue(int id, String isin, String countryCode, boolean locationOfRisk) {
    return new Issue(id, isin, "Issue " + id, EconomicSector.TECHNOLOGY, null, countryCode, locationOfRisk, null);
  }

  private static CountryRowDto country(CountryAllocationDto result, String code) {
    return result.countries().stream().filter(c -> c.countryCode().equals(code)).findFirst().orElseThrow();
  }

  private static ClosingRowDto closing(CountryAllocationDto result, ReportRowType type) {
    return result.closingRows().stream().filter(r -> r.rowType() == type).findFirst().orElse(null);
  }
}
