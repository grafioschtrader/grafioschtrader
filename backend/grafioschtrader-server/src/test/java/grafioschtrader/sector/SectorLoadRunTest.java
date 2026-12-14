package grafioschtrader.sector;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Decides which profiles a sector load skips, by interval and by the reset load date. */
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
}
