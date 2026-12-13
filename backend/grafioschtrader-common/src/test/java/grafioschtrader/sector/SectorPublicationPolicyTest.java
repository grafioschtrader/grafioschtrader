package grafioschtrader.sector;

import static grafioschtrader.sector.SectorPublicationPolicy.Decision.FETCHED;
import static grafioschtrader.sector.SectorPublicationPolicy.Decision.KEEP;
import static grafioschtrader.sector.SectorPublicationPolicy.Decision.METADATA;
import static grafioschtrader.sector.SectorPublicationPolicy.Decision.NEXT;
import static grafioschtrader.sector.SectorPublicationPolicy.Decision.REPLACE;
import static grafioschtrader.sector.SectorPublicationPolicy.decide;
import static grafioschtrader.types.SectorSource.EULERPOOL;
import static grafioschtrader.types.SectorSource.ISHARES;
import static grafioschtrader.types.SectorSource.YAHOO;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.sector.SectorCalculation.Distribution;
import grafioschtrader.sector.SectorCalculation.Holding;
import grafioschtrader.sector.SectorCalculation.Weight;
import grafioschtrader.sector.SectorCalculation.WeightKey;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorQuality;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.SectorSource;

/** Decision table for publication dates, source priority and loss of company coverage. */
class SectorPublicationPolicyTest {
  private static final LocalDate DATE = LocalDate.of(2026, 9, 30);
  private static final LocalDate CUTOFF = DATE.minusDays(120);
  private static final Distribution PARTIAL = new Distribution(CompositionKind.HOLDINGS, SectorAssignment.CANONICAL,
      SectorQuality.PARTIAL, 1, 1, 1, 0, 0.25, 0.25, List.of(new Holding(1, "CH0012032048", 0.75, 0.75, null, null)),
      Map.of(new WeightKey(SectorSleeve.EQUITIES, EconomicSector.HEALTH_CARE),
          Weight.of(0.75, SectorAssignment.CANONICAL),
          new WeightKey(SectorSleeve.EQUITIES, EconomicSector.UNCLASSIFIED),
          Weight.of(0.25, SectorAssignment.CANONICAL)));
  private static final Distribution VALID = new Distribution(CompositionKind.AGGREGATED, SectorAssignment.PROVIDER,
      SectorQuality.VALID, 1, 1, 1, 0, 0, 0, List.of(),
      Map.of(new WeightKey(SectorSleeve.HELD, EconomicSector.ENERGY), Weight.of(1.0, SectorAssignment.PROVIDER)));

  @Test
  @DisplayName("A partial issuer list wins before a complete aggregate, unless its date disqualifies it")
  void preferCompanies() {
    var current = profile(YAHOO, DATE, VALID);
    assertEquals(REPLACE, decide(current, false, ISHARES, DATE, PARTIAL, CUTOFF));
    assertEquals(NEXT, decide(current, false, ISHARES, DATE.minusDays(1), PARTIAL, CUTOFF));
    assertEquals(METADATA, decide(current, false, YAHOO, DATE.plusDays(1), VALID, CUTOFF));
    assertEquals(FETCHED, decide(current, false, YAHOO, DATE, VALID, CUTOFF));
    assertEquals(NEXT, decide(null, false, ISHARES, CUTOFF.minusDays(1), PARTIAL, CUTOFF));
    assertEquals(REPLACE, decide(null, false, ISHARES, CUTOFF, PARTIAL, CUTOFF));
  }

