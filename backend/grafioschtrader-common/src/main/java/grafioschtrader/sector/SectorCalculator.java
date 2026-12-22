package grafioschtrader.sector;

import static grafioschtrader.types.EconomicSector.NON_EQUITY;
import static grafioschtrader.types.EconomicSector.SOVEREIGN;
import static grafioschtrader.types.EconomicSector.UNCLASSIFIED;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.DoubleStream;
import java.util.stream.Stream;

import grafioschtrader.connector.sector.AggregatedContent;
import grafioschtrader.connector.sector.AssetSplit;
import grafioschtrader.connector.sector.CommodityContent;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.connector.sector.HoldingsContent;
import grafioschtrader.connector.sector.PeerContent;
import grafioschtrader.connector.sector.PeerContent.Position;
import grafioschtrader.connector.sector.PeerContent.SleeveWeight;
import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.connector.sector.RawSectorWeight;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.sector.SectorCalculation.BondHolding;
import grafioschtrader.sector.SectorCalculation.Distribution;
import grafioschtrader.sector.SectorCalculation.Holding;
import grafioschtrader.sector.SectorCalculation.UnmappedKey;
import grafioschtrader.sector.SectorCalculation.UnresolvedPosition;
import grafioschtrader.sector.SectorCalculation.Weight;
import grafioschtrader.sector.SectorCalculation.WeightKey;
import grafioschtrader.sector.SectorMappings.Issue;
import grafioschtrader.sector.SectorMappings.SectorKey;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.HoldingType;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorQuality;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;

/**
 * Turns one connector answer into the sector distribution of the whole fund. Each calculation owns its accumulators.
 * Conversion, completeness checks and balancing are the same for provider and local files.
 */
public final class SectorCalculator {

  private static final Set<String> NON_COUNTRIES = Set.of("Supranational", "European Union");
  private static final double MAX_UNRESOLVED_SHARE = 0.15;
  private static final double BALANCE_TOLERANCE = 1e-9;
  /** Above the tolerance for the composition of a peer, so that its rounding never becomes an unknown position. */
  private static final double ROUNDING_REMAINDER = 1e-8;

  private final CompositionAnswer answer;
  private final SectorMappings mappings;
  private final AssetclassType assetclassType;
  private final Map<WeightKey, Weight> weights = new TreeMap<>();
  private final List<UnmappedKey> unmapped = new ArrayList<>();
  private final List<UnresolvedPosition> unresolved = new ArrayList<>();
  private final BondHoldings bonds = new BondHoldings();
  private double unidentifiedGross;

  private SectorCalculator(CompositionAnswer answer, SectorMappings mappings, AssetclassType assetclassType) {
    this.answer = answer;
    this.mappings = mappings;
    this.assetclassType = assetclassType;
  }

  /**
   * Assesses a candidate for an equity instrument without consulting the clock, database or network.
   *
   * @param answer     response of a single dataset in its original unit
   * @param mappings   mappings and resolved issues of the same source
   * @param oldestAsOf earliest acceptable effective date, inclusive, or null to omit the age check
   * @return the distribution and diagnostics, or a rejection without any publishable rows
   */
  public static SectorCalculation calculate(CompositionAnswer answer, SectorMappings mappings, LocalDate oldestAsOf) {
    return calculate(answer, mappings, oldestAsOf, AssetclassType.EQUITIES);
  }

  /**
   * Assesses a candidate without consulting the clock, database or network. A failed request keeps its original
   * outcome. For a usable response the coverage of the calculated weights determines the outcome.
   *
   * @param answer         response of a single dataset in its original unit
   * @param mappings       mappings and resolved issues of the same source
   * @param oldestAsOf     earliest acceptable effective date, inclusive, or null to omit the age check
   * @param assetclassType asset class of the held security, used to resolve {@link SectorSleeve#HELD}
   * @return the distribution and diagnostics, or a rejection without any publishable rows
   */
  public static SectorCalculation calculate(CompositionAnswer answer, SectorMappings mappings, LocalDate oldestAsOf,
      AssetclassType assetclassType) {
    SectorCalculator calculator = new SectorCalculator(answer, mappings, assetclassType);
    if (answer.outcome() != SectorOutcome.VALID && answer.outcome() != SectorOutcome.PARTIAL) {
      return calculator.reject(answer.outcome());
    }
    if (answer.content() == null || answer.unit() == null || answer.basis() == null) {
      return calculator.reject(SectorOutcome.STRUCTURE_CHANGED);
    }
    if (oldestAsOf != null && answer.asOfDate() != null && answer.asOfDate().isBefore(oldestAsOf)) {
      return calculator.reject(SectorOutcome.STALE);
    }
    return switch (answer.content()) {
    case HoldingsContent holdings -> calculator.holdings(holdings);
    case AggregatedContent aggregated -> calculator.aggregated(aggregated);
    case CommodityContent _, PeerContent _ -> calculator.reject(SectorOutcome.STRUCTURE_CHANGED);
    };
  }

