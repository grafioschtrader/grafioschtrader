package grafioschtrader.sector;

import static grafioschtrader.types.CommodityGroup.NON_COMMODITY;
import static grafioschtrader.types.CommodityGroup.UNCLASSIFIED;
import static grafioschtrader.types.CommodityType.OTHER;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import grafioschtrader.connector.sector.CommodityContent;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.RawCommodityPosition;
import grafioschtrader.connector.sector.RawCommodityWeight;
import grafioschtrader.dto.sector.SectorPanelRequest.CommodityWeightEntry;
import grafioschtrader.sector.SectorCalculation.CommodityKey;
import grafioschtrader.sector.SectorCalculation.CommodityWeight;
import grafioschtrader.sector.SectorCalculation.Distribution;
import grafioschtrader.sector.SectorCalculation.UnmappedKey;
import grafioschtrader.sector.SectorCalculation.Weight;
import grafioschtrader.sector.SectorCalculation.WeightKey;
import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorQuality;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.WeightUnit;

/**
 * Turns one commodity connector answer or manual commodity distribution into publishable weights for both
 * {@code security_sector_weight} and {@code security_commodity_weight} without consulting the clock, database or
 * network.
 */
public final class CommodityCalculator {

  private static final double MAX_UNRESOLVED_SHARE = 0.15;
  private static final double BALANCE_TOLERANCE = 1e-9;
  private static final double MANUAL_SUM_TOLERANCE = 1e-8;
  private static final double FUTURES_MIN_GROSS = 0.50;
  private static final double FUTURES_MAX_GROSS = 1.50;
  private static final double GROUP_MIN_SUM = 0.99;
  private static final double GROUP_MAX_SUM = 1.01;
  private static final double TYPE_EXCESS_TOLERANCE = 0.01;

  private static final Set<String> BROAD_BASKET_EXACT = Set.of("commodities, broad market", "diversifiziert");
  private static final List<String> BROAD_BASKET_SUBSTRINGS = List.of("bloomberg commodity",
      "bloomberg energy and metals", "dow jones-ubs commodity", "rogers international commodity", "s&p gsci",
      "cmci composite", "corecommodity crb");
  private static final Pattern RICI_WORD = Pattern.compile("\\brici\\b");

  private static final CommodityKey UNCLASSIFIED_KEY = new CommodityKey(UNCLASSIFIED, OTHER);
  private static final CommodityKey NON_COMMODITY_KEY = new CommodityKey(NON_COMMODITY, OTHER);

  private CommodityCalculator() {
  }

  /**
   * Assesses one commodity connector answer against source-specific commodity mappings.
   *
   * @param answer     connector response carrying a {@link CommodityContent}
   * @param mappings   normalised commodity group and type mappings of the same source
   * @param oldestAsOf earliest acceptable effective date, inclusive, or null to omit the age check
   * @return the calculated distribution and diagnostics, or a rejection without publishable rows
   */
  public static SectorCalculation calculate(CompositionAnswer answer, CommodityMappings mappings,
      LocalDate oldestAsOf) {
    if (answer.outcome() != SectorOutcome.VALID && answer.outcome() != SectorOutcome.PARTIAL) {
      return reject(answer.outcome(), List.of());
    }
    if (!(answer.content() instanceof CommodityContent content) || content.kind() == null || answer.unit() == null) {
      return reject(SectorOutcome.STRUCTURE_CHANGED, List.of());
    }
    if (oldestAsOf != null && answer.asOfDate() != null && answer.asOfDate().isBefore(oldestAsOf)) {
      return reject(SectorOutcome.STALE, List.of());
    }
    CommodityMappings effective = mappings == null ? CommodityMappings.EMPTY : mappings;
    return switch (content.kind()) {
    case FUTURES_POSITIONS -> futuresPositions(content.futuresPositions(), answer.unit(), effective);
    case GROUP_AND_TOP_TYPES -> groupAndTopTypes(content.groupWeights(), content.typeWeights(), answer.unit(),
        effective);
    case SINGLE_CLASSIFICATION -> singleClassification(content, effective);
    };
  }

