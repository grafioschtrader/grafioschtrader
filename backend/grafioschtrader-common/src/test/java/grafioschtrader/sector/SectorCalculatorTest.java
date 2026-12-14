package grafioschtrader.sector;

import static grafioschtrader.types.EconomicSector.ENERGY;
import static grafioschtrader.types.EconomicSector.HEALTH_CARE;
import static grafioschtrader.types.EconomicSector.INDUSTRIALS;
import static grafioschtrader.types.EconomicSector.NON_EQUITY;
import static grafioschtrader.types.EconomicSector.SOVEREIGN;
import static grafioschtrader.types.EconomicSector.TECHNOLOGY;
import static grafioschtrader.types.EconomicSector.UNCLASSIFIED;
import static grafioschtrader.types.SectorSleeve.CONVERTIBLE_BOND;
import static grafioschtrader.types.SectorSleeve.EQUITIES;
import static grafioschtrader.types.SectorSleeve.FIXED_INCOME;
import static grafioschtrader.types.SectorSleeve.HELD;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import grafioschtrader.connector.sector.AggregatedContent;
import grafioschtrader.connector.sector.AssetSplit;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.CompositionContent;
import grafioschtrader.connector.sector.HoldingsContent;
import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.connector.sector.RawSectorWeight;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.sector.SectorCalculation.Distribution;
import grafioschtrader.sector.SectorCalculation.Holding;
import grafioschtrader.sector.SectorCalculation.UnmappedKey;
import grafioschtrader.sector.SectorCalculation.Weight;
import grafioschtrader.sector.SectorCalculation.WeightKey;
import grafioschtrader.sector.SectorMappings.Issue;
import grafioschtrader.sector.SectorMappings.SectorKey;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.HoldingType;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorQuality;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;

/** Fixed fund compositions with independently calculated net amounts and gross coverage. */
class SectorCalculatorTest {

  private static final double EPS = 1e-12;
  private static final String DATASET = "sectorWeightings";
  private static final SectorMappings SECTORS = new SectorMappings(Map.of(),
      Map.of(new SectorKey(DATASET, "tech"), TECHNOLOGY, new SectorKey(DATASET, "energy"), ENERGY,
          new SectorKey(DATASET, "state"), SOVEREIGN, new SectorKey(DATASET, "industry"), INDUSTRIALS),
      Map.of(), false);

  @ParameterizedTest
  @DisplayName("Only the equity portion contributes to the sectors of a mixed fund")
  @CsvSource({ "60, false, 30,  0, 0.30, 0.18, 0.40, 0.12", "60, true,  30, 20, 0.30, 0.18, 0.40, 0.12",
      "60, true,  50,  0, 0.30, 0.30, 0.40, 0.00", " 0, true,  50,  0, 0.00, 0.00, 1.00, 0.00" })
  void mixedFund(double stock, boolean complete, double second, double unmapped, double technology, double energy,
      double nonEquity, double unknown) {
    List<RawSectorWeight> rows = unmapped == 0.0 ? List.of(sector("tech", 50), sector("energy", second))
        : List.of(sector("tech", 50), sector("energy", second), sector("other", unmapped));
    SectorCalculation result = sleeve(stock, 100.0 - stock, rows, complete);
    Distribution distribution = published(result, SectorQuality.PARTIAL);
    assertEquals(SectorAssignment.PROVIDER, distribution.sectorAssignment());
    assertEquals(List.of(), distribution.holdings());
    assertEquals(technology, net(distribution, EQUITIES, TECHNOLOGY), EPS);
    assertEquals(energy, net(distribution, EQUITIES, ENERGY), EPS);
    assertEquals(nonEquity, distribution.nonEquityWeight(), EPS);
    assertEquals(nonEquity, net(distribution, FIXED_INCOME, UNCLASSIFIED), EPS);
    assertEquals(unknown, net(distribution, EQUITIES, UNCLASSIFIED), EPS);
    assertEquals(nonEquity + unknown, distribution.unresolvedGrossWeight(), EPS);
    if (unmapped > 0.0) {
      assertEquals(List.of(new UnmappedKey(DATASET, "other", 0.12)), result.unmapped());
    } else {
      assertEquals(List.of(), result.unmapped());
    }
  }