  private SectorCalculation reject(SectorOutcome outcome) {
    return new SectorCalculation(outcome, null, unmapped, unresolved);
  }

  /**
   * Evaluate the band on the full list before looking up any key. Keep its original sum for diagnostics. A partial list
   * contributes its gap to the unknown weight and is never scaled.
   */
  private record WeightList(double[] fractions, double rawSum, boolean complete) {

    static WeightList of(DoubleStream values, WeightUnit unit, boolean complete) {
      double[] fractions = values.map(unit::toFraction).toArray();
      return new WeightList(fractions, Arrays.stream(fractions).sum(), complete);
    }

    SectorOutcome rejection() {
      if (!Double.isFinite(rawSum)) {
        return SectorOutcome.STRUCTURE_CHANGED;
      }
      // The conversion of individually supplied percentages can move an exact boundary by one double step.
      if (complete ? rawSum < Math.nextDown(0.99) || rawSum > Math.nextUp(1.01) : rawSum > 1.0 + BALANCE_TOLERANCE) {
        return SectorOutcome.INVALID;
      }
      return null;
    }

    double weight(int index) {
      return complete ? fractions[index] / rawSum : fractions[index];
    }

    double gap() {
      return complete ? 0.0 : 1.0 - rawSum;
    }
  }

  private SectorCalculation holdings(HoldingsContent content) {
    if (answer.basis() != WeightBasis.WHOLE_FUND) {
      return reject(SectorOutcome.STRUCTURE_CHANGED);
    }
    // Even the order of additions must be reproducible when a provider reorders the rows of the same file.
    List<RawPosition> rows = content.positions().stream().sorted(Comparator.comparingDouble(RawPosition::weight))
        .toList();
    WeightList list = WeightList.of(rows.stream().mapToDouble(RawPosition::weight), answer.unit(), answer.complete());
    if (list.rejection() != null) {
      return reject(list.rejection());
    }
    Map<String, IssueHolding> byIssue = new TreeMap<>();
    double gross = Math.abs(list.gap());
    add(SectorSleeve.HELD, UNCLASSIFIED, list.gap(), Math.abs(list.gap()), SectorAssignment.CANONICAL);
    for (int i = 0; i < rows.size(); i++) {
      RawPosition row = rows.get(i);
      double weight = list.weight(i);
      gross += Math.abs(weight);
      HoldingType type = holdingType(row, weight);
      if (type == HoldingType.BOND || type == HoldingType.CONVERTIBLE_BOND) {
        EconomicSector sector = mappedSector(type.sectorDataset(), row.sectorKey(), weight);
        SectorSleeve sleeve = type == HoldingType.BOND ? SectorSleeve.FIXED_INCOME : SectorSleeve.CONVERTIBLE_BOND;
        provider(sleeve, sector == null || sector == NON_EQUITY ? UNCLASSIFIED : sector, weight);
        if (!mappings.privateFile()) {
          bonds.collect(row, sleeve, sector, weight, bondCountry(row.country(), weight));
        }
        continue;
      }
      if (type == HoldingType.NON_EQUITY) {
        add(SectorSleeve.HELD, NON_EQUITY, weight, Math.abs(weight), SectorAssignment.CANONICAL);
        continue;
      }
      if (type == HoldingType.EQUITY) {
        if (!collectEquity(row, weight, byIssue)) {
          add(SectorSleeve.EQUITIES, UNCLASSIFIED, weight, Math.abs(weight), SectorAssignment.CANONICAL);
          unidentifiedGross += Math.abs(weight);
        }
        continue;
      }
      add(SectorSleeve.HELD, UNCLASSIFIED, weight, Math.abs(weight), SectorAssignment.CANONICAL);
    }
    List<Holding> holdings = new ArrayList<>(byIssue.size());
    for (IssueHolding holding : byIssue.values()) {
      add(SectorSleeve.EQUITIES, holding.sector(), holding.weight, holding.grossWeight, SectorAssignment.CANONICAL);
      holdings.add(holding.toHolding());
    }
    return finish(CompositionKind.HOLDINGS, list.rawSum(), gross, holdings);
  }