  /**
   * Validates and normalises a manual commodity distribution. Sums deviating by at most {@code 1e-8} from {@code 1.0}
   * are scaled to {@code 1.0}; larger deviations, invalid pairs, duplicates or purely non-economic distributions return
   * {@code null}.
   *
   * @param entries signed fractions keyed by commodity group and type
   * @return balanced manual distribution, or null if validation fails
   */
  public static Distribution manual(List<CommodityWeightEntry> entries) {
    if (entries == null || entries.isEmpty()) {
      return null;
    }
    Map<CommodityKey, Double> raw = new TreeMap<>();
    double sum = 0.0;
    boolean hasEconomic = false;
    for (CommodityWeightEntry entry : entries) {
      if (entry == null || entry.commodityGroup() == null || entry.commodityType() == null || entry.weight() == null
          || !Double.isFinite(entry.weight())) {
        return null;
      }
      CommodityGroup group = entry.commodityGroup();
      CommodityType type = entry.commodityType();
      if (!CommodityType.validPair(group, type)) {
        return null;
      }
      CommodityKey key = new CommodityKey(group, type);
      if (raw.putIfAbsent(key, entry.weight()) != null) {
        return null;
      }
      sum += entry.weight();
      if (group.isEconomic() && entry.weight() != 0.0) {
        hasEconomic = true;
      }
    }
    if (!hasEconomic || !Double.isFinite(sum) || Math.abs(sum - 1.0) > MANUAL_SUM_TOLERANCE) {
      return null;
    }
    Map<CommodityKey, CommodityWeight> commodityWeights = new TreeMap<>();
    for (var entry : raw.entrySet()) {
      double normalized = entry.getValue() / sum;
      if (normalized != 0.0) {
        commodityWeights.put(entry.getKey(), CommodityWeight.of(normalized));
      }
    }
    if (!balance(commodityWeights)) {
      return null;
    }
    double gross = totalGross(commodityWeights);
    if (!Double.isFinite(gross) || gross <= 0.0) {
      return null;
    }
    double unresolvedGross = unclassifiedGross(commodityWeights);
    SectorQuality quality = unresolvedGross / gross <= MAX_UNRESOLVED_SHARE ? SectorQuality.VALID
        : SectorQuality.PARTIAL;
    return new Distribution(CompositionKind.MANUAL, SectorAssignment.MANUAL, quality, sum, gross, 0.0, 1.0,
        unresolvedGross, 0.0, List.of(), List.of(), sectorWeights(EconomicSector.NON_EQUITY, SectorAssignment.MANUAL),
        commodityWeights);
  }

  /**
   * Local fallback for commodities without a better source: keeps {@code NON_EQUITY} in SECTORS and UNCLASSIFIED here.
   */
  public static Distribution derived() {
    return new Distribution(CompositionKind.CATEGORY, SectorAssignment.CATEGORY_ESTIMATE, SectorQuality.PARTIAL, 1.0,
        1.0, 0.0, 1.0, 1.0, 0.0, List.of(), List.of(),
        sectorWeights(EconomicSector.NON_EQUITY, SectorAssignment.CATEGORY_ESTIMATE),
        Map.of(UNCLASSIFIED_KEY, CommodityWeight.of(1.0)));
  }

  /** Fallback when a commodity instrument requiring a proxy has no usable proxy target. */
  public static Distribution proxyFallback() {
    return new Distribution(CompositionKind.CATEGORY, SectorAssignment.CATEGORY_ESTIMATE, SectorQuality.PARTIAL, 1.0,
        1.0, 0.0, 0.0, 1.0, 0.0, List.of(), List.of(),
        sectorWeights(EconomicSector.UNCLASSIFIED, SectorAssignment.CATEGORY_ESTIMATE),
        Map.of(UNCLASSIFIED_KEY, CommodityWeight.of(1.0)));
  }