  @Test
  @DisplayName("A missing stock share is insufficient, a stated zero needs no sector denominator")
  void absentOrZeroStock() {
    rejected(sleeve(null, 100, List.of(sector("tech", 100)), true), SectorOutcome.INSUFFICIENT);
    Distribution bonds = published(sleeve(0.0, 100, List.of(), true), SectorQuality.PARTIAL);
    assertEquals(Map.of(new WeightKey(FIXED_INCOME, UNCLASSIFIED), Weight.of(1.0, SectorAssignment.PROVIDER)),
        bonds.weights());
  }

  @Test
  @DisplayName("The completeness band applies independently to the split and the sector list")
  void independentBands() {
    Distribution profile = published(sleeve(60.3, 40.2, List.of(sector("tech", 100.5)), true), SectorQuality.PARTIAL);
    assertEquals(0.6, net(profile, EQUITIES, TECHNOLOGY), EPS);
    assertEquals(0.4, profile.nonEquityWeight(), EPS);
    assertEquals(1.005, profile.rawWeightSum(), EPS);
    rejected(sleeve(60.0, 30, List.of(sector("tech", 100)), true), SectorOutcome.INVALID);
    rejected(sleeve(60.0, 40, List.of(sector("tech", 98)), true), SectorOutcome.INVALID);
  }

  @ParameterizedTest
  @DisplayName("Complete lists at either band edge and at 100.5 percent are normalised exactly once")
  @ValueSource(doubles = { 99, 100.5, 101 })
  void completeHoldings(double total) {
    RawPosition equity = position("stock", total * 0.6);
    RawPosition bond = position("bond", total * 0.4);
    Issue issue = new Issue(1, "CH0012032048", null, TECHNOLOGY);
    Distribution result = published(holdings(List.of(equity, bond), Map.of(equity, issue), true), SectorQuality.VALID);
    assertEquals(total / 100.0, result.rawWeightSum(), EPS);
    assertEquals(0.6, result.holdings().getFirst().weight(), EPS);
    assertEquals(0.6, result.identifiedWeight(), EPS);
    assertEquals(0.4, result.nonEquityWeight(), EPS);
  }

  @Test
  @DisplayName("A whole-fund list in fractions counts unmapped keys when checking the band")
  void wholeFund() {
    AggregatedContent content = new AggregatedContent(List.of(sector("tech", 0.85), sector("other", 0.15)), null);
    Distribution profile = published(calculate(content, WeightUnit.FRACTION, WeightBasis.WHOLE_FUND, true, SECTORS),
        SectorQuality.VALID);
    assertEquals(0.85, net(profile, HELD, TECHNOLOGY), EPS);
    assertEquals(0.15, net(profile, HELD, UNCLASSIFIED), EPS);
    assertEquals(0.15, profile.unresolvedGrossWeight(), EPS);
  }

  @Test
  @DisplayName("Out-of-band complete lists and unexplained negative remainders yield no publication")
  void rejectsOverlap() {
    rejected(holdings(List.of(position("bond", 101.1)), Map.of(), true), SectorOutcome.INVALID);
    rejected(holdings(List.of(position("bond", 100.5)), Map.of(), false), SectorOutcome.INVALID);
    rejected(sleeve(60.0, 40, List.of(sector("tech", 110)), false), SectorOutcome.INVALID);
    AggregatedContent overlap = new AggregatedContent(List.of(sector("tech", 1.3), sector("other", -0.3)), null);
    rejected(calculate(overlap, WeightUnit.FRACTION, WeightBasis.WHOLE_FUND, true, SECTORS), SectorOutcome.INVALID);
  }

  @Test
  @DisplayName("A reported short position explains the negative residual of a complete 130/30 fund")
  void signedHoldings() {
    RawPosition known = position("stock", 130);
    RawPosition unknown = position("stock", -30);
    Issue issue = new Issue(1, "CH0012032048", null, TECHNOLOGY);
    Distribution result = published(holdings(List.of(known, unknown), Map.of(known, issue), true),
        SectorQuality.PARTIAL);
    assertEquals(SectorAssignment.CANONICAL, result.sectorAssignment());
    assertEquals(1.3, net(result, EQUITIES, TECHNOLOGY), EPS);
    assertEquals(-0.3, net(result, EQUITIES, UNCLASSIFIED), EPS);
    assertEquals(1.6, result.grossWeight(), EPS);
    assertEquals(0.1875, result.unresolvedGrossWeight() / result.grossWeight(), EPS);
  }

