package grafioschtrader.sector;

import static grafioschtrader.types.EconomicSector.NON_EQUITY;
import static grafioschtrader.types.EconomicSector.UNCLASSIFIED;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.DoubleStream;
import java.util.stream.Stream;

import grafioschtrader.connector.sector.AggregatedContent;
import grafioschtrader.connector.sector.AssetSplit;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.HoldingsContent;
import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.connector.sector.RawSectorWeight;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.sector.SectorCalculation.Distribution;
import grafioschtrader.sector.SectorCalculation.Holding;
import grafioschtrader.sector.SectorCalculation.UnmappedKey;
import grafioschtrader.sector.SectorCalculation.UnresolvedPosition;
import grafioschtrader.sector.SectorMappings.Issue;
import grafioschtrader.sector.SectorMappings.SectorKey;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.HoldingType;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorQuality;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;

/**
 * Turns one connector answer into the sector distribution of the whole fund. Each calculation owns its accumulators.
 * Conversion, completeness checks and balancing are the same for provider and local files.
 */
public final class SectorCalculator {

  private static final double MAX_UNRESOLVED_SHARE = 0.15;
  private static final double BALANCE_TOLERANCE = 1e-9;

  private final CompositionAnswer answer;
  private final SectorMappings mappings;
  private final Map<EconomicSector, Double> weights = new EnumMap<>(EconomicSector.class);
  private final List<UnmappedKey> unmapped = new ArrayList<>();
  private final List<UnresolvedPosition> unresolved = new ArrayList<>();
  private double unidentifiedGross;

  private SectorCalculator(CompositionAnswer answer, SectorMappings mappings) {
    this.answer = answer;
    this.mappings = mappings;
  }