  /** Diagnose each source row before issuer grouping and the per-fund limit discard individual spellings. */
  private String bondCountry(String country, double weight) {
    if (country == null || country.chars().noneMatch(Character::isLetter)) {
      return null;
    }
    String key = country.strip();
    String code = EquityIdentifiers.countryCode(key);
    if (code == null) {
      code = mappings.countries().get(key);
      if (code == null && !NON_COUNTRIES.contains(key)) {
        unmapped.add(new UnmappedKey(SectorMappings.COUNTRY, key, weight));
      }
    }
    return code;
  }

  private HoldingType holdingType(RawPosition row, double weight) {
    if (row.assetClassKey() == null) {
      // Eulerpool can omit the asset type. Only an independent equity match establishes the type in this case.
      Issue issue = mappings.issues().get(row);
      return issue != null && issue.isin() != null ? HoldingType.EQUITY : null;
    }
    HoldingType type = mappings.assetClasses().get(row.assetClassKey());
    if (type == null) {
      unmapped.add(new UnmappedKey("assetClass", row.assetClassKey(), weight));
    }
    return type;
  }

  private boolean collectEquity(RawPosition row, double weight, Map<String, IssueHolding> byIssue) {
    EconomicSector supplied = mappedSector("sector", row.sectorKey(), weight);
    Issue issue = mappings.issues().get(row);
    if (issue == null) {
      unresolved.add(new UnresolvedPosition(row.exchange(), row.ticker(), weight));
      return false;
    }
    IssueHolding holding = byIssue.computeIfAbsent(issue.key(), _ -> new IssueHolding(issue));
    holding.weight += weight;
    holding.grossWeight += Math.abs(weight);
    if (mappings.privateFile()) {
      holding.includeFileDetails(row.name(), supplied);
    }
    return true;
  }

  /**
   * Turns the composition of a GTNet peer into a local distribution. The weights already refer to the whole fund. The
   * equities get the sectors of the local issues, never those of the peer.
   *
   * @param content        validated composition
   * @param issues         local issues of the positions that could be resolved
   * @param assetclassType asset class of the held security, used to resolve {@link SectorSleeve#HELD}
   * @return the distribution, with a position for every identified issue
   */
  public static SectorCalculation peer(PeerContent content, Map<Position, Issue> issues,
      AssetclassType assetclassType) {
    boolean positions = content.kind() == CompositionKind.HOLDINGS;
    Map<WeightKey, Weight> weights = new TreeMap<>();
    for (SleeveWeight row : content.weights()) {
      boolean debt = row.sleeve() == SectorSleeve.FIXED_INCOME || row.sleeve() == SectorSleeve.CONVERTIBLE_BOND;
      // The same assignment a local file gets, because it is part of the content hash.
      mergeWeight(weights, new WeightKey(row.sleeve(), row.sector()), row.weight(), row.grossWeight(),
          positions && !debt ? SectorAssignment.CANONICAL : SectorAssignment.PROVIDER);
    }
    List<UnresolvedPosition> unresolved = new ArrayList<>();
    List<Holding> holdings = List.of();
    double unidentifiedGross = 0.0;
    if (positions) {
      unidentifiedGross = content.unidentifiedGrossWeight();
      for (Position row : content.positions()) {
        if (!issues.containsKey(row)) {
          unidentifiedGross += row.grossWeight();
          unresolved.add(unresolved(row));
        }
      }
      holdings = peerHoldings(content.positions(), issues);
      Map<Integer, EconomicSector> sectors = new HashMap<>();
      issues.values().stream().filter(issue -> issue.sector() != null)
          .forEach(issue -> sectors.put(issue.idEquityIssue(), issue.sector()));
      unidentifiedGross = addEquities(weights, holdings, sectors, unidentifiedGross);
    }
    if (!balance(weights)) {
      return new SectorCalculation(SectorOutcome.INVALID, null, List.of(), unresolved);
    }
    Distribution distribution = peerDistribution(content, weights, holdings, unidentifiedGross, assetclassType);
    return new SectorCalculation(
        distribution.quality() == SectorQuality.VALID ? SectorOutcome.VALID : SectorOutcome.PARTIAL, distribution,
        List.of(), unresolved);
  }

