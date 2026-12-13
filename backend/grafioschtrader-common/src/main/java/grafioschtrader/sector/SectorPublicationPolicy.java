package grafioschtrader.sector;

import java.time.LocalDate;
import java.util.Objects;

import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.sector.SectorCalculation.Distribution;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;

/** Source order and replacement rules shared by the loader and the publication transaction. */
public final class SectorPublicationPolicy {

  private SectorPublicationPolicy() {
  }

  /** NEXT permits another provider. KEEP protects the current profile against a usable but inferior answer. */
  public enum Decision {
    NEXT, KEEP, FETCHED, METADATA, REPLACE
  }

  /**
   * The same provider may supply both holdings and an aggregated fallback.
   *
   * @param source source of the composition
   * @param kind   granularity of the answer
   * @return selection order, lowest first
   */
  public static int rank(SectorSource source, CompositionKind kind) {
    return switch (source) {
    case MANUAL, HOLDINGS_FILE, PROXY -> 0;
    case ISHARES -> 1;
    case XTRACKERS -> 2;
    case SPDR, INVESCO, VANECK, AMUNDI, LANDG -> 3;
    case EULERPOOL -> kind == CompositionKind.HOLDINGS ? 4 : 5;
    case YAHOO -> 6;
    case DERIVED -> 7;
    default -> throw new IllegalArgumentException("No fund composition for " + source);
    };
  }

  /**
   * @param profile current publication or null on first load
   * @return whether automatic refresh must leave this decision untouched
   */
  public static boolean protectedProfile(SecuritySectorProfile profile) {
    return profile != null
        && (profile.getSource() == SectorSource.MANUAL || profile.getSource() == SectorSource.HOLDINGS_FILE);
  }

  /**
   * @param candidate calculation including diagnostics of unknown positions
   * @return an insufficient result if the file identifies neither a holding nor attributable asset weight
   */
  public static SectorCalculation assess(SectorCalculation candidate) {
    Distribution distribution = candidate.distribution();
    if (distribution != null && distribution.compositionKind() == CompositionKind.HOLDINGS
        && distribution.holdings().isEmpty() && distribution.weights().entrySet().stream()
            .noneMatch(e -> e.getKey().sector() != EconomicSector.UNCLASSIFIED && e.getValue().weight() != 0.0)) {
      return new SectorCalculation(SectorOutcome.INSUFFICIENT, null, candidate.unmapped(), candidate.unresolved());
    }
    return candidate;
  }

  /**
   * Compares one answer in source order with the published profile. A partial list with identified holdings outranks an
   * aggregate even if the aggregate would improve sector coverage.
   *
   * @param current     last successful publication, null on first load
   * @param hasHoldings whether it resolves companies, including offsetting positions with zero net weight
   * @param source      candidate source
   * @param asOf        effective date of the candidate or null
   * @param next        calculated candidate, null for an unsuccessful attempt
   * @param cutoff      oldest acceptable effective date
   * @return action to apply under the configuration lock
   */
  public static Decision decide(SecuritySectorProfile current, boolean hasHoldings, SectorSource source, LocalDate asOf,
      Distribution next, LocalDate cutoff) {
    if (protectedProfile(current)) {
      return Decision.KEEP;
    }
    LocalDate previous = current == null ? null : current.getAsOfDate();
    if (next == null || asOf != null && (asOf.isBefore(cutoff) || previous != null && asOf.isBefore(previous))) {
      return Decision.NEXT;
    }
    if (current == null) {
      return Decision.REPLACE;
    }
    boolean stale = previous != null && previous.isBefore(cutoff);
    boolean losesHoldings = current.getCompositionKind() == CompositionKind.HOLDINGS
        && next.compositionKind() == CompositionKind.AGGREGATED;
    if (!stale && (losesHoldings || hasHoldings && next.holdings().isEmpty() || previous != null && asOf == null)) {
      return Decision.KEEP;
    }
    if (Objects.equals(current.getContentHash(), next.contentHash())
        && current.getCompositionKind() == next.compositionKind()) {
      return Objects.equals(previous, asOf) ? Decision.FETCHED : Decision.METADATA;
    }
    if (Objects.equals(previous, asOf)
        && rank(source, next.compositionKind()) > rank(current.getSource(), current.getCompositionKind())) {
      return Decision.KEEP;
    }
    return Decision.REPLACE;
  }
}