  private static SectorCalculation futuresPositions(List<RawCommodityPosition> positions, WeightUnit unit,
      CommodityMappings mappings) {
    if (positions.isEmpty()) {
      return reject(SectorOutcome.INSUFFICIENT, List.of());
    }
    List<RawCommodityPosition> sorted = positions.stream()
        .sorted(
            Comparator.comparingDouble(RawCommodityPosition::weight).thenComparing(p -> p.key() == null ? "" : p.key()))
        .toList();
    double[] fractions = new double[sorted.size()];
    double grossFut = 0.0;
    double netFut = 0.0;
    for (int i = 0; i < sorted.size(); i++) {
      double fraction = unit.toFraction(sorted.get(i).weight());
      if (!Double.isFinite(fraction)) {
        return reject(SectorOutcome.INVALID, List.of());
      }
      fractions[i] = fraction;
      grossFut += Math.abs(fraction);
      netFut += fraction;
    }
    if (!Double.isFinite(grossFut) || !Double.isFinite(netFut) || grossFut < Math.nextDown(FUTURES_MIN_GROSS)
        || grossFut > Math.nextUp(FUTURES_MAX_GROSS)) {
      return reject(SectorOutcome.INVALID, List.of());
    }
    Map<CommodityKey, CommodityWeight> commodityWeights = new TreeMap<>();
    List<UnmappedKey> unmapped = new ArrayList<>();
    for (int i = 0; i < sorted.size(); i++) {
      double weight = fractions[i];
      String rawKey = sorted.get(i).key();
      CommodityType matched = mappings.type(rawKey);
      if (matched != null) {
        mergeCommodity(commodityWeights, new CommodityKey(matched.group(), matched), weight, Math.abs(weight));
      } else {
        mergeCommodity(commodityWeights, UNCLASSIFIED_KEY, weight, Math.abs(weight));
        String normalized = CommodityMappings.normalizeKey(rawKey);
        if (normalized != null) {
          unmapped.add(new UnmappedKey(CommodityMappings.TYPE_DATASET, normalized, weight));
        }
      }
    }
    if (!hasEconomicGross(commodityWeights)) {
      return reject(SectorOutcome.INSUFFICIENT, unmapped);
    }
    double remainder = 1.0 - netFut;
    if (Math.abs(remainder) > BALANCE_TOLERANCE) {
      mergeCommodity(commodityWeights, NON_COMMODITY_KEY, remainder, Math.abs(remainder));
    }
    if (!balance(commodityWeights)) {
      return reject(SectorOutcome.INVALID, unmapped);
    }
    double totalGross = totalGross(commodityWeights);
    double unresolvedGross = unclassifiedGross(commodityWeights);
    SectorQuality quality = unresolvedGross / grossFut <= MAX_UNRESOLVED_SHARE ? SectorQuality.VALID
        : SectorQuality.PARTIAL;
    Distribution distribution = new Distribution(CompositionKind.AGGREGATED, SectorAssignment.PROVIDER, quality, netFut,
        totalGross, 0.0, 1.0, unresolvedGross, 0.0, List.of(), List.of(),
        sectorWeights(EconomicSector.NON_EQUITY, SectorAssignment.PROVIDER), commodityWeights);
    return new SectorCalculation(quality == SectorQuality.VALID ? SectorOutcome.VALID : SectorOutcome.PARTIAL,
        distribution, unmapped, List.of());
  }

