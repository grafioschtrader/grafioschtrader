package grafioschtrader.sector;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.reportviews.securityaccount.BondStructureDto;
import grafioschtrader.reportviews.securityaccount.BondStructureDto.BondStructureRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.AssetclassTotalDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.ClassAmountDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.ClosingRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.CompanyRowDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.CompanyTotalDto;
import grafioschtrader.reportviews.securityaccount.LookThroughOverlapDto.OverlapCellDto;
import grafioschtrader.sector.FundOverlapCalculator.OverlapFund;
import grafioschtrader.sector.LookThroughCalculator.BondHolding;
import grafioschtrader.sector.LookThroughCalculator.Composition;
import grafioschtrader.sector.LookThroughCalculator.Holding;
import grafioschtrader.sector.LookThroughCalculator.Issue;
import grafioschtrader.sector.LookThroughCalculator.Issuer;
import grafioschtrader.sector.LookThroughCalculator.Position;
import grafioschtrader.sector.LookThroughCalculator.PositionKind;
import grafioschtrader.sector.SectorCalculation.Weight;
import grafioschtrader.sector.SectorCalculation.WeightKey;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.BondIssuerType;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.MarketClass;
import grafioschtrader.types.OverlapStatus;
import grafioschtrader.types.ReportRowType;
import grafioschtrader.types.SectorSleeve;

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
  @DisplayName("A direct bond without issuer closes as not identified, a private bond as private position, both keeping sector coverage")
  void directNonEquityBond() {
    Position corporateBond = new Position(40, "Nvidia bond", 600.0, 1.0, PositionKind.DIRECT_NON_EQUITY, null, null,
        Map.of(EconomicSector.TECHNOLOGY, 1.0), null, "US", AssetclassType.FIXED_INCOME, false, null);
    Position unknownBond = new Position(41, "Unclassified bond", 400.0, 1.0, PositionKind.DIRECT_NON_EQUITY, null, null,
        Map.of(EconomicSector.UNCLASSIFIED, 1.0), null, "CH", AssetclassType.FIXED_INCOME, false, null);

    LookThroughDto result = calculate(List.of(corporateBond, unknownBond), false);
    assertEquals(1000.0, result.denominator(), EPS);
    assertEquals(List.of(), result.funds());
    assertEquals(false, result.singleHoldingsMissing());
    assertEquals(2, result.closingRows().size());
    assertEquals(List.of(ReportRowType.NOT_IDENTIFIED, ReportRowType.NOT_IDENTIFIED),
        result.closingRows().stream().map(ClosingRowDto::rowType).toList());
    assertEquals(EconomicSector.TECHNOLOGY, result.concentration().largestSector());
    assertEquals(600.0, result.concentration().largestSectorAmount(), EPS);
    assertEquals(60.0, result.concentration().sectorCoverage(), EPS);
    assertEquals(1000.0, LookThroughCalculator.summedRows(result), EPS);
    assertEquals(1000.0, LookThroughCalculator.summedTotalRows(result), EPS);
  }

  @Test
  @DisplayName("Shares and bonds stay separate by asset class and combine per company across classes")
  void companiesByAssetclassAndCompanyTotals() {
    Issue novartisShare = new Issue(10, "CH0012005267", "Novartis AG", EconomicSector.HEALTH_CARE, "NOVARTIS", "CH",
        false, null);
    Issue appleShare = new Issue(11, "US0378331005", "Apple Inc", EconomicSector.TECHNOLOGY, "037833", "US", false,
        null);
    Issuer novartisBond = new Issuer(1, "Novartis Finance", EconomicSector.HEALTH_CARE, "NOVARTIS", "CH", false);
    Issuer appleBond = new Issuer(2, "Apple Inc", EconomicSector.TECHNOLOGY, "037833", "US", false);
    Issuer unreviewedCorp = new Issuer(3, "Roche Finance Europe", EconomicSector.HEALTH_CARE, null, "CH", false);
    Issuer swissSov = new Issuer(4, "Swiss Confederation", EconomicSector.SOVEREIGN, null, "CH", false);

    Position share = new Position(50, "Novartis", 100.0, 1.0, PositionKind.DIRECT_EQUITY, novartisShare.idEquityIssue(),
        null, Map.of(EconomicSector.HEALTH_CARE, 1.0), null, "CH", AssetclassType.EQUITIES, false, null);
    Position bond = new Position(51, "Novartis Bond", 150.0, 1.0, PositionKind.DIRECT_NON_EQUITY, null, null,
        Map.of(EconomicSector.HEALTH_CARE, 1.0), null, "CH", AssetclassType.FIXED_INCOME, false, novartisBond);
    Position equityFund = new Position(52, "Equity Fund", 200.0, 1.0, PositionKind.FUND, null,
        new Composition(List.of(holding(appleShare, 0.60), holding(novartisShare, 0.25)), List.of(), 0.05, 1.0),
        Map.of(new WeightKey(SectorSleeve.EQUITIES, EconomicSector.TECHNOLOGY), Weight.of(0.60, null),
            new WeightKey(SectorSleeve.EQUITIES, EconomicSector.HEALTH_CARE), Weight.of(0.25, null),
            new WeightKey(SectorSleeve.EQUITIES, EconomicSector.UNCLASSIFIED), Weight.of(0.10, null),
            new WeightKey(SectorSleeve.HELD, EconomicSector.NON_EQUITY), Weight.of(0.05, null)),
        null, null, AssetclassType.EQUITIES, false, null, false, null);
    Position bondFund = new Position(53, "Bond Fund", 250.0, 1.0, PositionKind.FUND, null,
        new Composition(List.of(),
            List.of(new BondHolding(novartisBond, SectorSleeve.FIXED_INCOME, 0.40, 0.40),
                new BondHolding(appleBond, SectorSleeve.FIXED_INCOME, 0.20, 0.20),
                new BondHolding(unreviewedCorp, SectorSleeve.FIXED_INCOME, 0.16, 0.16),
                new BondHolding(swissSov, SectorSleeve.FIXED_INCOME, 0.14, 0.14)),
            0.06, 1.0),
        Map.of(new WeightKey(SectorSleeve.FIXED_INCOME, EconomicSector.HEALTH_CARE), Weight.of(0.60, null),
            new WeightKey(SectorSleeve.FIXED_INCOME, EconomicSector.TECHNOLOGY), Weight.of(0.20, null),
            new WeightKey(SectorSleeve.FIXED_INCOME, EconomicSector.SOVEREIGN), Weight.of(0.14, null),
            new WeightKey(SectorSleeve.HELD, EconomicSector.NON_EQUITY), Weight.of(0.06, null)),
        null, null, AssetclassType.FIXED_INCOME, false, null, false, null);
    Position mixedFund = new Position(54, "Multi-Asset Fund", 300.0, 1.0, PositionKind.FUND, null,
        new Composition(List.of(holding(appleShare, 0.30), holding(novartisShare, 0.10)),
            List.of(new BondHolding(appleBond, SectorSleeve.FIXED_INCOME, 0.20, 0.20),
                new BondHolding(unreviewedCorp, SectorSleeve.CONVERTIBLE_BOND, 0.10, 0.10)),
            0.15, 1.0),
        Map.of(new WeightKey(SectorSleeve.EQUITIES, EconomicSector.TECHNOLOGY), Weight.of(0.30, null),
            new WeightKey(SectorSleeve.EQUITIES, EconomicSector.HEALTH_CARE), Weight.of(0.10, null),
            new WeightKey(SectorSleeve.EQUITIES, EconomicSector.UNCLASSIFIED), Weight.of(0.05, null),
            new WeightKey(SectorSleeve.FIXED_INCOME, EconomicSector.TECHNOLOGY), Weight.of(0.20, null),
            new WeightKey(SectorSleeve.FIXED_INCOME, EconomicSector.UNCLASSIFIED), Weight.of(0.05, null),
            new WeightKey(SectorSleeve.CONVERTIBLE_BOND, EconomicSector.HEALTH_CARE), Weight.of(0.10, null),
            new WeightKey(SectorSleeve.HELD, EconomicSector.NON_EQUITY), Weight.of(0.15, null),
            new WeightKey(SectorSleeve.HELD, EconomicSector.UNCLASSIFIED), Weight.of(0.05, null)),
        null, null, AssetclassType.MULTI_ASSET, false, null, false, null);

    LookThroughDto result = LookThroughCalculator.calculate("CHF",
        List.of(share, bond, equityFund, bondFund, mixedFund), Map.of(10, novartisShare, 11, appleShare), false,
        _ -> null, null);

    assertEquals(1000.0, result.denominator(), EPS);
    assertEquals(1000.0, LookThroughCalculator.summedRows(result), EPS);
    assertEquals(1000.0, LookThroughCalculator.summedTotalRows(result), EPS);

    // Novartis share under Equities and Novartis bond (direct + bond fund) under Fixed income are separate rows.
    CompanyRowDto novartisEq = companyInClass(result, AssetclassType.EQUITIES, "NOVARTIS");
    CompanyRowDto novartisFi = companyInClass(result, AssetclassType.FIXED_INCOME, "NOVARTIS");
    assertEquals(180.0, novartisEq.amount(), EPS);
    assertEquals(100.0, novartisEq.direct(), EPS);
    assertEquals(80.0, novartisEq.throughFunds(), EPS);
    assertEquals(List.of(new ClassAmountDto(AssetclassType.FIXED_INCOME, 250.0, 25.0)), novartisEq.otherClasses());
    assertEquals(250.0, novartisFi.amount(), EPS);
    assertEquals(150.0, novartisFi.direct(), EPS);
    assertEquals(100.0, novartisFi.throughFunds(), EPS);
    assertEquals(List.of(new ClassAmountDto(AssetclassType.EQUITIES, 180.0, 18.0)), novartisFi.otherClasses());

    // US bond issuer joins Apple's company key within Fixed income, without summing with Equities.
    CompanyRowDto appleEq = companyInClass(result, AssetclassType.EQUITIES, "037833");
    CompanyRowDto appleFi = companyInClass(result, AssetclassType.FIXED_INCOME, "037833");
    assertEquals(210.0, appleEq.amount(), EPS);
    assertEquals(110.0, appleFi.amount(), EPS);
    assertEquals(ReportRowType.COMPANY, appleFi.rowType());
    assertEquals(ReportRowType.BOND_ISSUER, appleFi.issues().getFirst().rowType());
    assertEquals(List.of(new ClassAmountDto(AssetclassType.EQUITIES, 210.0, 21.0)), appleFi.otherClasses());

    // Every asset class sums its companies and closing rows to its class total.
    assertEquals(
        List.of(AssetclassType.EQUITIES, AssetclassType.FIXED_INCOME, AssetclassType.MULTI_ASSET,
            AssetclassType.CONVERTIBLE_BOND),
        result.assetclassTotals().stream().map(AssetclassTotalDto::assetclassType).toList());
    for (AssetclassTotalDto total : result.assetclassTotals()) {
      double companySum = result.companies().stream().filter(c -> c.assetclassType() == total.assetclassType())
          .mapToDouble(CompanyRowDto::amount).sum();
      double closingSum = result.closingRows().stream().filter(c -> c.assetclassType() == total.assetclassType())
          .mapToDouble(ClosingRowDto::amount).sum();
      assertEquals(total.amount(), companySum + closingSum, EPS);
    }

    // Grouping by company sums Novartis across classes, keeps unreviewed issuers and sovereigns as own rows.
    CompanyTotalDto novartisTotal = result.companyTotals().stream().filter(c -> "NOVARTIS".equals(c.companyKey()))
        .findFirst().orElseThrow();
    assertEquals(1, novartisTotal.rank());
    assertEquals(430.0, novartisTotal.amount(), EPS);
    assertEquals(43.0, novartisTotal.percentage(), EPS);
    assertEquals(List.of(new ClassAmountDto(AssetclassType.EQUITIES, 180.0, 18.0),
        new ClassAmountDto(AssetclassType.FIXED_INCOME, 250.0, 25.0)), novartisTotal.classAmounts());

    CompanyTotalDto unreviewedTotal = result.companyTotals().stream()
        .filter(c -> Integer.valueOf(3).equals(c.idBondIssuer())).findFirst().orElseThrow();
    assertEquals(ReportRowType.BOND_ISSUER, unreviewedTotal.rowType());
    assertEquals(70.0, unreviewedTotal.amount(), EPS);
    assertEquals(1, result.unreviewedIssuers().count());
    assertEquals(70.0, result.unreviewedIssuers().amount(), EPS);

    CompanyTotalDto sovereignTotal = result.companyTotals().stream()
        .filter(c -> Integer.valueOf(4).equals(c.idBondIssuer())).findFirst().orElseThrow();
    assertEquals(ReportRowType.BOND_ISSUER, sovereignTotal.rowType());
    assertEquals(EconomicSector.SOVEREIGN, sovereignTotal.sector());
    assertEquals(35.0, sovereignTotal.amount(), EPS);

    // Concentration across classes counts Novartis once (Novartis, Apple, Unreviewed Corp, Swiss Confederation = 4).
    assertEquals(4, result.concentration().companyCount());
    assertEquals(855.0, result.concentration().topTenAmount(), EPS);
    assertEquals(85.5, result.concentration().companyCoverage(), EPS);
    assertEquals("NOVARTIS", result.concentration().largestCompany().companyKey());
    assertEquals(430.0, result.concentration().largestCompany().amount(), EPS);
  }

  @Test
  @DisplayName("Government-related issuers stay separate without inflating the amount awaiting company assignment")
  void unreviewedDebt() {
    var agency = new Issuer(1, "Agency", EconomicSector.GOVERNMENT_RELATED, null, "US", false);
    var corporate = new Issuer(2, "Company", EconomicSector.CORPORATE_UNSPECIFIED, null, "US", false);
    var fund = new Position(20, "Debt", 100, 1, PositionKind.FUND, null,
        new Composition(List.of(),
            List.of(new BondHolding(agency, SectorSleeve.FIXED_INCOME, 0.7, 0.7),
                new BondHolding(corporate, SectorSleeve.FIXED_INCOME, 0.3, 0.3)),
            0, 1),
        Map.of(agency.sector(), 0.7, corporate.sector(), 0.3), null, null, AssetclassType.FIXED_INCOME, false, null);
    var result = calculate(List.of(fund), false);
    assertEquals(2, result.companyTotals().size());
    assertEquals(1, result.unreviewedIssuers().count());
    assertEquals(30, result.unreviewedIssuers().amount(), EPS);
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

  @Test
  @DisplayName("A short CFD notional of -400 reduces the company and the rows still sum to the account value")
  void shortCfdNotional() {
    Position share = new Position(10, "Share A", 1000.0, 1.0, PositionKind.DIRECT_EQUITY, SHARE_A.idEquityIssue(), null,
        Map.of(EconomicSector.TECHNOLOGY, 1.0), null, null, AssetclassType.EQUITIES, false, null);
    Position cfd = new Position(70, "Short CFD", 50.0, 1.0, PositionKind.CFD, null,
        new Composition(List.of(holding(SHARE_A, 1.0)), 0.0), Map.of(), null, null, AssetclassType.EQUITIES, false,
        null, false, null, -400.0);
    LookThroughDto result = calculate(List.of(share, cfd), false);
    assertEquals(600.0, company(result, SHARE_A).amount(), EPS);
    assertEquals(450.0, closing(result, ReportRowType.LEVERAGE_RESIDUAL).amount(), EPS);
    assertEquals(1050.0, result.denominator(), EPS);
    assertEquals(1050.0, LookThroughCalculator.summedRows(result), EPS);
    var source = company(result, SHARE_A).sources().stream().filter(s -> s.idSecuritycurrency() == 70).findFirst()
        .orElseThrow();
    assertEquals(-400.0, source.exposure(), EPS);
    assertEquals(50.0, source.accountValueSecurityMC(), EPS);
  }

  @Test
  @DisplayName("A share hedged by a short CFD nets to 0 on no side; the residual of 18 500 is kept apart")
  void hedgedCompanyChartSides() {
    Position share = new Position(10, "Share A", 18000.0, 1.0, PositionKind.DIRECT_EQUITY, SHARE_A.idEquityIssue(),
        null, Map.of(EconomicSector.TECHNOLOGY, 1.0), null, null, AssetclassType.EQUITIES, false, null);
    Position cfd = new Position(70, "Short CFD", 500.0, 1.0, PositionKind.CFD, null,
        new Composition(List.of(holding(SHARE_A, 1.0)), 0.0), Map.of(), null, null, AssetclassType.EQUITIES, false,
        null, false, null, -18000.0);
    LookThroughDto result = calculate(List.of(share, cfd), false);

    assertEquals(0.0, company(result, SHARE_A).amount(), EPS);
    assertEquals(18500.0, closing(result, ReportRowType.LEVERAGE_RESIDUAL).amount(), EPS);
    assertEquals(0.0, result.positiveTotal(), EPS);
    assertEquals(0.0, result.negativeTotal(), EPS);
    assertEquals(0.0, result.companyTotalsPositive(), EPS);
    assertEquals(0.0, result.companyTotalsNegative(), EPS);
    assertEquals(18500.0, result.leverageResidual(), EPS);
    assertEquals(18500.0, result.denominator(), EPS);
    CompanyTotalDto total = result.companyTotals().getFirst();
    assertEquals(0.0, total.positiveAmount(), EPS);
    assertEquals(0.0, total.negativeAmount(), EPS);
    AssetclassTotalDto equities = result.assetclassTotals().getFirst();
    assertEquals(0.0, equities.positiveAmount(), EPS);
    assertEquals(0.0, equities.negativeAmount(), EPS);
    assertEquals(18500.0, equities.leverageResidual(), EPS);
  }

  @Test
  @DisplayName("A company long in its share and short in its bond carries both side amounts")
  void companyOnBothSides() {
    Issue share = new Issue(10, "CH0012005267", "Novartis AG", EconomicSector.HEALTH_CARE, "NOVARTIS", "CH", false,
        null);
    Issuer issuer = new Issuer(1, "Novartis Finance", EconomicSector.HEALTH_CARE, "NOVARTIS", "CH", false);
    Position direct = new Position(50, "Novartis", 100.0, 1.0, PositionKind.DIRECT_EQUITY, share.idEquityIssue(), null,
        Map.of(EconomicSector.HEALTH_CARE, 1.0), null, "CH", AssetclassType.EQUITIES, false, null);
    // A bond fund of 100 that is short the Novartis bond by 20 % holds 120 % in other, unidentified bonds.
    Position bondFund = new Position(53, "Bond Fund", 100.0, 1.0, PositionKind.FUND, null,
        new Composition(List.of(), List.of(new BondHolding(issuer, SectorSleeve.FIXED_INCOME, -0.2, 0.2)), 0.0, 1.0),
        Map.of(), null, null, AssetclassType.FIXED_INCOME, false, null, false, null);
    LookThroughDto result = LookThroughCalculator.calculate("CHF", List.of(direct, bondFund), Map.of(10, share), false,
        _ -> null, null);

    CompanyTotalDto novartis = result.companyTotals().stream().filter(c -> "NOVARTIS".equals(c.companyKey()))
        .findFirst().orElseThrow();
    assertEquals(80.0, novartis.amount(), EPS);
    assertEquals(100.0, novartis.positiveAmount(), EPS);
    assertEquals(-20.0, novartis.negativeAmount(), EPS);
    AssetclassTotalDto fixedIncome = result.assetclassTotals().stream()
        .filter(t -> t.assetclassType() == AssetclassType.FIXED_INCOME).findFirst().orElseThrow();
    assertEquals(-20.0, fixedIncome.negativeAmount(), EPS);
    assertEquals(fixedIncome.amount(), fixedIncome.positiveAmount() + fixedIncome.negativeAmount(), EPS);
    assertEquals(200.0, result.denominator(), EPS);
    assertEquals(result.denominator(), result.positiveTotal() + result.negativeTotal() + result.leverageResidual(),
        EPS);
    assertEquals(result.denominator(),
        result.companyTotalsPositive() + result.companyTotalsNegative() + result.leverageResidual(), EPS);
  }

  @Test
  @DisplayName("Currency split combines fund currency weights, unknown funds and direct bonds while ignoring fund share-class currency")
  void bondCurrencySplitAndDirectBonds() {
    Issuer turkeySov = new Issuer(1, "Republic of Turkey", EconomicSector.SOVEREIGN, null, "TR", false);
    Issuer mexicoCorp = new Issuer(2, "Pemex", EconomicSector.ENERGY, null, "MX", false);
    Issuer noCountryIssuer = new Issuer(3, "Supranational Bank", EconomicSector.GOVERNMENT_RELATED, null, null, false);

    // Fund 1 (exposure 1000, position currency "USD" must be ignored for funds; holdings carry currency weights):
    // Turkey: w=0.50, localWeight=0.30, knownWeight=0.45 -> local=300, hard=150, unknown=50
    // Mexico: w=0.40, localWeight=0.0, knownWeight=0.40 -> local=0, hard=400, unknown=0
    // Remainder: 0.10 -> 100
    Position fundWithCurrency = new Position(60, "EM Bond Fund", 1000.0, 1.0, PositionKind.FUND, null,
        new Composition(List.of(),
            List.of(new BondHolding(turkeySov, SectorSleeve.FIXED_INCOME, 0.50, 0.50, 0.30, 0.45),
                new BondHolding(mexicoCorp, SectorSleeve.FIXED_INCOME, 0.40, 0.40, 0.0, 0.40)),
            0.0, 1.0),
        Map.of(new WeightKey(SectorSleeve.FIXED_INCOME, EconomicSector.SOVEREIGN), Weight.of(0.50, null),
            new WeightKey(SectorSleeve.FIXED_INCOME, EconomicSector.ENERGY), Weight.of(0.40, null),
            new WeightKey(SectorSleeve.FIXED_INCOME, EconomicSector.UNCLASSIFIED), Weight.of(0.10, null)),
        null, null, AssetclassType.FIXED_INCOME, false, null, false, null, 1000.0, "USD");

    // Fund 2 (exposure 500, without currency weights -> all unknown, even though position currency is "TRY"):
    Position fundWithoutCurrency = new Position(61, "Other Bond Fund", 500.0, 1.0, PositionKind.FUND, null,
        new Composition(List.of(), List.of(new BondHolding(turkeySov, SectorSleeve.FIXED_INCOME, 1.0, 1.0)), 0.0, 1.0),
        Map.of(new WeightKey(SectorSleeve.FIXED_INCOME, EconomicSector.SOVEREIGN), Weight.of(1.0, null)), null, null,
        AssetclassType.FIXED_INCOME, false, null, false, null, 500.0, "TRY");

    // Direct bond in local currency (TRY for TR): 200 -> local=200, hard=0, unknown=0
    Position directLocal = new Position(62, "Turkey TRY Bond", 200.0, 1.0, PositionKind.DIRECT_NON_EQUITY, null, null,
        Map.of(new WeightKey(SectorSleeve.HELD, EconomicSector.SOVEREIGN), Weight.of(1.0, null)), null, "TR",
        AssetclassType.FIXED_INCOME, false, turkeySov, false, null, 200.0, "TRY");

    // Direct bond in hard currency (USD for MX): 300 -> local=0, hard=300, unknown=0
    Position directHard = new Position(63, "Pemex USD Bond", 300.0, 1.0, PositionKind.DIRECT_NON_EQUITY, null, null,
        Map.of(new WeightKey(SectorSleeve.HELD, EconomicSector.ENERGY), Weight.of(1.0, null)), null, "MX",
        AssetclassType.FIXED_INCOME, false, mexicoCorp, false, null, 300.0, "USD");

    // Direct bond without country (even with USD currency): 100 -> unknown=100
    Position directNoCountry = new Position(64, "Supra USD Bond", 100.0, 1.0, PositionKind.DIRECT_NON_EQUITY, null,
        null, Map.of(new WeightKey(SectorSleeve.HELD, EconomicSector.GOVERNMENT_RELATED), Weight.of(1.0, null)), null,
        null, AssetclassType.FIXED_INCOME, false, noCountryIssuer, false, null, 100.0, "USD");

    LookThroughDto lt = LookThroughCalculator.calculate("CHF",
        List.of(fundWithCurrency, fundWithoutCurrency, directLocal, directHard, directNoCountry), Map.of(), false,
        _ -> null, null);

    // Every BOND_ISSUER item satisfies local + hard + unknown == amount.
    for (CompanyRowDto company : lt.companies()) {
      for (var item : company.issues()) {
        if (item.rowType() == ReportRowType.BOND_ISSUER) {
          assertEquals(item.amount(),
              item.localCurrencyAmount() + item.hardCurrencyAmount() + item.unknownCurrencyAmount(), EPS);
        }
      }
    }

    // Turkey total: Fund 1 (300 local, 150 hard, 50 unknown) + Fund 2 (500 unknown) + Direct (200 local)
    var turkeyItem = lt.companies().stream().filter(c -> Integer.valueOf(1).equals(c.idBondIssuer())).findFirst()
        .orElseThrow().issues().getFirst();
    assertEquals(1200.0, turkeyItem.amount(), EPS);
    assertEquals(500.0, turkeyItem.localCurrencyAmount(), EPS);
    assertEquals(150.0, turkeyItem.hardCurrencyAmount(), EPS);
    assertEquals(550.0, turkeyItem.unknownCurrencyAmount(), EPS);

    // Verify BondStructureCalculator aggregates currency amounts onto BOND_GROUP rows and leaves closings null.
    BondStructureDto structure = BondStructureCalculator.calculate(lt,
        Map.of("TR", MarketClass.EMERGING, "MX", MarketClass.EMERGING));
    for (BondStructureRowDto row : structure.rows()) {
      if (row.rowType() == ReportRowType.BOND_GROUP) {
        assertEquals(row.amount(), row.localCurrencyAmount() + row.hardCurrencyAmount() + row.unknownCurrencyAmount(),
            EPS);
      } else {
        assertNull(row.localCurrencyAmount());
        assertNull(row.hardCurrencyAmount());
        assertNull(row.unknownCurrencyAmount());
      }
    }
    BondStructureRowDto emSov = structure.rows().stream()
        .filter(r -> r.issuerType() == BondIssuerType.SOVEREIGN && r.marketClass() == MarketClass.EMERGING).findFirst()
        .orElseThrow();
    assertEquals(500.0, emSov.localCurrencyAmount(), EPS);
    assertEquals(150.0, emSov.hardCurrencyAmount(), EPS);
    assertEquals(550.0, emSov.unknownCurrencyAmount(), EPS);

    BondStructureRowDto emCorp = structure.rows().stream()
        .filter(r -> r.issuerType() == BondIssuerType.CORPORATE && r.marketClass() == MarketClass.EMERGING).findFirst()
        .orElseThrow();
    assertEquals(0.0, emCorp.localCurrencyAmount(), EPS);
    assertEquals(700.0, emCorp.hardCurrencyAmount(), EPS);
    assertEquals(0.0, emCorp.unknownCurrencyAmount(), EPS);

    BondStructureRowDto supra = structure.rows().stream()
        .filter(r -> r.issuerType() == BondIssuerType.GOVERNMENT_RELATED && r.marketClass() == null).findFirst()
        .orElseThrow();
    assertEquals(0.0, supra.localCurrencyAmount(), EPS);
    assertEquals(0.0, supra.hardCurrencyAmount(), EPS);
    assertEquals(100.0, supra.unknownCurrencyAmount(), EPS);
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
    return result.companies().stream().filter(c -> Integer.valueOf(issue.idEquityIssue()).equals(c.idEquityIssue()))
        .findFirst().orElseThrow();
  }

  private static CompanyRowDto companyInClass(LookThroughDto result, AssetclassType assetclassType, String companyKey) {
    return result.companies().stream()
        .filter(c -> c.assetclassType() == assetclassType && companyKey.equals(c.companyKey())).findFirst()
        .orElseThrow();
  }

  private static ClosingRowDto closing(LookThroughDto result, ReportRowType type) {
    return result.closingRows().stream().filter(r -> r.rowType() == type).findFirst().orElse(null);
  }
}