  /**
   * Assesses a candidate without consulting the clock, database or network. A failed request keeps its original
   * outcome. For a usable response the coverage of the calculated weights determines the outcome.
   *
   * @param answer     response of a single dataset in its original unit
   * @param mappings   mappings and resolved issues of the same source
   * @param oldestAsOf earliest acceptable effective date, inclusive, or null to omit the age check
   * @return the distribution and diagnostics, or a rejection without any publishable rows
   */
  public static SectorCalculation calculate(CompositionAnswer answer, SectorMappings mappings, LocalDate oldestAsOf) {
    SectorCalculator calculator = new SectorCalculator(answer, mappings);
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
    double equity = 0.0;
    double gross = Math.abs(list.gap());
    double unknown = Math.abs(list.gap());
    add(UNCLASSIFIED, list.gap());
    for (int i = 0; i < rows.size(); i++) {
      RawPosition row = rows.get(i);
      double weight = list.weight(i);
      gross += Math.abs(weight);
      HoldingType type = holdingType(row, weight);
      if (type == HoldingType.NON_EQUITY) {
        add(NON_EQUITY, weight);
        continue;
      }
      if (type == HoldingType.EQUITY) {
        equity += weight;
        if (collectEquity(row, weight, byIssue)) {
          continue;
        }
      }
      add(UNCLASSIFIED, weight);
      unknown += Math.abs(weight);
    }
    unidentifiedGross = unknown;
    List<Holding> holdings = new ArrayList<>(byIssue.size());
    for (IssueHolding holding : byIssue.values()) {
      EconomicSector sector = holding.sector();
      add(sector, holding.weight);
      if (sector == UNCLASSIFIED) {
        unknown += holding.grossWeight;
      }
      holdings.add(holding.toHolding());
    }
    return finish(CompositionKind.HOLDINGS, list.rawSum(), gross, equity, unknown, holdings);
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

  private void add(EconomicSector sector, double weight) {
    if (weight != 0.0) {
      weights.merge(sector, weight, Double::sum);
    }
  }

  private SectorCalculation aggregated(AggregatedContent content) {
    AssetSplit split = content.assetSplit();
    boolean sleeve = answer.basis() == WeightBasis.EQUITY_SLEEVE;
    if (sleeve && (split == null || split.stock() == null)) {
      return reject(SectorOutcome.INSUFFICIENT);
    }
    double stock = 1.0;
    double gross = 0.0;
    if (split != null) {
      DoubleStream parts = Stream
          .of(split.stock(), split.bond(), split.cash(), split.other(), split.preferred(), split.convertible())
          .mapToDouble(part -> part == null ? 0.0 : part);
      WeightList assets = WeightList.of(parts, answer.unit(), split.complete());
      if (assets.rejection() != null) {
        return reject(assets.rejection());
      }
      if (sleeve) {
        stock = assets.weight(0);
        add(UNCLASSIFIED, assets.gap());
        gross = Math.abs(assets.gap());
        for (int i = 1; i < assets.fractions().length; i++) {
          add(NON_EQUITY, assets.weight(i));
          gross += Math.abs(assets.weight(i));
        }
      }
    }
    return aggregateSectors(content.sectors(), stock, gross);
  }

  private SectorCalculation aggregateSectors(List<RawSectorWeight> sectors, double stock, double gross) {
    List<RawSectorWeight> rows = sectors.stream().sorted(Comparator.comparingDouble(RawSectorWeight::weight)).toList();
    WeightList list = WeightList.of(rows.stream().mapToDouble(RawSectorWeight::weight), answer.unit(),
        answer.complete());
    // Yahoo can report an entire sector list even for a bond fund. An empty equity sleeve needs no denominator.
    if (stock == 0.0 && Double.isFinite(list.rawSum())) {
      return finishAggregate(list.rawSum(), gross, stock);
    }
    if (list.rejection() != null) {
      return reject(list.rejection());
    }
    add(UNCLASSIFIED, stock * list.gap());
    gross += Math.abs(stock * list.gap());
    for (int i = 0; i < rows.size(); i++) {
      RawSectorWeight row = rows.get(i);
      double weight = stock * list.weight(i);
      EconomicSector sector = mappedSector(row.dataset(), row.providerKey(), weight);
      add(sector == null ? UNCLASSIFIED : sector, weight);
      gross += Math.abs(weight);
    }
    double equity = answer.basis() == WeightBasis.EQUITY_SLEEVE ? stock
        : weights.entrySet().stream().filter(entry -> entry.getKey() != NON_EQUITY && entry.getKey() != UNCLASSIFIED)
            .mapToDouble(Map.Entry::getValue).sum();
    return finishAggregate(list.rawSum(), gross, equity);
  }

  private SectorCalculation finishAggregate(double rawSum, double gross, double equity) {
    return finish(CompositionKind.AGGREGATED, rawSum, gross, equity, weights.getOrDefault(UNCLASSIFIED, 0.0),
        List.of());
  }

  private SectorCalculation finish(CompositionKind kind, double rawSum, double gross, double equity, double unknown,
      List<Holding> holdings) {
    boolean positions = kind == CompositionKind.HOLDINGS;
    if (!Double.isFinite(gross) || !Double.isFinite(equity)) {
      return reject(SectorOutcome.STRUCTURE_CHANGED);
    }
    if ((!positions || !answer.complete()) && weights.getOrDefault(UNCLASSIFIED, 0.0) < -BALANCE_TOLERANCE) {
      return reject(SectorOutcome.INVALID);
    }
    if (!balance(weights)) {
      return reject(SectorOutcome.INVALID);
    }
    SectorQuality quality = quality(gross, unknown);
    SectorAssignment assignment = positions ? SectorAssignment.CANONICAL : SectorAssignment.PROVIDER;
    Distribution distribution = new Distribution(kind, assignment, quality, rawSum, gross, equity, unknown,
        unidentifiedGross, holdings, weights);
    return new SectorCalculation(quality == SectorQuality.VALID ? SectorOutcome.VALID : SectorOutcome.PARTIAL,
        distribution, unmapped, unresolved);
  }

  /**
   * @param fractions signed weights entered for the whole security
   * @return balanced manual distribution, or null if the input fails the whole-fund checks
   */
  public static Distribution manual(Map<EconomicSector, Double> fractions) {
    if (fractions == null || fractions.entrySet().stream()
        .anyMatch(entry -> entry.getKey() == null || entry.getValue() == null || !Double.isFinite(entry.getValue()))) {
      return null;
    }
    Map<EconomicSector, Double> weights = new EnumMap<>(EconomicSector.class);
    weights.putAll(fractions);
    double sum = weights.values().stream().mapToDouble(Double::doubleValue).sum();
    if (Math.abs(sum - 1.0) > BALANCE_TOLERANCE || !balance(weights)) {
      return null;
    }
    double gross = weights.values().stream().mapToDouble(Math::abs).sum();
    double unknown = Math.abs(weights.getOrDefault(UNCLASSIFIED, 0.0));
    double equity = 1.0 - weights.getOrDefault(NON_EQUITY, 0.0) - weights.getOrDefault(UNCLASSIFIED, 0.0);
    return Double.isFinite(gross)
        ? new Distribution(CompositionKind.MANUAL, SectorAssignment.MANUAL, quality(gross, unknown), sum, gross, equity,
            unknown, 0.0, List.of(), weights)
        : null;
  }

  private static SectorQuality quality(double gross, double unknown) {
    return gross > 0.0 && unknown / gross <= MAX_UNRESOLVED_SHARE ? SectorQuality.VALID : SectorQuality.PARTIAL;
  }

  /**
   * A direct investment carries the sector of its issue without a fund holding.
   *
   * @param sector canonical sector, null while the issue still awaits classification
   * @return one weight covering the investment
   */
  public static Distribution direct(EconomicSector sector) {
    EconomicSector bucket = sector == null ? UNCLASSIFIED : sector;
    double unknown = bucket == UNCLASSIFIED ? 1.0 : 0.0;
    return new Distribution(CompositionKind.ISSUE, SectorAssignment.CANONICAL, quality(1.0, unknown), 1.0, 1.0, 1.0,
        unknown, 0.0, List.of(), Map.of(bucket, 1.0));
  }

  /**
   * Reassigns the stored net positions while measuring coverage on their original gross weights. The remainder without
   * an identity cannot acquire a sector until a new file is imported.
   *
   * @param profile  previously published holdings totals
   * @param holdings one row per issue, after any merges
   * @param sectors  current canonical sectors by issue id, omitting issues with no sector
   * @return the recalculated whole-fund distribution
   */
  public static Distribution recalculate(SecuritySectorProfile profile, List<Holding> holdings,
      Map<Integer, EconomicSector> sectors) {
    Map<EconomicSector, Double> weights = new EnumMap<>(EconomicSector.class);
    weights.put(NON_EQUITY, profile.getNonEquityWeight());
    double net = holdings.stream().mapToDouble(Holding::weight).sum();
    double remainder = 1.0 - profile.getNonEquityWeight() - net;
    weights.put(UNCLASSIFIED, Math.abs(remainder) < 1e-12 ? 0.0 : remainder);
    double unknown = profile.getUnidentifiedGrossWeight();
    for (Holding holding : holdings.stream().sorted(Comparator.comparing(Holding::issueKey)).toList()) {
      EconomicSector fallback = holding.fileSector() == null ? UNCLASSIFIED : holding.fileSector();
      EconomicSector sector = sectors.getOrDefault(holding.idEquityIssue(), fallback);
      weights.merge(sector, holding.weight(), Double::sum);
      if (sector == UNCLASSIFIED) {
        unknown += holding.grossWeight();
      }
    }
    if (!balance(weights)) {
      throw new IllegalStateException("Stored holdings do not balance");
    }
    return new Distribution(profile.getCompositionKind(), profile.getSectorAssignment(),
        quality(profile.getGrossWeight(), unknown), profile.getRawWeightSum(), profile.getGrossWeight(),
        profile.getEquityWeight(), unknown, profile.getUnidentifiedGrossWeight(), holdings, weights);
  }

  /** Close only the rounding difference on the largest component. Explicit negative weights retain their sign. */
  private static boolean balance(Map<EconomicSector, Double> weights) {
    weights.values().removeIf(weight -> weight == 0.0);
    if (weights.isEmpty()) {
      return false;
    }
    EconomicSector largest = weights.entrySet().stream()
        .max(Comparator.comparingDouble(entry -> Math.abs(entry.getValue()))).orElseThrow().getKey();
    double others = weights.entrySet().stream().filter(entry -> entry.getKey() != largest)
        .mapToDouble(Map.Entry::getValue).sum();
    weights.put(largest, 1.0 - others);
    return Math.abs(weights.values().stream().mapToDouble(Double::doubleValue).sum() - 1.0) <= 1e-12;
  }
}
