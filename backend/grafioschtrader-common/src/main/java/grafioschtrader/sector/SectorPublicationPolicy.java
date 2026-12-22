package grafioschtrader.sector;

import java.time.LocalDate;
import java.util.Objects;

import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.sector.SectorCalculation.CommodityCoverage;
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
    case EULERPOOL -> kind == CompositionKind.HOLDINGS ? 4 : 6;
    case SIX -> 4;
    // The holdings of a peer follow every local list of holdings and precede all aggregated weights.
    case GTNET -> kind == CompositionKind.HOLDINGS ? 5 : 8;
    case JUST_ETF -> 6;
    case YAHOO, EXTRA_ETF -> 7;
    case DERIVED -> 9;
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
        && !distribution.hasHoldings() && distribution.weights().entrySet().stream()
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
    return decide(current, hasHoldings, source, asOf, next, cutoff, null);
  }

  /**
   * Applies the publication rules with the stored gross coverage for an undated commodity candidate. The caller reads
   * the coverage under the same lock as the current profile.
   */
  public static Decision decide(SecuritySectorProfile current, boolean hasHoldings, SectorSource source, LocalDate asOf,
      Distribution next, LocalDate cutoff, CommodityCoverage coverage) {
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
    if (!stale && (losesHoldings || hasHoldings && !next.hasHoldings() || previous != null && asOf == null)) {
      return Decision.KEEP;
    }
    if (asOf == null && coverage != null) {
      CommodityCoverage candidate = next.commodityCoverage();
      if (candidate == null) {
        return Decision.NEXT;
      }
      if (stale) {
        if (candidate.groupCoverage() <= 0 || candidate.groupCoverage() < coverage.groupCoverage()
            || candidate.typeCoverage() < coverage.typeCoverage()) {
          return Decision.NEXT;
        }
      } else {
        return undatedCommodity(current, coverage, source, next, candidate);
      }
    }
    if (Objects.equals(current.getContentHash(), next.contentHash())
        && current.getCompositionKind() == next.compositionKind()) {
      return Objects.equals(previous, asOf) ? confirmed(current.getSource(), source) : Decision.METADATA;
    }
    if (Objects.equals(previous, asOf)
        && rank(source, next.compositionKind()) > rank(current.getSource(), current.getCompositionKind())) {
      return Decision.KEEP;
    }
    return Decision.REPLACE;
  }

  /**
   * The same content at the same date. A peer must not renew the age of a local composition, which is passed on to
   * other peers with that age, while a local source takes over what so far came from a peer.
   */
  private static Decision confirmed(SectorSource current, SectorSource candidate) {
    boolean fromPeer = current == SectorSource.GTNET;
    if (fromPeer == (candidate == SectorSource.GTNET)) {
      return Decision.FETCHED;
    }
    return fromPeer ? Decision.METADATA : Decision.KEEP;
  }

  /** A coarser answer from an earlier provider must allow the current provider to refresh its own data. */
  private static Decision undatedCommodity(SecuritySectorProfile current, CommodityCoverage coverage,
      SectorSource source, Distribution next, CommodityCoverage candidate) {
    int comparison = Double.compare(candidate.groupCoverage(), coverage.groupCoverage());
    if (comparison == 0) {
      comparison = Double.compare(candidate.typeCoverage(), coverage.typeCoverage());
    }
    int priority = Integer.compare(rank(source, next.compositionKind()),
        rank(current.getSource(), current.getCompositionKind()));
    if (comparison < 0) {
      return priority < 0 ? Decision.NEXT : Decision.KEEP;
    }
    if (comparison == 0 && priority > 0) {
      return Decision.KEEP;
    }
    if (current.getCompositionKind() == next.compositionKind()
        && Objects.equals(current.getContentHash(), next.contentHash())) {
      return source == current.getSource() ? Decision.FETCHED : Decision.METADATA;
    }
    return Decision.REPLACE;
  }
}
