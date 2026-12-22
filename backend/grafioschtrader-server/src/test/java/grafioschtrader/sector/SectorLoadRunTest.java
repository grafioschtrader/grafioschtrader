package grafioschtrader.sector;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;

/** Which profiles a sector load skips, when it counts as failed and which instruments its diagnostics name. */
class SectorLoadRunTest {
  private static final LocalDate TODAY = LocalDate.of(2026, 12, 14);
  private static final LocalDateTime FETCHED = LocalDateTime.of(2026, 12, 13, 18, 54);

  @Test
  @DisplayName("Within its interval and not after the load date a profile is skipped, otherwise it is reloaded")
  void intervalAndLoadDate() {
    var withoutDate = new SectorLoadRun(7, 30, TODAY, null);
    assertThat(withoutDate.isCurrent(FETCHED, 7)).isTrue();
    assertThat(withoutDate.isCurrent(FETCHED, 1)).isFalse();

    var completedLoad = new SectorLoadRun(7, 30, TODAY, LocalDate.of(2026, 12, 13));
    assertThat(completedLoad.isCurrent(FETCHED, 7)).isTrue();

    var resetLoad = new SectorLoadRun(7, 30, TODAY, LocalDate.of(2026, 12, 12));
    assertThat(resetLoad.isCurrent(FETCHED, 7)).isFalse();
    assertThat(resetLoad.isCurrent(LocalDateTime.of(2026, 12, 12, 23, 0), 7)).isTrue();
  }

  @Test
  @DisplayName("A refresh outside a load and a profile never loaded are always due")
  void noAgeGate() {
    assertThat(new SectorLoadRun(7, 30).isCurrent(FETCHED, 7)).isFalse();
    assertThat(new SectorLoadRun(7, 30, TODAY, null).isCurrent(null, 7)).isFalse();
  }

  @Test
  @DisplayName("An instrument unknown to its source does not fail the load, a source with nothing but failures does")
  void unknownInstrumentIsNoFailure() {
    var run = new SectorLoadRun(7, 30);
    run.record(SectorSource.FINDB, SectorOutcome.NOT_FOUND, false, "US75102F1057", null);
    run.record(SectorSource.ISHARES, SectorOutcome.VALID, false, "IE00B4L5Y983", null);
    run.record(SectorSource.ISHARES, SectorOutcome.TRANSIENT_FAILURE, false, "IE00B5V87390", "HTTP 500");
    assertThat(run.hasFailedSource()).isFalse();
    assertThat(run.diagnostics()).containsExactly("FINDB: usable=0 notFound=1 failed=0 stopped=false",
        "ISHARES: usable=1 notFound=0 failed=1 stopped=false", "ISHARES failed: IE00B5V87390 (HTTP 500)",
        "FINDB notFound: US75102F1057");

    run.record(SectorSource.EULERPOOL, SectorOutcome.TRANSIENT_FAILURE, false, "US75102F1057", "HTTP 503");
    assertThat(run.hasFailedSource()).isTrue();
  }

  @Test
  @DisplayName("Diagnostics name a limited number of instruments and only count those not in public use")
  void namedInstruments() {
    var run = new SectorLoadRun(7, 30);
    run.record(SectorSource.FINDB, SectorOutcome.NOT_FOUND, false, null, null);
    for (int i = 10; i < 22; i++) {
      run.record(SectorSource.FINDB, SectorOutcome.NOT_FOUND, false, "XNYS:T" + i, null);
    }
    assertThat(run.diagnostics()).containsExactly("FINDB: usable=0 notFound=13 failed=0 stopped=false",
        "FINDB notFound: XNYS:T10, XNYS:T11, XNYS:T12, XNYS:T13, XNYS:T14, XNYS:T15, XNYS:T16, XNYS:T17, XNYS:T18, "
            + "XNYS:T19, +2 more, 1 not public");
  }
}