  @Test
  @DisplayName("Protect a known date and company coverage through the last day of validity")
  void protectDatedHoldings() {
    var current = profile(ISHARES, CUTOFF, PARTIAL);
    assertEquals(KEEP, decide(current, true, YAHOO, DATE, VALID, CUTOFF));
    assertEquals(KEEP, decide(current, true, ISHARES, null, PARTIAL, CUTOFF));
    assertEquals(REPLACE, decide(current, true, YAHOO, null, VALID, CUTOFF.plusDays(1)));
    assertEquals(REPLACE, decide(current, true, EULERPOOL, DATE, VALID, CUTOFF.plusDays(1)));
    var empty = new Distribution(CompositionKind.HOLDINGS, SectorAssignment.CANONICAL, SectorQuality.PARTIAL, 1, 1, 1,
        0, 1, 1, List.of(), Map.of(new WeightKey(SectorSleeve.HELD, EconomicSector.UNCLASSIFIED),
            Weight.of(1.0, SectorAssignment.CANONICAL)));
    var candidate = new SectorCalculation(SectorOutcome.PARTIAL, empty, List.of(), List.of());
    assertEquals(SectorOutcome.INSUFFICIENT, SectorPublicationPolicy.assess(candidate).outcome());
  }

  @Test
  @DisplayName("Bond holdings need an attributable weight and stay protected even without equity holdings")
  void pureDebt() {
    var unknown = debt(EconomicSector.UNCLASSIFIED);
    var rejected = SectorPublicationPolicy.assess(new SectorCalculation(SectorOutcome.PARTIAL, unknown,
        List.of(new SectorCalculation.UnmappedKey("bondSector", "Corporate", 1)), List.of()));
    assertEquals(SectorOutcome.INSUFFICIENT, rejected.outcome());
    assertEquals(1, rejected.unmapped().size());
    assertEquals(NEXT, decide(null, false, ISHARES, DATE, rejected.distribution(), CUTOFF));
    var debt = debt(EconomicSector.SOVEREIGN);
    assertEquals(SectorOutcome.VALID, SectorPublicationPolicy
        .assess(new SectorCalculation(SectorOutcome.VALID, debt, List.of(), List.of())).outcome());
    var current = profile(ISHARES, CUTOFF, debt);
    assertEquals(KEEP, decide(current, false, YAHOO, DATE, VALID, CUTOFF));
    assertEquals(REPLACE, decide(current, false, YAHOO, DATE, VALID, CUTOFF.plusDays(1)));
  }

  private static Distribution debt(EconomicSector sector) {
    boolean unknown = sector == EconomicSector.UNCLASSIFIED;
    return new Distribution(CompositionKind.HOLDINGS, SectorAssignment.PROVIDER,
        unknown ? SectorQuality.PARTIAL : SectorQuality.VALID, 1, 1, 0, 1, unknown ? 1 : 0, 0, List.of(),
        Map.of(new WeightKey(SectorSleeve.FIXED_INCOME, sector), Weight.of(1, SectorAssignment.PROVIDER)));
  }

  @Test
  @DisplayName("A correction at equal dates must come from the same or a higher ranked source")
  void corrections() {
    var current = profile(EULERPOOL, null, VALID);
    current.setContentHash("a".repeat(64));
    assertEquals(KEEP, decide(current, false, YAHOO, null, VALID, CUTOFF));
    assertEquals(REPLACE, decide(current, false, EULERPOOL, null, VALID, CUTOFF));
    current.setAsOfDate(DATE);
    assertEquals(REPLACE, decide(current, false, ISHARES, DATE, PARTIAL, CUTOFF));
    assertEquals(KEEP, decide(current, false, YAHOO, DATE, VALID, CUTOFF));
    assertEquals(NEXT, decide(current, false, YAHOO, null, null, CUTOFF));
  }

  @Test
  @DisplayName("Automatic refresh respects a manual decision and cannot resurrect a withdrawn one")
  void manualDecision() {
    for (SectorSource source : List.of(SectorSource.MANUAL, SectorSource.HOLDINGS_FILE)) {
      assertEquals(KEEP, decide(profile(source, null, VALID), false, ISHARES, DATE, PARTIAL, CUTOFF));
    }
    assertEquals(NEXT, decide(null, false, ISHARES, null, null, CUTOFF));
  }

  private SecuritySectorProfile profile(SectorSource source, LocalDate date, Distribution distribution) {
    var profile = new SecuritySectorProfile();
    profile.setSource(source);
    profile.setAsOfDate(date);
    profile.setCompositionKind(distribution.compositionKind());
    profile.setContentHash(distribution.contentHash());
    return profile;
  }
}