  @Test
  @DisplayName("Offsetting rows keep a zero net weight with positive gross weight for coverage")
  void offsettingRows() {
    RawPosition known = position("stock", 100);
    RawPosition buy = position("stock", 20);
    RawPosition sell = position("stock", -20);
    Issue named = new Issue(1, "CH0012032048", null, TECHNOLOGY);
    Issue unknown = new Issue(2, null, "XNAS:ABC", null);
    Map<RawPosition, Issue> issues = Map.of(known, named, buy, unknown, sell, unknown);
    List<RawPosition> rows = List.of(buy, known, sell);
    Distribution result = published(holdings(rows, issues, true), SectorQuality.PARTIAL);
    assertEquals(2, result.holdings().size());
    assertEquals("XNAS:ABC", result.holdings().getLast().issueKey());
    assertEquals(0.0, result.holdings().getLast().weight(), EPS);
    assertEquals(0.4, result.holdings().getLast().grossWeight(), EPS);
    Weight zeroNet = result.weights().get(new WeightKey(EQUITIES, UNCLASSIFIED));
    assertNotNull(zeroNet);
    assertEquals(0.0, zeroNet.weight(), EPS);
    assertEquals(0.4, zeroNet.grossWeight(), EPS);
    assertEquals(1.4, result.grossWeight(), EPS);
    assertEquals(0.4, result.unresolvedGrossWeight(), EPS);
    assertEquals(1.0, result.identifiedWeight(), EPS);
    assertEquals(64, result.contentHash().length());
    assertEquals(result.contentHash(), holdings(rows.reversed(), issues, true).distribution().contentHash());
    Issue changed = new Issue(1, named.isin(), null, ENERGY);
    assertNotEquals(result.contentHash(),
        holdings(rows, Map.of(known, changed, buy, unknown, sell, unknown), true).distribution().contentHash());
  }

  @Test
  @DisplayName("A mixed fund scales only the described sleeve and leaves independent totals unassigned")
  void mixedBreakdowns() {
    var split = new AssetSplit(60.0, 30.0, 10.0, null, null, null, true);
    var equities = List.of(sector("tech", 25), sector("industry", 75));
    var equityOnly = mixed(split, WeightBasis.EQUITY_SLEEVE, equities);
    assertEquals(150, net(equityOnly, EQUITIES, TECHNOLOGY) * 1000, EPS);
    assertEquals(450, net(equityOnly, EQUITIES, INDUSTRIALS) * 1000, EPS);
    assertEquals(300, net(equityOnly, FIXED_INCOME, UNCLASSIFIED) * 1000, EPS);
    assertEquals(100, net(equityOnly, HELD, NON_EQUITY) * 1000, EPS);

    var bonds = mixed(split, WeightBasis.BOND_SLEEVE, List.of(sector("tech", 20), sector("state", 80)));
    assertEquals(60, net(bonds, FIXED_INCOME, TECHNOLOGY) * 1000, EPS);
    assertEquals(240, net(bonds, FIXED_INCOME, SOVEREIGN) * 1000, EPS);
    assertEquals(600, net(bonds, EQUITIES, UNCLASSIFIED) * 1000, EPS);
    assertEquals(0.4, bonds.nonEquityWeight(), EPS);
    var independent = mixed(split, WeightBasis.WHOLE_FUND, equities);
    assertEquals(600, net(independent, EQUITIES, UNCLASSIFIED) * 1000, EPS);
    assertEquals(300, net(independent, FIXED_INCOME, UNCLASSIFIED) * 1000, EPS);
    assertEquals(100, net(independent, HELD, NON_EQUITY) * 1000, EPS);
    assertEquals(0.9, independent.unresolvedGrossWeight(), EPS);
    assertEquals(independent.weights(), mixed(split, WeightBasis.WHOLE_FUND, List.of()).weights());
  }