  /** The issuers carry their key only, so that the publication changes no name, sector or country known here. */
  private static Distribution peerDistribution(PeerContent content, Map<WeightKey, Weight> weights,
      List<Holding> holdings, double unidentifiedGross, AssetclassType assetclassType) {
    double unknown = unresolvedGross(weights);
    SleeveTotals totals = sleeveTotals(weights, assetclassType);
    List<BondHolding> bondHoldings = content.bonds().stream().map(row -> new BondHolding(null, row.issuerKey(),
        row.sleeve(), row.weight(), row.grossWeight(), null, null, null, row.localWeight(), row.knownWeight()))
        .toList();
    return new Distribution(content.kind(),
        assignment(content.kind() == CompositionKind.HOLDINGS, holdings, weights),
        quality(content.grossWeight(), unknown), content.rawWeightSum(), content.grossWeight(), totals.equityWeight(),
        totals.nonEquityWeight(), unknown, unidentifiedGross, holdings, bondHoldings, weights);
  }

  private static SectorAssignment assignment(boolean positions, List<Holding> holdings,
      Map<WeightKey, Weight> weights) {
    boolean hasProviderWeights = weights.values().stream()
        .anyMatch(weight -> weight.sectorAssignment() == SectorAssignment.PROVIDER);
    return positions && (!holdings.isEmpty() || !hasProviderWeights) ? SectorAssignment.CANONICAL
        : SectorAssignment.PROVIDER;
  }

  private static UnresolvedPosition unresolved(Position row) {
    return row.listing() == null ? new UnresolvedPosition(null, row.isin(), row.weight())
        : new UnresolvedPosition(row.listing().mic(), row.listing().symbol(), row.weight());
  }

  /** Two identifiers of the peer can name the same local issue. */
  private static List<Holding> peerHoldings(List<Position> positions, Map<Position, Issue> issues) {
    Map<String, Holding> byIssue = new TreeMap<>();
    for (Position row : positions) {
      Issue issue = issues.get(row);
      if (issue != null) {
        byIssue.merge(issue.key(),
            new Holding(issue.idEquityIssue(), issue.key(), row.weight(), row.grossWeight(), null, null),
            (a, b) -> new Holding(a.idEquityIssue(), a.issueKey(), a.weight() + b.weight(),
                a.grossWeight() + b.grossWeight(), null, null));
      }
    }
    return List.copyOf(byIssue.values());
  }

  /** Every issue has a single fallback sector, including after the file has been replaced by its stored rows. */
  private static final class IssueHolding {
    private final Issue issue;
    private double weight;
    private double grossWeight;
    private String fileName;
    private EconomicSector fileSector;

    private IssueHolding(Issue issue) {
      this.issue = issue;
    }

    private void includeFileDetails(String name, EconomicSector sector) {
      if (name != null && (fileName == null || name.compareTo(fileName) < 0)) {
        fileName = name;
      }
      if (sector != null) {
        fileSector = fileSector == null || fileSector == sector ? sector : UNCLASSIFIED;
      }
    }

    private EconomicSector sector() {
      if (issue.sector() != null) {
        return issue.sector();
      }
      return fileSector == null ? UNCLASSIFIED : fileSector;
    }

    private Holding toHolding() {
      return new Holding(issue.idEquityIssue(), issue.key(), weight, grossWeight, fileName, fileSector);
    }
  }

  private EconomicSector mappedSector(String dataset, String key, double weight) {
    if (key == null) {
      return null;
    }
    EconomicSector sector = mappings.sectors().get(new SectorKey(dataset, key));
    if (sector == null) {
      unmapped.add(new UnmappedKey(dataset, key, weight));
    }
    return sector;
  }

  private void add(SectorSleeve sleeve, EconomicSector sector, double weight, double grossWeight,
      SectorAssignment assignment) {
    mergeWeight(weights, new WeightKey(sleeve, sector), weight, grossWeight, assignment);
  }