  private static SectorCalculation groupAndTopTypes(List<RawCommodityWeight> groupRows,
      List<RawCommodityWeight> typeRows, WeightUnit unit, CommodityMappings mappings) {
    for (RawCommodityWeight row : groupRows) {
      if (row == null || !Double.isFinite(row.weight()) || row.weight() < 0.0) {
        return reject(SectorOutcome.INVALID, List.of());
      }
    }
    for (RawCommodityWeight row : typeRows) {
      if (row == null || !Double.isFinite(row.weight()) || row.weight() < 0.0) {
        return reject(SectorOutcome.INVALID, List.of());
      }
    }
    List<RawCommodityWeight> sortedGroups = groupRows.stream()
        .sorted(
            Comparator.comparingDouble(RawCommodityWeight::weight).thenComparing(r -> r.key() == null ? "" : r.key()))
        .toList();
    double rawSum = 0.0;
    double[] groupFractions = new double[sortedGroups.size()];
    for (int i = 0; i < sortedGroups.size(); i++) {
      double fraction = unit.toFraction(sortedGroups.get(i).weight());
      if (!Double.isFinite(fraction) || fraction < 0.0) {
        return reject(SectorOutcome.INVALID, List.of());
      }
      groupFractions[i] = fraction;
      rawSum += fraction;
    }
    if (!Double.isFinite(rawSum) || rawSum < Math.nextDown(GROUP_MIN_SUM) || rawSum > Math.nextUp(GROUP_MAX_SUM)) {
      return reject(SectorOutcome.INVALID, List.of());
    }

    Map<CommodityGroup, Double> groupShares = new EnumMap<>(CommodityGroup.class);
    List<UnmappedKey> unmapped = new ArrayList<>();
    for (int i = 0; i < sortedGroups.size(); i++) {
      double share = groupFractions[i] / rawSum;
      if (share == 0.0) {
        continue;
      }
      String rawKey = sortedGroups.get(i).key();
      CommodityGroup matched = mappings.group(rawKey);
      if (matched != null) {
        groupShares.merge(matched, share, Double::sum);
      } else {
        groupShares.merge(UNCLASSIFIED, share, Double::sum);
        String normalized = CommodityMappings.normalizeKey(rawKey);
        if (normalized != null) {
          unmapped.add(new UnmappedKey(CommodityMappings.GROUP_DATASET, normalized, share));
        }
      }
    }

    List<RawCommodityWeight> sortedTypes = typeRows.stream()
        .sorted(
            Comparator.comparingDouble(RawCommodityWeight::weight).thenComparing(r -> r.key() == null ? "" : r.key()))
        .toList();
    Map<CommodityType, Double> typeShares = new EnumMap<>(CommodityType.class);
    for (RawCommodityWeight row : sortedTypes) {
      double share = unit.toFraction(row.weight()) / rawSum;
      if (!Double.isFinite(share) || share < 0.0) {
        return reject(SectorOutcome.INVALID, unmapped);
      }
      if (share == 0.0) {
        continue;
      }
      CommodityType matched = mappings.type(row.key());
      if (matched != null) {
        // Silently ignore concrete commodities whose parent group is absent in level-1 group weights.
        if (groupShares.getOrDefault(matched.group(), 0.0) > 0.0) {
          typeShares.merge(matched, share, Double::sum);
        }
      } else {
        String normalized = CommodityMappings.normalizeKey(row.key());
        if (normalized != null) {
          unmapped.add(new UnmappedKey(CommodityMappings.TYPE_DATASET, normalized, share));
        }
      }
    }

    Map<CommodityKey, CommodityWeight> commodityWeights = new TreeMap<>();
    for (var entry : groupShares.entrySet()) {
      CommodityGroup group = entry.getKey();
      double groupWeight = entry.getValue();
      if (groupWeight <= 0.0) {
        continue;
      }
      if (!group.isEconomic()) {
        mergeCommodity(commodityWeights, new CommodityKey(group, OTHER), groupWeight, groupWeight);
        continue;
      }
      Map<CommodityType, Double> groupTypes = new EnumMap<>(CommodityType.class);
      double typeSum = 0.0;
      for (var typeEntry : typeShares.entrySet()) {
        if (typeEntry.getKey().group() == group && typeEntry.getValue() > 0.0) {
          groupTypes.put(typeEntry.getKey(), typeEntry.getValue());
          typeSum += typeEntry.getValue();
        }
      }
      if (typeSum <= groupWeight) {
        for (var typeEntry : groupTypes.entrySet()) {
          mergeCommodity(commodityWeights, new CommodityKey(group, typeEntry.getKey()), typeEntry.getValue(),
              typeEntry.getValue());
        }
        double remainder = groupWeight - typeSum;
        if (remainder > BALANCE_TOLERANCE) {
          mergeCommodity(commodityWeights, new CommodityKey(group, OTHER), remainder, remainder);
        }
      } else if (typeSum - groupWeight <= TYPE_EXCESS_TOLERANCE) {
        double scale = groupWeight / typeSum;
        for (var typeEntry : groupTypes.entrySet()) {
          double scaled = typeEntry.getValue() * scale;
          mergeCommodity(commodityWeights, new CommodityKey(group, typeEntry.getKey()), scaled, scaled);
        }
      } else {
        mergeCommodity(commodityWeights, new CommodityKey(group, OTHER), groupWeight, groupWeight);
      }
    }

    if (!hasEconomicGross(commodityWeights)) {
      return reject(SectorOutcome.INSUFFICIENT, unmapped);
    }
    if (!balance(commodityWeights)) {
      return reject(SectorOutcome.INVALID, unmapped);
    }
    double totalGross = totalGross(commodityWeights);
    double unresolvedGross = unclassifiedGross(commodityWeights);
    SectorQuality quality = unresolvedGross <= MAX_UNRESOLVED_SHARE ? SectorQuality.VALID : SectorQuality.PARTIAL;
    Distribution distribution = new Distribution(CompositionKind.AGGREGATED, SectorAssignment.PROVIDER, quality, rawSum,
        totalGross, 0.0, 1.0, unresolvedGross, 0.0, List.of(), List.of(),
        sectorWeights(EconomicSector.NON_EQUITY, SectorAssignment.PROVIDER), commodityWeights);
    return new SectorCalculation(quality == SectorQuality.VALID ? SectorOutcome.VALID : SectorOutcome.PARTIAL,
        distribution, unmapped, List.of());
  }