  @Test
  @DisplayName("An incomplete asset split distinguishes convertible debt, fund cash, preferred shares and the gap")
  void partialSplit() {
    var split = new AssetSplit(40.0, 15.0, 5.0, 8.0, 3.0, 9.0, false);
    var result = mixed(split, WeightBasis.WHOLE_FUND, List.of());
    assertEquals(0.4, net(result, EQUITIES, UNCLASSIFIED), EPS);
    assertEquals(0.15, net(result, FIXED_INCOME, UNCLASSIFIED), EPS);
    assertEquals(0.09, net(result, CONVERTIBLE_BOND, UNCLASSIFIED), EPS);
    assertEquals(0.13, net(result, HELD, NON_EQUITY), EPS);
    assertEquals(0.23, net(result, HELD, UNCLASSIFIED), EPS);
    assertEquals(0.87, result.unresolvedGrossWeight(), EPS);
    assertEquals(0, result.unidentifiedGrossWeight(), EPS);
  }

  @ParameterizedTest
  @CsvSource({ "20, 0.20, 0.10, 0, 0.10", "35, 0.30, 0, 0.05, 0.05" })
  @DisplayName("A sovereign sector uses the bond allocation first and keeps its excess in the held remainder")
  void independentSovereigns(double state, double debt, double unknownDebt, double excess, double gap) {
    var split = new AssetSplit(60.0, 30.0, null, null, null, null, false);
    var result = mixed(split, WeightBasis.WHOLE_FUND, List.of(sector("state", state), sector("tech", 100 - state)));
    assertEquals(0.6, net(result, EQUITIES, UNCLASSIFIED), EPS);
    assertEquals(debt, net(result, FIXED_INCOME, SOVEREIGN), EPS);
    assertEquals(unknownDebt, net(result, FIXED_INCOME, UNCLASSIFIED), EPS);
    assertEquals(excess, net(result, HELD, SOVEREIGN), EPS);
    assertEquals(gap, net(result, HELD, UNCLASSIFIED), EPS);
    assertEquals(1.0, result.grossWeight(), EPS);
  }

  @Test
  @DisplayName("Offsetting sovereign weights keep their gross exposure without consuming the net bond share")
  void offsettingSovereigns() {
    var split = new AssetSplit(60.0, 30.0, 10.0, null, null, null, true);
    var result = mixed(split, WeightBasis.WHOLE_FUND,
        List.of(sector("state", 20), sector("state", -20), sector("tech", 100)));
    assertEquals(new Weight(0.0, 0.4, SectorAssignment.PROVIDER),
        result.weights().get(new WeightKey(FIXED_INCOME, SOVEREIGN)));
    assertEquals(0.3, net(result, FIXED_INCOME, UNCLASSIFIED), EPS);
    assertEquals(1.4, result.grossWeight(), EPS);
  }

  private static Distribution mixed(AssetSplit split, WeightBasis basis, List<RawSectorWeight> sectors) {
    var answer = new CompositionAnswer(SectorOutcome.VALID, new AggregatedContent(sectors, split), WeightUnit.PERCENT,
        basis, true, null, null, Replication.UNKNOWN, null, null, null, 200);
    return published(SectorCalculator.calculate(answer, SECTORS, null, AssetclassType.MULTI_ASSET),
        SectorQuality.PARTIAL);
  }

  @Test
  @DisplayName("Partial debt holdings retain unmapped and offsetting weights without creating company holdings")
  void partialDebt() {
    var rows = List.of(new RawPosition(null, null, null, null, null, "debt", "Technology", 20),
        new RawPosition(null, null, null, null, null, "debt", "Technology", -20),
        new RawPosition(null, null, null, null, null, "debt", "Corporate", 10),
        new RawPosition(null, null, null, null, null, "convertible", "Technology", 50), position("other", 10),
        position("stock", 5));
    var mappings = new SectorMappings(
        Map.of("debt", HoldingType.BOND, "convertible", HoldingType.CONVERTIBLE_BOND, "stock", HoldingType.EQUITY),
        Map.of(new SectorKey("bondSector", "Technology"), TECHNOLOGY, new SectorKey("sector", "Technology"), ENERGY),
        Map.of(), false);
    var calculation = calculate(new HoldingsContent(rows), WeightUnit.PERCENT, WeightBasis.WHOLE_FUND, false, mappings);
    var result = published(calculation, SectorQuality.PARTIAL);
    assertEquals(List.of(), result.holdings());
    assertEquals(List.of(), result.bondHoldings());
    assertEquals(new Weight(0, 0.4, SectorAssignment.PROVIDER),
        result.weights().get(new WeightKey(FIXED_INCOME, TECHNOLOGY)));
    assertEquals(0.5, net(result, CONVERTIBLE_BOND, TECHNOLOGY), EPS);
    assertEquals(0.1, net(result, FIXED_INCOME, UNCLASSIFIED), EPS);
    assertEquals(0.35, net(result, HELD, UNCLASSIFIED), EPS);
    assertEquals(0.05, result.unidentifiedGrossWeight(), EPS);
    assertEquals(0.50, result.unresolvedGrossWeight(), EPS);
    assertEquals(1.4, result.grossWeight(), EPS);
    assertEquals(List.of(new UnmappedKey("bondSector", "Corporate", 0.1), new UnmappedKey("assetClass", "other", 0.1)),
        calculation.unmapped());
  }