  private static void mergeWeight(Map<WeightKey, Weight> target, WeightKey key, double weight, double grossWeight,
      SectorAssignment assignment) {
    if (weight != 0.0 || grossWeight != 0.0) {
      target.merge(key, new Weight(weight, grossWeight, assignment),
          (a, b) -> new Weight(a.weight() + b.weight(), a.grossWeight() + b.grossWeight(), a.sectorAssignment()));
    }
  }

  private SectorCalculation aggregated(AggregatedContent content) {
    AssetSplit split = content.assetSplit();
    WeightBasis basis = answer.basis();
    if (basis == WeightBasis.EQUITY_SLEEVE && (split == null || split.stock() == null)
        || basis == WeightBasis.BOND_SLEEVE && (split == null || split.bond() == null)) {
      return reject(SectorOutcome.INSUFFICIENT);
    }
    List<RawSectorWeight> rows = content.sectors().stream().sorted(Comparator.comparingDouble(RawSectorWeight::weight))
        .toList();
    WeightList sectors = WeightList.of(rows.stream().mapToDouble(RawSectorWeight::weight), answer.unit(),
        answer.complete());
    WeightList assets = null;
    if (split != null) {
      DoubleStream parts = Stream
          .of(split.stock(), split.bond(), split.cash(), split.other(), split.preferred(), split.convertible())
          .mapToDouble(part -> part == null ? 0.0 : part);
      assets = WeightList.of(parts, answer.unit(), split.complete());
      if (assets.rejection() != null) {
        return reject(assets.rejection());
      }
    }
    double share = switch (basis) {
    case EQUITY_SLEEVE -> assets.weight(0);
    case BOND_SLEEVE -> assets.weight(1);
    case WHOLE_FUND -> 1.0;
    };
    // A zero stock allocation makes even a complete Yahoo sector list irrelevant. A split can also stand alone.
    boolean splitOnly = assets != null && (rows.isEmpty() || share == 0.0);
    if (!Double.isFinite(sectors.rawSum())) {
      return reject(SectorOutcome.STRUCTURE_CHANGED);
    }
    if (!splitOnly && sectors.rejection() != null) {
      return reject(sectors.rejection());
    }
    if (assets != null
        && (splitOnly || basis != WeightBasis.WHOLE_FUND || assetclassType == AssetclassType.MULTI_ASSET)) {
      allocateAssets(assets, splitOnly ? WeightBasis.WHOLE_FUND : basis);
    }
    if (!splitOnly) {
      allocateSectors(rows, sectors, share, split != null && assetclassType == AssetclassType.MULTI_ASSET);
    }
    double gross = weights.values().stream().mapToDouble(Weight::grossWeight).sum();
    return finish(CompositionKind.AGGREGATED, sectors.rawSum(), gross, List.of());
  }

  /** Reserve the sleeve described by the sector table. The other parts are fractions of the whole fund already. */
  private void allocateAssets(WeightList assets, WeightBasis described) {
    if (described != WeightBasis.EQUITY_SLEEVE) {
      provider(SectorSleeve.EQUITIES, UNCLASSIFIED, assets.weight(0));
    }
    if (described != WeightBasis.BOND_SLEEVE) {
      provider(SectorSleeve.FIXED_INCOME, UNCLASSIFIED, assets.weight(1));
    }
    provider(SectorSleeve.HELD, NON_EQUITY, assets.weight(2));
    provider(SectorSleeve.HELD, NON_EQUITY, assets.weight(3));
    provider(SectorSleeve.HELD, UNCLASSIFIED, assets.weight(4));
    provider(SectorSleeve.CONVERTIBLE_BOND, UNCLASSIFIED, assets.weight(5));
    provider(SectorSleeve.HELD, UNCLASSIFIED, assets.gap());
  }

  private void allocateSectors(List<RawSectorWeight> rows, WeightList sectors, double share, boolean mixedSplit) {
    SectorSleeve sleeve = switch (answer.basis()) {
    case EQUITY_SLEEVE -> SectorSleeve.EQUITIES;
    case BOND_SLEEVE -> SectorSleeve.FIXED_INCOME;
    case WHOLE_FUND -> SectorSleeve.HELD;
    };
    boolean independent = mixedSplit && sleeve == SectorSleeve.HELD;
    if (!independent) {
      provider(sleeve, UNCLASSIFIED, share * sectors.gap());
    }
    double sovereign = 0.0;
    double sovereignGross = 0.0;
    for (int i = 0; i < rows.size(); i++) {
      RawSectorWeight row = rows.get(i);
      double weight = share * sectors.weight(i);
      EconomicSector sector = mappedSector(row.dataset(), row.providerKey(), weight);
      if (!independent) {
        provider(sleeve, sector == null ? UNCLASSIFIED : sector, weight);
      } else if (sector == SOVEREIGN) {
        sovereign += weight;
        sovereignGross += Math.abs(weight);
      }
    }
    if (sovereignGross > 0.0) {
      allocateSovereign(sovereign, sovereignGross);
    }
  }

