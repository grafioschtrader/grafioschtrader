package grafioschtrader.sector;

import static grafioschtrader.types.AssetclassType.CURRENCY_CASH;
import static grafioschtrader.types.AssetclassType.CURRENCY_PAIR;
import static grafioschtrader.types.AssetclassType.EQUITIES;
import static grafioschtrader.types.AssetclassType.FIXED_INCOME;
import static grafioschtrader.types.AssetclassType.MULTI_ASSET;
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
import grafioschtrader.reportviews.securityaccount.LookThroughDto.SourceDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.AssetclassTotalDto;
import grafioschtrader.sector.LookThroughCalculator.BondHolding;
import grafioschtrader.sector.LookThroughCalculator.Composition;
import grafioschtrader.sector.LookThroughCalculator.Holding;
import grafioschtrader.sector.LookThroughCalculator.Issue;
import grafioschtrader.sector.LookThroughCalculator.Issuer;
import grafioschtrader.sector.LookThroughCalculator.Position;
import grafioschtrader.sector.LookThroughCalculator.PositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.MarketClass;
import grafioschtrader.types.ReportRowType;
import grafioschtrader.types.SectorSleeve;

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
    Position cash = new Position(-1, "CHF account", 1000.0, 1.0, PositionKind.CASH, null, null, Map.of(), null, null,
        CURRENCY_CASH, false, null);

    CountryAllocationDto result = calculate(List.of(nestle, world, us, cash), false);
    assertEquals(10000.0, result.denominator(), EPS);
    assertEquals(List.of("US", "CH"), countries(result).stream().map(CountryRowDto::countryCode).toList());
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
  void marketClassPrecedesAmountAndClosingRowsStayOutside() {
    var positions = List.of(direct(1, "Swiss", 10, null, "CH"), direct(2, "Brazil", 20, null, "BR"),
        direct(3, "Vietnam", 30, null, "VN"), direct(4, "Offshore", 40, null, "KY"),
        direct(5, "Unknown", 50, null, null), direct(6, "US", 15, null, "US"));
    var classes = Map.of("CH", MarketClass.DEVELOPED, "US", MarketClass.DEVELOPED, "BR", MarketClass.EMERGING, "VN",
        MarketClass.FRONTIER);
    var result = CountryAllocationCalculator.calculate("CHF", positions, Map.of(), classes, false, null);
    assertEquals(List.of("US", "CH", "BR", "VN", "KY"),
        countries(result).stream().map(CountryRowDto::countryCode).toList());
    for (var row : countries(result)) {
      assertEquals(classes.get(row.countryCode()), row.marketClass());
    }
    assertEquals(ReportRowType.UNKNOWN_COUNTRY, result.rows().getLast().rowType());
    assertNull(result.rows().getLast().marketClass());
    assertEquals(165, CountryAllocationCalculator.summedRows(result), EPS);
  }

  @Test
  @DisplayName("One ISIN bought on two exchanges forms one country row with both listings as sources")
  void oneIsinTwoExchanges() {
    CountryAllocationDto result = calculate(
        List.of(direct(20, "Nestlé SIX", 500.0, NESTLE, null), direct(21, "Nestlé OTC", 300.0, NESTLE, null)), false);
    assertEquals(1, countries(result).size());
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
        Map.of(), null, "CH", EQUITIES, false, null);
    Position bond = new Position(34, "Apple bond", 1000.0, 1.0, PositionKind.DIRECT_NON_EQUITY, null, null, Map.of(),
        null, "US", FIXED_INCOME, false, null);
    Position cfd = new Position(35, "CFD", 200.0, 1.0, PositionKind.MARGIN, null, null, Map.of(), null, null,
        CURRENCY_PAIR, true, null);
    Position leveraged = fund(36, "2x fund", 1000.0, 2.0, List.of(holding(APPLE, 0.5)), 0.0);

    CountryAllocationDto result = calculate(
        List.of(noComposition, unlinked, unknown, privateShare, bond, cfd, leveraged), false);
    assertEquals(5400.0, result.denominator(), EPS);
    assertEquals(List.of("US", "DE", "CH", "US"), countries(result).stream().map(CountryRowDto::countryCode).toList());
    assertEquals(1000.0, country(result, "US").amount(), EPS);
    assertEquals(1000.0, row(result, "FIXED_INCOME/COUNTRY/US").amount(), EPS);
    assertEquals(3, result.countryCount());
    assertEquals(500.0, country(result, "DE").amount(), EPS);
    assertEquals(300.0, country(result, "CH").amount(), EPS);
    CountryRowDto unknownRow = closing(result, ReportRowType.UNKNOWN_COUNTRY);
    assertEquals(3400.0, unknownRow.amount(), EPS);
    assertEquals(List.of(2000.0, 400.0, 1000.0), unknownRow.sources().stream().map(SourceDto::amount).toList());
    assertEquals(-1000.0, closing(result, ReportRowType.LEVERAGE_RESIDUAL).amount(), EPS);
    assertEquals(200.0, closing(result, ReportRowType.OUTSIDE_CLASSIFICATION).amount(), EPS);
    assertEquals(
        List.of(ReportRowType.UNKNOWN_COUNTRY, ReportRowType.LEVERAGE_RESIDUAL, ReportRowType.OUTSIDE_CLASSIFICATION),
        result.rows().stream().filter(r -> r.countryCode() == null).map(CountryRowDto::rowType).toList());
    assertEquals(5400.0, CountryAllocationCalculator.summedRows(result), EPS);
  }

  @Test
  @DisplayName("Novartis shares and bonds stay in their classes and the mixed fund splits by sleeve")
  void countriesByAssetclass() {
    Issue novartis = issue(5, "CH0012005267", "CH", false);
    var swiss = new Issuer(1, "CH", false);
    var us = new Issuer(2, "US", true);
    var unknown = new Issuer(3, null, false);
    var share = direct(40, "Novartis", 100, novartis, "CH");
    var bond = new Position(41, "Novartis bond", 150, 1, PositionKind.DIRECT_NON_EQUITY, null, null, Map.of(), null,
        "DE", FIXED_INCOME, false, swiss);
    var equityFund = fund(42, "Equity fund", 200, 1, List.of(holding(APPLE, 0.75), holding(novartis, 0.25)), 0);
    var bondFund = new Position(43, "Bond fund", 250, 1, PositionKind.FUND, null,
        new Composition(List.of(),
            List.of(new BondHolding(swiss, SectorSleeve.FIXED_INCOME, 0.5, 0.7),
                new BondHolding(us, SectorSleeve.FIXED_INCOME, 0.4, 0.4),
                new BondHolding(unknown, SectorSleeve.FIXED_INCOME, 0.1, 0.1)),
            1, 1.2),
        Map.of(), null, null, FIXED_INCOME, false, null);
    var mixed = new Position(44, "Mixed fund", 300, 1, PositionKind.FUND, null,
        new Composition(List.of(holding(novartis, 0.2), holding(APPLE, 0.1)),
            List.of(new BondHolding(swiss, SectorSleeve.FIXED_INCOME, 0.4, 0.4),
                new BondHolding(us, SectorSleeve.CONVERTIBLE_BOND, 0.2, 0.2)),
            0.7, 1),
        Map.of(), null, null, MULTI_ASSET, false, null);
    var result = CountryAllocationCalculator.calculate("CHF", List.of(share, bond, equityFund, bondFund, mixed),
        Map.of(5, novartis, 2, APPLE), Map.of(), false, null);
    assertEquals(
        List.of("EQUITIES/COUNTRY/CH", "EQUITIES/COUNTRY/US", "FIXED_INCOME/COUNTRY/CH", "FIXED_INCOME/COUNTRY/US",
            "FIXED_INCOME/UNKNOWN_COUNTRY", "MULTI_ASSET/UNKNOWN_COUNTRY", "CONVERTIBLE_BOND/COUNTRY/US"),
        result.rows().stream().map(CountryRowDto::rowId).toList());
    assertEquals(210, row(result, "EQUITIES/COUNTRY/CH").amount(), EPS);
    var debt = row(result, "FIXED_INCOME/COUNTRY/CH");
    assertEquals(395, debt.amount(), EPS);
    assertEquals(39500.0 / 520, debt.percentageOfAssetclass(), EPS);
    assertEquals(List.of(150.0, 125.0, 120.0), debt.sources().stream().map(SourceDto::amount).toList());
    assertEquals(100, row(result, "FIXED_INCOME/COUNTRY/US").locationOfRiskAmount(), EPS);
    assertEquals(25, row(result, "FIXED_INCOME/UNKNOWN_COUNTRY").amount(), EPS);
    assertEquals(30, row(result, "MULTI_ASSET/UNKNOWN_COUNTRY").amount(), EPS);
    assertEquals(60, row(result, "CONVERTIBLE_BOND/COUNTRY/US").amount(), EPS);
    assertEquals(2, result.countryCount());
    assertEquals(99500.0 / 1050, result.countryCoverage(), EPS);
    assertEquals(16000.0 / 1050, result.locationOfRiskPercentage(), EPS);
    assertEquals(1000, result.denominator(), EPS);
    assertEquals(4, result.assetclassTotals().size());
    for (var total : result.assetclassTotals()) {
      var leaves = result.rows().stream().filter(r -> r.assetclassType() == total.assetclassType()).toList();
      assertEquals(total.amount(), leaves.stream().mapToDouble(CountryRowDto::amount).sum(), EPS);
      assertEquals(100, leaves.stream().mapToDouble(CountryRowDto::percentageOfAssetclass).sum(), EPS);
      assertEquals(total.amount() / 10, total.percentage(), EPS);
    }
    assertEquals(result.denominator(), result.assetclassTotals().stream().mapToDouble(AssetclassTotalDto::amount).sum(),
        EPS);
  }

  @Test
  @DisplayName("A short CFD notional of -400 reduces the country and the rows still sum to the account value")
  void shortCfdNotional() {
    Position share = direct(10, "Apple", 1000.0, APPLE, "US");
    Position cfd = new Position(70, "Short CFD", 50.0, 1.0, PositionKind.CFD, null,
        new Composition(List.of(holding(APPLE, 1.0)), 0.0), Map.of(), null, null, EQUITIES, false, null, false, null,
        -400.0);
    CountryAllocationDto result = calculate(List.of(share, cfd), false);
    assertEquals(600.0, country(result, "US").amount(), EPS);
    assertEquals(-400.0, country(result, "US").sources().get(1).exposure(), EPS);
    assertEquals(450.0, closing(result, ReportRowType.LEVERAGE_RESIDUAL).amount(), EPS);
    assertEquals(1050.0, result.denominator(), EPS);
    assertEquals(1050.0, CountryAllocationCalculator.summedRows(result), EPS);
  }

  @Test
  @DisplayName("A fully hedged country is on no side, an over-hedged one on the negative side, the residual apart")
  void chartSides() {
    Position apple = direct(10, "Apple", 18000.0, APPLE, "US");
    Position appleShort = shortCfd(70, 500.0, APPLE, -18000.0);
    Position nestle = direct(11, "Nestlé", 1000.0, NESTLE, "CH");
    Position nestleShort = shortCfd(71, -100.0, NESTLE, -3000.0);
    CountryAllocationDto result = calculate(List.of(apple, appleShort, nestle, nestleShort), false);

    assertEquals(0.0, country(result, "US").amount(), EPS);
    assertEquals(-2000.0, country(result, "CH").amount(), EPS);
    assertEquals(21400.0, closing(result, ReportRowType.LEVERAGE_RESIDUAL).amount(), EPS);
    assertEquals(0.0, result.positiveTotal(), EPS);
    assertEquals(-2000.0, result.negativeTotal(), EPS);
    assertEquals(21400.0, result.leverageResidual(), EPS);
    assertEquals(19400.0, result.denominator(), EPS);
    assertEquals(result.denominator(), result.positiveTotal() + result.negativeTotal() + result.leverageResidual(),
        EPS);
    AssetclassTotalDto equities = result.assetclassTotals().getFirst();
    assertEquals(0.0, equities.positiveAmount(), EPS);
    assertEquals(-2000.0, equities.negativeAmount(), EPS);
    assertEquals(21400.0, equities.leverageResidual(), EPS);
    assertEquals(equities.amount(), equities.positiveAmount() + equities.negativeAmount() + equities.leverageResidual(),
        EPS);
  }

  /** A short CFD on one share, with its account value (the unrealized result) and its signed notional. */
  private static Position shortCfd(int id, double value, Issue issue, double notional) {
    return new Position(id, "Short CFD " + id, value, 1.0, PositionKind.CFD, null,
        new Composition(List.of(holding(issue, 1.0)), 0.0), Map.of(), null, null, EQUITIES, false, null, false, null,
        notional);
  }

  private static CountryAllocationDto calculate(List<Position> positions, boolean includeCash) {
    return CountryAllocationCalculator.calculate("CHF", positions, ISSUES, Map.of(), includeCash, null);
  }

  private static Position direct(int id, String name, double value, Issue issue, String issuerCountry) {
    return new Position(id, name, value, 1.0, PositionKind.DIRECT_EQUITY, issue == null ? null : issue.idEquityIssue(),
        null, Map.of(EconomicSector.CONSUMER_DEFENSIVE, 1.0), null, issuerCountry, EQUITIES, false, null);
  }

  private static Position fund(int id, String name, double value, double leverage, List<Holding> holdings,
      double nonEquity) {
    return new Position(id, name, value, leverage, PositionKind.FUND, null,
        holdings == null ? null : new Composition(holdings, nonEquity), Map.of(), null, null, EQUITIES, false, null);
  }

  private static Holding holding(Issue issue, double weight) {
    return new Holding(issue.idEquityIssue(), weight, null, null);
  }

  private static Issue issue(int id, String isin, String countryCode, boolean locationOfRisk) {
    return new Issue(id, isin, "Issue " + id, EconomicSector.TECHNOLOGY, null, countryCode, locationOfRisk, null);
  }

  private static List<CountryRowDto> countries(CountryAllocationDto result) {
    return result.rows().stream().filter(r -> r.rowType() == ReportRowType.COUNTRY).toList();
  }

  private static CountryRowDto row(CountryAllocationDto result, String id) {
    return result.rows().stream().filter(r -> r.rowId().equals(id)).findFirst().orElseThrow();
  }

  private static CountryRowDto country(CountryAllocationDto result, String code) {
    return countries(result).stream().filter(c -> c.countryCode().equals(code)).findFirst().orElseThrow();
  }

  private static CountryRowDto closing(CountryAllocationDto result, ReportRowType type) {
    return result.rows().stream().filter(r -> r.rowType() == type).findFirst().orElse(null);
  }
}