  @Test
  @DisplayName("Issuer netting preserves signed sleeves, gross coverage and the sector of each source row")
  void bondIssuers() {
    var rows = new HoldingsContent(
        List.of(new RawPosition("US037833AK68", null, null, "Apple", "United States", "debt", "Tech", 45),
            new RawPosition("US037833AL42", null, null, "Apple Inc", "Ireland", "debt", "Energy", -15),
            new RawPosition("US037833BA77", null, null, null, null, "convertible", "Tech", 10),
            new RawPosition(null, null, null, "  Swiss  Co 2.5% 2035", "Suisse", "debt", "Energy", 25),
            new RawPosition(null, null, null, "SWISS CO 2030", null, "debt", "Energy", 15),
            new RawPosition(null, null, null, null, null, "debt", "Tech", 20)));
    var types = Map.of("debt", HoldingType.BOND, "convertible", HoldingType.CONVERTIBLE_BOND);
    var sectors = Map.of(new SectorKey("bondSector", "Tech"), TECHNOLOGY, new SectorKey("bondSector", "Energy"),
        ENERGY);
    var mappings = new SectorMappings(types, sectors, Map.of(), false, Map.of("Suisse", "CH"), 3);
    Distribution fund = published(calculate(rows, WeightUnit.PERCENT, WeightBasis.WHOLE_FUND, true, mappings),
        SectorQuality.VALID);
    assertEquals(3, fund.bondHoldings().size());
    var apple = fund.bondHoldings().getFirst();
    assertEquals("C:037833", apple.issuerKey());
    assertEquals("C:13509P", CompanyKeys.bondIssuerKey("CA13509PKM46", null));
    assertEquals(CompanyKeys.cusipIssuer("US0378331005"), CompanyKeys.bondCompanyKey(apple.issuerKey()));
    assertEquals(FIXED_INCOME, apple.sleeve());
    assertEquals(0.30, apple.weight(), EPS);
    assertEquals(0.60, apple.grossWeight(), EPS);
    assertEquals("Apple", apple.name());
    assertEquals("US", apple.countryCode());
    assertEquals(TECHNOLOGY, apple.sector());
    var convertible = fund.bondHoldings().get(1);
    assertEquals(apple.issuerKey(), convertible.issuerKey());
    assertEquals(CONVERTIBLE_BOND, convertible.sleeve());
    assertEquals(0.10, convertible.weight(), EPS);
    var swiss = fund.bondHoldings().getLast();
    assertEquals("N:SWISS CO", swiss.issuerKey());
    assertEquals("CH", swiss.countryCode());
    assertEquals(0.40, swiss.weight(), EPS);
    assertEquals(0.65, net(fund, FIXED_INCOME, TECHNOLOGY), EPS);
    assertEquals(0.25, net(fund, FIXED_INCOME, ENERGY), EPS);
    assertEquals(0.10, net(fund, CONVERTIBLE_BOND, TECHNOLOGY), EPS);

    var limited = new SectorMappings(types, sectors, Map.of(), false, Map.of(), 1);
    var capped = calculate(rows, WeightUnit.PERCENT, WeightBasis.WHOLE_FUND, true, limited).distribution();
    assertEquals(List.of(apple, convertible), capped.bondHoldings());
    assertEquals(fund.weights(), capped.weights());
    assertNotEquals(fund.contentHash(), capped.contentHash());
    var privateFile = new SectorMappings(types, sectors, Map.of(), true);
    var hidden = calculate(rows, WeightUnit.PERCENT, WeightBasis.WHOLE_FUND, true, privateFile).distribution();
    assertEquals(List.of(), hidden.bondHoldings());
    assertEquals(fund.weights(), hidden.weights());
  }