  /**
   * Independent sector totals cannot be spread over the classes. Only sovereign debt identifies a class. Consume the
   * bond share first, then use the held remainder for any excess before touching other sleeves.
   */
  private void allocateSovereign(double sovereign, double gross) {
    boolean hasDebt = weights.containsKey(new WeightKey(SectorSleeve.FIXED_INCOME, UNCLASSIFIED));
    double debt = takeShare(SectorSleeve.FIXED_INCOME, UNCLASSIFIED, sovereign);
    double excess = sovereign - debt;
    // Offsetting rows increase gross exposure without using any more of the net asset split.
    double offset = Math.max(0.0, gross - Math.abs(sovereign));
    add(SectorSleeve.FIXED_INCOME, SOVEREIGN, debt, Math.abs(debt) + (hasDebt ? offset : 0), SectorAssignment.PROVIDER);
    add(SectorSleeve.HELD, SOVEREIGN, excess, Math.abs(excess) + (hasDebt ? 0 : offset), SectorAssignment.PROVIDER);
    excess -= takeShare(SectorSleeve.HELD, UNCLASSIFIED, excess);
    excess -= takeShare(SectorSleeve.HELD, NON_EQUITY, excess);
    excess -= takeShare(SectorSleeve.EQUITIES, UNCLASSIFIED, excess);
    excess -= takeShare(SectorSleeve.CONVERTIBLE_BOND, UNCLASSIFIED, excess);
    // A signed excess without a matching part of the same sign leaves its counterweight in the held remainder.
    provider(SectorSleeve.HELD, UNCLASSIFIED, -excess);
  }

  private double takeShare(SectorSleeve sleeve, EconomicSector sector, double requested) {
    WeightKey key = new WeightKey(sleeve, sector);
    Weight part = weights.get(key);
    if (part == null || requested == 0.0 || Math.signum(part.weight()) != Math.signum(requested)) {
      return 0.0;
    }
    double amount = Math.copySign(Math.min(Math.abs(requested), Math.abs(part.weight())), requested);
    double remaining = part.weight() - amount;
    weights.put(key, new Weight(remaining, Math.max(Math.abs(remaining), part.grossWeight() - Math.abs(amount)),
        part.sectorAssignment()));
    return amount;
  }

  private void provider(SectorSleeve sleeve, EconomicSector sector, double weight) {
    add(sleeve, sector, weight, Math.abs(weight), SectorAssignment.PROVIDER);
  }

  private SectorCalculation finish(CompositionKind kind, double rawSum, double gross, List<Holding> holdings) {
    boolean positions = kind == CompositionKind.HOLDINGS;
    if (!Double.isFinite(gross)) {
      return reject(SectorOutcome.STRUCTURE_CHANGED);
    }
    if ((!positions || !answer.complete()) && weights.entrySet().stream()
        .anyMatch(e -> e.getKey().sector() == UNCLASSIFIED && e.getValue().weight() < -BALANCE_TOLERANCE)) {
      return reject(SectorOutcome.INVALID);
    }
    if (!balance(weights)) {
      return reject(SectorOutcome.INVALID);
    }
    double unknown = unresolvedGross(weights);
    SleeveTotals totals = sleeveTotals(weights, assetclassType);
    SectorQuality quality = quality(gross, unknown);
    Distribution distribution = new Distribution(kind, assignment(positions, holdings, weights), quality, rawSum, gross,
        totals.equityWeight(), totals.nonEquityWeight(), unknown, unidentifiedGross, holdings,
        positions ? bonds.positions(mappings) : List.of(), weights);
    return new SectorCalculation(quality == SectorQuality.VALID ? SectorOutcome.VALID : SectorOutcome.PARTIAL,
        distribution, unmapped, unresolved);
  }

