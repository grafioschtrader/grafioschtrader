package grafioschtrader.sector;

import java.util.List;
import java.util.Map;

import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorQuality;
import grafioschtrader.types.SectorSleeve;

/**
 * Result of assessing one source answer. Only VALID and PARTIAL carry a distribution. A rejected answer can contribute
 * diagnostics to the last attempt without replacing a previously published composition.
 */
public record SectorCalculation(SectorOutcome outcome, Distribution distribution, List<UnmappedKey> unmapped,
    List<UnresolvedPosition> unresolved) {

  public SectorCalculation {
    unmapped = List.copyOf(unmapped);
    unresolved = List.copyOf(unresolved);
  }

  /** Composite key of a published weight entry: asset class sleeve and economic sector. */
  public record WeightKey(SectorSleeve sleeve, EconomicSector sector) implements Comparable<WeightKey> {
    @Override
    public int compareTo(WeightKey other) {
      int bySleeve = Byte.compare(sleeve.getValue(), other.sleeve.getValue());
      return bySleeve != 0 ? bySleeve : Byte.compare(sector.getValue(), other.sector.getValue());
    }
  }

  /**
   * Published weight of one sleeve and sector: signed net fraction of the whole instrument, sum of absolute source
   * weights before netting, and classification origin of this entry.
   */
  public record Weight(double weight, double grossWeight, SectorAssignment sectorAssignment) {
    /** Creates an entry whose gross weight is the absolute value of its net weight. */
    public static Weight of(double weight, SectorAssignment sectorAssignment) {
      return new Weight(weight, Math.abs(weight), sectorAssignment);
    }
  }

  /** One identified issue after netting, with the gross size of the original rows kept for later reclassification. */
  public record Holding(Integer idEquityIssue, String issueKey, double weight, double grossWeight, String fileName,
      EconomicSector fileSector) {
  }

  /** Only stored holdings have an id. Metadata comes from the largest source row across both debt sleeves. */
  public record BondHolding(Integer idBondIssuer, String issuerKey, SectorSleeve sleeve, double weight,
      double grossWeight, String name, EconomicSector sector, String countryCode, Double localWeight,
      Double knownWeight) {
  }

  /** A missing mapping, with the affected fraction of the entire fund. */
  public record UnmappedKey(String dataset, String key, double weight) {
  }

  /** An equity position for which no unique issue was found. */
  public record UnresolvedPosition(String exchange, String ticker, double weight) {
  }

  /** Composite key of a published commodity weight entry: commodity group and concrete type or group remainder. */
  public record CommodityKey(CommodityGroup group, CommodityType type) implements Comparable<CommodityKey> {
    @Override
    public int compareTo(CommodityKey other) {
      int byGroup = Byte.compare(group.getValue(), other.group.getValue());
      return byGroup != 0 ? byGroup : Byte.compare(type.getValue(), other.type.getValue());
    }
  }

  /** Published weight of one commodity group and type: signed net fraction and sum of absolute source weights. */
  public record CommodityWeight(double weight, double grossWeight) {
    /** Creates an entry whose gross weight is the absolute value of its net weight. */
    public static CommodityWeight of(double weight) {
      return new CommodityWeight(weight, Math.abs(weight));
    }
  }

  /**
   * Gross share of a commodity profile covered by economic commodity groups and by concrete individual commodities,
   * expressed as fractions in {@code [0, 1]}.
   */
  public record CommodityCoverage(double groupCoverage, double typeCoverage) {
    /** Computes coverage from published commodity weights, or null when no commodity weights exist. */
    public static CommodityCoverage of(Map<CommodityKey, CommodityWeight> commodityWeights) {
      if (commodityWeights == null || commodityWeights.isEmpty()) {
        return null;
      }
      double totalGross = 0.0;
      double groupGross = 0.0;
      double typeGross = 0.0;
      for (var entry : commodityWeights.entrySet()) {
        double gross = entry.getValue().grossWeight();
        totalGross += gross;
        if (entry.getKey().group().isEconomic()) {
          groupGross += gross;
          if (entry.getKey().type() != CommodityType.OTHER) {
            typeGross += gross;
          }
        }
      }
      if (totalGross <= 0.0 || !Double.isFinite(totalGross)) {
        return new CommodityCoverage(0.0, 0.0);
      }
      return new CommodityCoverage(groupGross / totalGross, typeGross / totalGross);
    }
  }

  /**
   * Publishable values for the profile and its child tables. All weights are fractions of the whole fund except
   * rawWeightSum, which records the sum of the delivered list in fractions of its original basis.
   */
  public record Distribution(CompositionKind compositionKind, SectorAssignment sectorAssignment, SectorQuality quality,
      double rawWeightSum, double grossWeight, double equityWeight, double nonEquityWeight,
      double unresolvedGrossWeight, double unidentifiedGrossWeight, List<Holding> holdings,
      List<BondHolding> bondHoldings, Map<WeightKey, Weight> weights,
      Map<CommodityKey, CommodityWeight> commodityWeights) {

    /** Distributions without identified bond issuers or commodity weights. */
    public Distribution(CompositionKind compositionKind, SectorAssignment sectorAssignment, SectorQuality quality,
        double rawWeightSum, double grossWeight, double equityWeight, double nonEquityWeight,
        double unresolvedGrossWeight, double unidentifiedGrossWeight, List<Holding> holdings,
        Map<WeightKey, Weight> weights) {
      this(compositionKind, sectorAssignment, quality, rawWeightSum, grossWeight, equityWeight, nonEquityWeight,
          unresolvedGrossWeight, unidentifiedGrossWeight, holdings, List.of(), weights, Map.of());
    }

    /** Distributions without commodity weights. */
    public Distribution(CompositionKind compositionKind, SectorAssignment sectorAssignment, SectorQuality quality,
        double rawWeightSum, double grossWeight, double equityWeight, double nonEquityWeight,
        double unresolvedGrossWeight, double unidentifiedGrossWeight, List<Holding> holdings,
        List<BondHolding> bondHoldings, Map<WeightKey, Weight> weights) {
      this(compositionKind, sectorAssignment, quality, rawWeightSum, grossWeight, equityWeight, nonEquityWeight,
          unresolvedGrossWeight, unidentifiedGrossWeight, holdings, bondHoldings, weights, Map.of());
    }

    public Distribution {
      holdings = List.copyOf(holdings);
      bondHoldings = List.copyOf(bondHoldings);
      weights = Map.copyOf(weights);
      commodityWeights = commodityWeights == null ? Map.of() : Map.copyOf(commodityWeights);
    }

    public boolean hasHoldings() {
      return !holdings.isEmpty() || !bondHoldings.isEmpty();
    }

    /** Net equity weight available for company look-through, including identified issues without a sector. */
    public double identifiedWeight() {
      return compositionKind == CompositionKind.ISSUE ? 1.0 : holdings.stream().mapToDouble(Holding::weight).sum();
    }

    /** Gross economic group and concrete type coverage for commodity profiles, null for non-commodity profiles. */
    public CommodityCoverage commodityCoverage() {
      return CommodityCoverage.of(commodityWeights);
    }

    /** Digest of the net holdings and published weights, independent of source and publication date. */
    public String contentHash() {
      return SectorContentHash.calculate(holdings, bondHoldings, weights, commodityWeights);
    }
  }
}