  @Test
  @DisplayName("Manual bond ETF, direct bond and multi-asset distributions compute equity and non-equity weights from sleeves")
  void manualBondAndSleeveWeights() {
    Distribution bondEtf = SectorCalculator.manual(Map.of(new WeightKey(HELD, TECHNOLOGY), 0.4,
        new WeightKey(HELD, SOVEREIGN), 0.4, new WeightKey(HELD, UNCLASSIFIED), 0.2), AssetclassType.FIXED_INCOME);
    assertNotNull(bondEtf);
    assertEquals(0.0, bondEtf.equityWeight(), EPS);
    assertEquals(1.0, bondEtf.nonEquityWeight(), EPS);
    assertEquals(0.2, bondEtf.unresolvedGrossWeight(), EPS);

    Distribution directCorporate = SectorCalculator.manual(Map.of(new WeightKey(HELD, TECHNOLOGY), 1.0),
        AssetclassType.FIXED_INCOME);
    assertEquals(0.0, directCorporate.equityWeight(), EPS);
    assertEquals(1.0, directCorporate.nonEquityWeight(), EPS);

    Distribution directConvertible = SectorCalculator.manual(Map.of(new WeightKey(HELD, TECHNOLOGY), 1.0),
        AssetclassType.CONVERTIBLE_BOND);
    assertEquals(0.0, directConvertible.equityWeight(), EPS);
    assertEquals(1.0, directConvertible.nonEquityWeight(), EPS);

    Distribution multiAssetUnsplit = SectorCalculator.manual(Map.of(new WeightKey(HELD, TECHNOLOGY), 0.6,
        new WeightKey(HELD, SOVEREIGN), 0.3, new WeightKey(HELD, NON_EQUITY), 0.1), AssetclassType.MULTI_ASSET);
    assertEquals(0.0, multiAssetUnsplit.equityWeight(), EPS);
    assertEquals(0.4, multiAssetUnsplit.nonEquityWeight(), EPS);

    Distribution multiAssetSleeves = SectorCalculator.manual(
        Map.of(new WeightKey(EQUITIES, TECHNOLOGY), 0.5, new WeightKey(FIXED_INCOME, TECHNOLOGY), 0.3,
            new WeightKey(CONVERTIBLE_BOND, ENERGY), 0.1, new WeightKey(HELD, NON_EQUITY), 0.1),
        AssetclassType.MULTI_ASSET);
    assertEquals(0.5, multiAssetSleeves.equityWeight(), EPS);
    assertEquals(0.5, multiAssetSleeves.nonEquityWeight(), EPS);
    assertEquals(0.5, net(multiAssetSleeves, EQUITIES, TECHNOLOGY), EPS);
    assertEquals(0.3, net(multiAssetSleeves, FIXED_INCOME, TECHNOLOGY), EPS);
  }