  /**
   * @param fractions      signed weights entered for the whole security, keyed by sleeve and sector
   * @param assetclassType asset class of the security, used to resolve {@link SectorSleeve#HELD}
   * @return balanced manual distribution, or null if the input fails the whole-fund checks
   */
  public static Distribution manual(Map<WeightKey, Double> fractions, AssetclassType assetclassType) {
    if (fractions == null || fractions.entrySet().stream()
        .anyMatch(entry -> entry.getKey() == null || entry.getKey().sleeve() == null || entry.getKey().sector() == null
            || entry.getKey().sector().isDebtOnly()
                && entry.getKey().sleeve().resolve(assetclassType) == AssetclassType.EQUITIES
            || entry.getValue() == null || !Double.isFinite(entry.getValue()))) {
      return null;
    }
    Map<WeightKey, Weight> weights = new TreeMap<>();
    fractions.forEach((key, value) -> weights.put(key, Weight.of(value, SectorAssignment.MANUAL)));
    double sum = weights.values().stream().mapToDouble(Weight::weight).sum();
    if (Math.abs(sum - 1.0) > BALANCE_TOLERANCE || !balance(weights)) {
      return null;
    }
    double gross = weights.values().stream().mapToDouble(Weight::grossWeight).sum();
    double unknown = unresolvedGross(weights);
    SleeveTotals totals = sleeveTotals(weights, assetclassType);
    return Double.isFinite(gross)
        ? new Distribution(CompositionKind.MANUAL, SectorAssignment.MANUAL, quality(gross, unknown), sum, gross,
            totals.equityWeight(), totals.nonEquityWeight(), unknown, 0.0, List.of(), weights)
        : null;
  }

  private static SectorQuality quality(double gross, double unknown) {
    return gross > 0.0 && unknown / gross <= MAX_UNRESOLVED_SHARE ? SectorQuality.VALID : SectorQuality.PARTIAL;
  }

  /**
   * A direct equity carries the sector of its issue without a fund holding.
   *
   * @param sector canonical sector, null while the issue still awaits classification
   * @return one weight covering the investment in {@link SectorSleeve#HELD}
   */
  public static Distribution direct(EconomicSector sector) {
    EconomicSector bucket = sector == null ? UNCLASSIFIED : sector;
    double unknown = bucket == UNCLASSIFIED ? 1.0 : 0.0;
    return new Distribution(CompositionKind.ISSUE, SectorAssignment.CANONICAL, quality(1.0, unknown), 1.0, 1.0, 1.0,
        0.0, unknown, 0.0, List.of(),
        Map.of(new WeightKey(SectorSleeve.HELD, bucket), Weight.of(1.0, SectorAssignment.CANONICAL)));
  }

  /**
   * Rebuilds only the {@link SectorSleeve#EQUITIES} sleeve from the stored holdings while keeping every other sleeve
   * unchanged with its gross weight and assignment. The unidentified remainder of the equity sleeve cannot acquire a
   * sector until a new file is imported.
   *
   * @param profile          previously published holdings totals
   * @param publishedWeights current published weights across all sleeves
   * @param holdings         one row per issue, after any merges
   * @param bondHoldings     stored issuer holdings, independent of the equity classifications
   * @param sectors          current canonical sectors by issue id, omitting issues with no sector
   * @param assetclassType   asset class of the held security, used to resolve {@link SectorSleeve#HELD}
   * @return the recalculated whole-fund distribution
   */
  public static Distribution recalculate(SecuritySectorProfile profile, Map<WeightKey, Weight> publishedWeights,
      List<Holding> holdings, List<BondHolding> bondHoldings, Map<Integer, EconomicSector> sectors,
      AssetclassType assetclassType) {
    Map<WeightKey, Weight> weights = new TreeMap<>();
    publishedWeights.forEach((key, value) -> {
      if (key.sleeve() != SectorSleeve.EQUITIES) {
        weights.put(key, value);
      }
    });
    double unidentifiedGross = addEquities(weights, holdings, sectors, profile.getUnidentifiedGrossWeight());
    if (!balance(weights)) {
      throw new IllegalStateException("Stored holdings do not balance");
    }
    double unknown = unresolvedGross(weights);
    SleeveTotals totals = sleeveTotals(weights, assetclassType);
    double gross = profile.getGrossWeight() == null ? weights.values().stream().mapToDouble(Weight::grossWeight).sum()
        : profile.getGrossWeight();
    return new Distribution(profile.getCompositionKind(), profile.getSectorAssignment(), quality(gross, unknown),
        profile.getRawWeightSum(), gross, totals.equityWeight(), totals.nonEquityWeight(), unknown, unidentifiedGross,
        holdings, bondHoldings, weights);
  }

