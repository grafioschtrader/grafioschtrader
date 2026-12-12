package grafioschtrader.sector;

import java.util.List;
import java.util.Map;

import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorQuality;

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

  /** One identified issue after netting, with the gross size of the original rows kept for later reclassification. */
  public record Holding(Integer idEquityIssue, String issueKey, double weight, double grossWeight, String fileName,
      EconomicSector fileSector) {
  }

  /** A missing mapping, with the affected fraction of the entire fund. */
  public record UnmappedKey(String dataset, String key, double weight) {
  }

  /** An equity position for which no unique issue was found. */
  public record UnresolvedPosition(String exchange, String ticker, double weight) {
  }

  /**
   * Publishable values for the profile and its two child tables. All weights are fractions of the whole fund except
   * rawWeightSum, which records the sum of the delivered list in fractions of its original basis.
   */
  public record Distribution(CompositionKind compositionKind, SectorAssignment sectorAssignment, SectorQuality quality,
      double rawWeightSum, double grossWeight, double equityWeight, double unresolvedGrossWeight,
      double unidentifiedGrossWeight, List<Holding> holdings, Map<EconomicSector, Double> weights) {

    public Distribution {
      holdings = List.copyOf(holdings);
      weights = Map.copyOf(weights);
    }

    /** Net equity weight available for company look-through, including identified issues without a sector. */
    public double identifiedWeight() {
      return compositionKind == CompositionKind.ISSUE ? 1.0 : holdings.stream().mapToDouble(Holding::weight).sum();
    }

    /** Share of the whole fund attributable to bonds, cash and other non-equity positions. */
    public double nonEquityWeight() {
      return weights.getOrDefault(EconomicSector.NON_EQUITY, 0.0);
    }

    /** Digest of the net holdings and published weights, independent of source and publication date. */
    public String contentHash() {
      return SectorContentHash.calculate(holdings, weights);
    }
  }
}