  @Test
  @DisplayName("Recalculate keeps bond sleeves, preserves zero-net gross weights and counts no gross weight twice")
  void recalculatePreservesBondSleeves() {
    var profile = new SecuritySectorProfile();
    profile.setCompositionKind(CompositionKind.HOLDINGS);
    profile.setSectorAssignment(SectorAssignment.CANONICAL);
    profile.setRawWeightSum(1.0);
    profile.setGrossWeight(1.1);
    profile.setUnidentifiedGrossWeight(0.1);

    Map<WeightKey, Weight> published = Map.of(new WeightKey(EQUITIES, TECHNOLOGY),
        new Weight(0.5, 0.5, SectorAssignment.CANONICAL), new WeightKey(EQUITIES, UNCLASSIFIED),
        new Weight(0.0, 0.1, SectorAssignment.CANONICAL), new WeightKey(FIXED_INCOME, TECHNOLOGY),
        new Weight(0.2, 0.2, SectorAssignment.PROVIDER), new WeightKey(FIXED_INCOME, UNCLASSIFIED),
        new Weight(0.1, 0.1, SectorAssignment.PROVIDER), new WeightKey(HELD, NON_EQUITY),
        new Weight(0.1, 0.1, SectorAssignment.CANONICAL), new WeightKey(HELD, UNCLASSIFIED),
        new Weight(0.1, 0.1, SectorAssignment.CANONICAL));
    List<Holding> held = List.of(new Holding(1, "CH0012032048", 0.5, 0.5, null, null));

    Distribution updated = SectorCalculator.recalculate(profile, published, held, List.of(), Map.of(1, HEALTH_CARE),
        AssetclassType.MULTI_ASSET);
    assertEquals(0.5, net(updated, EQUITIES, HEALTH_CARE), EPS);
    assertEquals(0.0, net(updated, EQUITIES, TECHNOLOGY), EPS);
    assertEquals(0.2, net(updated, FIXED_INCOME, TECHNOLOGY), EPS);
    assertEquals(SectorAssignment.PROVIDER,
        updated.weights().get(new WeightKey(FIXED_INCOME, TECHNOLOGY)).sectorAssignment());
    assertEquals(0.1, net(updated, FIXED_INCOME, UNCLASSIFIED), EPS);
    assertEquals(0.1, net(updated, HELD, UNCLASSIFIED), EPS);
    Weight eqUnknown = updated.weights().get(new WeightKey(EQUITIES, UNCLASSIFIED));
    assertNotNull(eqUnknown);
    assertEquals(0.0, eqUnknown.weight(), EPS);
    assertEquals(0.1, eqUnknown.grossWeight(), EPS);
    assertEquals(0.3, updated.unresolvedGrossWeight(), EPS);
    assertEquals(0.5, updated.equityWeight(), EPS);
    assertEquals(0.4, updated.nonEquityWeight(), EPS);
    assertNotEquals(SectorContentHash.calculate(held, published), updated.contentHash());
  }

  private static double net(Distribution distribution, SectorSleeve sleeve, EconomicSector sector) {
    Weight weight = distribution.weights().get(new WeightKey(sleeve, sector));
    return weight == null ? 0.0 : weight.weight();
  }

  private static RawPosition position(String type, double weight) {
    return new RawPosition(null, null, null, null, null, type, null, weight);
  }

  private static RawSectorWeight sector(String key, double weight) {
    return new RawSectorWeight(DATASET, key, weight);
  }

  private static SectorCalculation holdings(List<RawPosition> rows, Map<RawPosition, Issue> issues, boolean complete) {
    SectorMappings mappings = new SectorMappings(Map.of("stock", HoldingType.EQUITY, "bond", HoldingType.NON_EQUITY),
        Map.of(), issues, false);
    return calculate(new HoldingsContent(rows), WeightUnit.PERCENT, WeightBasis.WHOLE_FUND, complete, mappings);
  }

  private static SectorCalculation sleeve(Double stock, double bond, List<RawSectorWeight> rows, boolean complete) {
    AssetSplit split = new AssetSplit(stock, bond, null, null, null, null, true);
    return calculate(new AggregatedContent(rows, split), WeightUnit.PERCENT, WeightBasis.EQUITY_SLEEVE, complete,
        SECTORS);
  }

  private static SectorCalculation calculate(CompositionContent content, WeightUnit unit, WeightBasis basis,
      boolean complete, SectorMappings mappings) {
    CompositionAnswer answer = new CompositionAnswer(SectorOutcome.VALID, content, unit, basis, complete, null, null,
        Replication.UNKNOWN, null, null, null, 0);
    return SectorCalculator.calculate(answer, mappings, null);
  }

  private static Distribution published(SectorCalculation result, SectorQuality quality) {
    assertEquals(quality == SectorQuality.VALID ? SectorOutcome.VALID : SectorOutcome.PARTIAL, result.outcome());
    Distribution distribution = result.distribution();
    assertNotNull(distribution);
    assertEquals(quality, distribution.quality());
    assertEquals(1.0, distribution.weights().values().stream().mapToDouble(Weight::weight).sum(), EPS);
    return distribution;
  }

  private static void rejected(SectorCalculation result, SectorOutcome expected) {
    assertEquals(expected, result.outcome());
    assertNull(result.distribution());
  }
}