  /**
   * Adds the equities to the weights of all other sleeves: identified issues with their sector and the remainder
   * without one. A remainder within {@link #ROUNDING_REMAINDER} only reflects rounding and gives no row.
   *
   * @param weights           weights of the other sleeves, completed by this method
   * @param holdings          one row per identified issue
   * @param sectors           canonical sectors by issue id, omitting issues with no sector
   * @param unidentifiedGross gross weight of the unidentified equities, null if it was never recorded
   * @return the gross weight of the remainder
   */
  private static double addEquities(Map<WeightKey, Weight> weights, List<Holding> holdings,
      Map<Integer, EconomicSector> sectors, Double unidentifiedGross) {
    double otherSleevesNet = weights.values().stream().mapToDouble(Weight::weight).sum();
    double net = 1.0 - otherSleevesNet - holdings.stream().mapToDouble(Holding::weight).sum();
    if (Math.abs(net) < ROUNDING_REMAINDER) {
      net = 0.0;
    }
    double gross = unidentifiedGross == null ? Math.abs(net) : unidentifiedGross;
    if (net == 0.0 && gross < ROUNDING_REMAINDER) {
      gross = 0.0;
    }
    mergeWeight(weights, new WeightKey(SectorSleeve.EQUITIES, UNCLASSIFIED), net, gross, SectorAssignment.CANONICAL);
    for (Holding holding : holdings.stream().sorted(Comparator.comparing(Holding::issueKey)).toList()) {
      EconomicSector fallback = holding.fileSector() == null ? UNCLASSIFIED : holding.fileSector();
      EconomicSector sector = sectors.getOrDefault(holding.idEquityIssue(), fallback);
      mergeWeight(weights, new WeightKey(SectorSleeve.EQUITIES, sector), holding.weight(), holding.grossWeight(),
          SectorAssignment.CANONICAL);
    }
    return gross;
  }

  /** Sums the gross weights of all UNCLASSIFIED entries across every sleeve. */
  static double unresolvedGross(Map<WeightKey, Weight> weights) {
    return weights.entrySet().stream().filter(entry -> entry.getKey().sector() == UNCLASSIFIED)
        .mapToDouble(entry -> entry.getValue().grossWeight()).sum();
  }

  /** Equity and non-equity totals computed from sleeves resolved against the held instrument's asset class. */
  public record SleeveTotals(double equityWeight, double nonEquityWeight) {
  }

  public static SleeveTotals sleeveTotals(Map<WeightKey, Weight> weights, AssetclassType held) {
    double equity = 0.0;
    double nonEquity = 0.0;
    for (var entry : weights.entrySet()) {
      EconomicSector sector = entry.getKey().sector();
      double net = entry.getValue().weight();
      if (sector.isDebtOnly() || sector == NON_EQUITY) {
        nonEquity += net;
      } else {
        AssetclassType resolved = entry.getKey().sleeve().resolve(held);
        if (resolved == AssetclassType.EQUITIES) {
          equity += net;
        } else if (resolved == AssetclassType.FIXED_INCOME || resolved == AssetclassType.CONVERTIBLE_BOND) {
          nonEquity += net;
        }
      }
    }
    return new SleeveTotals(equity, nonEquity);
  }

  /** Close only the rounding difference on the largest component. Zero net weights with positive gross weight stay. */
  private static boolean balance(Map<WeightKey, Weight> weights) {
    weights.values().removeIf(weight -> weight.weight() == 0.0 && weight.grossWeight() == 0.0);
    if (weights.isEmpty()) {
      return false;
    }
    WeightKey largest = weights.entrySet().stream()
        .max(Comparator.comparingDouble(entry -> Math.abs(entry.getValue().weight()))).orElseThrow().getKey();
    double others = weights.entrySet().stream().filter(entry -> !entry.getKey().equals(largest))
        .mapToDouble(entry -> entry.getValue().weight()).sum();
    Weight current = weights.get(largest);
    weights.put(largest, new Weight(1.0 - others, current.grossWeight(), current.sectorAssignment()));
    return Math.abs(weights.values().stream().mapToDouble(Weight::weight).sum() - 1.0) <= 1e-12;
  }
}