  private static SectorCalculation singleClassification(CommodityContent content, CommodityMappings mappings) {
    String rawKey = null;
    if (!content.typeWeights().isEmpty() && content.typeWeights().getFirst() != null) {
      rawKey = content.typeWeights().getFirst().key();
    } else if (!content.groupWeights().isEmpty() && content.groupWeights().getFirst() != null) {
      rawKey = content.groupWeights().getFirst().key();
    }
    String normalized = CommodityMappings.normalizeKey(rawKey);
    if (normalized == null) {
      return reject(SectorOutcome.INSUFFICIENT, List.of());
    }
    CommodityType matchedType = mappings.type(normalized);
    if (matchedType != null) {
      return singleResult(new CommodityKey(matchedType.group(), matchedType));
    }
    CommodityGroup matchedGroup = mappings.group(normalized);
    if (matchedGroup != null) {
      if (matchedGroup.isEconomic()) {
        return singleResult(new CommodityKey(matchedGroup, OTHER));
      }
      return reject(SectorOutcome.INSUFFICIENT, List.of());
    }
    if (isBroadBasket(normalized)) {
      return reject(SectorOutcome.INSUFFICIENT, List.of());
    }
    return reject(SectorOutcome.INSUFFICIENT,
        List.of(new UnmappedKey(CommodityMappings.TYPE_DATASET, normalized, 1.0)));
  }

  private static SectorCalculation singleResult(CommodityKey key) {
    Distribution distribution = new Distribution(CompositionKind.AGGREGATED, SectorAssignment.PROVIDER,
        SectorQuality.VALID, 1.0, 1.0, 0.0, 1.0, 0.0, 0.0, List.of(), List.of(),
        sectorWeights(EconomicSector.NON_EQUITY, SectorAssignment.PROVIDER), Map.of(key, CommodityWeight.of(1.0)));
    return new SectorCalculation(SectorOutcome.VALID, distribution, List.of(), List.of());
  }

  private static boolean isBroadBasket(String normalized) {
    if (BROAD_BASKET_EXACT.contains(normalized)) {
      return true;
    }
    for (String pattern : BROAD_BASKET_SUBSTRINGS) {
      if (normalized.contains(pattern)) {
        return true;
      }
    }
    return RICI_WORD.matcher(normalized).find();
  }

  private static Map<WeightKey, Weight> sectorWeights(EconomicSector sector, SectorAssignment assignment) {
    return Map.of(new WeightKey(SectorSleeve.HELD, sector), Weight.of(1.0, assignment));
  }

  private static void mergeCommodity(Map<CommodityKey, CommodityWeight> target, CommodityKey key, double weight,
      double grossWeight) {
    if (weight != 0.0 || grossWeight != 0.0) {
      target.merge(key, new CommodityWeight(weight, grossWeight),
          (a, b) -> new CommodityWeight(a.weight() + b.weight(), a.grossWeight() + b.grossWeight()));
    }
  }

  private static boolean hasEconomicGross(Map<CommodityKey, CommodityWeight> weights) {
    return weights.entrySet().stream()
        .anyMatch(e -> e.getKey().group().isEconomic() && e.getValue().grossWeight() > 0.0);
  }

  private static double totalGross(Map<CommodityKey, CommodityWeight> weights) {
    return weights.values().stream().mapToDouble(CommodityWeight::grossWeight).sum();
  }

  private static double unclassifiedGross(Map<CommodityKey, CommodityWeight> weights) {
    return weights.entrySet().stream().filter(e -> e.getKey().group() == UNCLASSIFIED)
        .mapToDouble(e -> e.getValue().grossWeight()).sum();
  }

  private static boolean balance(Map<CommodityKey, CommodityWeight> weights) {
    weights.values().removeIf(w -> w.weight() == 0.0 && w.grossWeight() == 0.0);
    if (weights.isEmpty()) {
      return false;
    }
    double sum = weights.values().stream().mapToDouble(CommodityWeight::weight).sum();
    if (!Double.isFinite(sum) || Math.abs(sum - 1.0) > BALANCE_TOLERANCE) {
      return false;
    }
    CommodityKey largest = weights.entrySet().stream()
        .max(Comparator.comparingDouble(e -> Math.abs(e.getValue().weight()))).orElseThrow().getKey();
    double others = weights.entrySet().stream().filter(e -> !e.getKey().equals(largest))
        .mapToDouble(e -> e.getValue().weight()).sum();
    CommodityWeight current = weights.get(largest);
    double adjusted = 1.0 - others;
    double gross = Math.max(Math.abs(adjusted), current.grossWeight());
    weights.put(largest, new CommodityWeight(adjusted, gross));
    return Math.abs(weights.values().stream().mapToDouble(CommodityWeight::weight).sum() - 1.0) <= 1e-12;
  }

  private static SectorCalculation reject(SectorOutcome outcome, List<UnmappedKey> unmapped) {
    return new SectorCalculation(outcome, null, unmapped, List.of());
  }
}
