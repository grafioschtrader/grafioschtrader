package grafioschtrader.sector;

import java.time.Duration;
import java.time.LocalDate;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;

/** Provider limits, credentials rejected during this run and the refresh periods used for unsuccessful requests. */
public final class SectorLoadRun {
  private final int holdingsDays;
  private final int otherDays;
  private final LocalDate today;
  private final Map<SectorSource, SourceSummary> summaries = new EnumMap<>(SectorSource.class);
  private final Map<SectorSource, Long> lastRequest = new EnumMap<>(SectorSource.class);

  /** Only counts and the rejected-key flag travel to the task monitor. */
  private static final class SourceSummary {
    private int usable;
    private int failed;
    private boolean stopped;

    boolean failed() {
      return stopped || usable == 0 && failed > 0;
    }

    @Override
    public String toString() {
      return "usable=" + usable + " failed=" + failed + " stopped=" + stopped;
    }
  }

  SectorLoadRun() {
    this(GlobalParamKeyDefault.DEFAULT_SECTOR_REFRESH_FUND_HOLDINGS_DAYS,
        GlobalParamKeyDefault.DEFAULT_SECTOR_REFRESH_FUND_OTHER_DAYS);
  }

  /**
   * Use the same instance for all securities of one load.
   *
   * @param holdingsDays refresh interval for funds with holdings
   * @param otherDays    refresh interval for funds with only aggregated sources
   */
  public SectorLoadRun(int holdingsDays, int otherDays) {
    this(holdingsDays, otherDays, null);
  }

  SectorLoadRun(int holdingsDays, int otherDays, LocalDate today) {
    this.holdingsDays = holdingsDays;
    this.otherDays = otherDays;
    this.today = today;
  }

  /** A single, immediate refresh outside a scheduled load has no age gate. */
  LocalDate today() {
    return today;
  }

  int interval(boolean holdings) {
    return holdings ? holdingsDays : otherDays;
  }

  /** Whether the provider rejected its configured credentials during this run. */
  public boolean stopped(SectorSource source) {
    SourceSummary summary = summaries.get(source);
    return summary != null && summary.stopped;
  }

  void record(SectorSource source, SectorOutcome outcome, boolean stopped) {
    if (source == SectorSource.DERIVED
        || !stopped && (outcome == SectorOutcome.SKIPPED || outcome == SectorOutcome.SUPERSEDED)) {
      return;
    }
    var summary = summaries.computeIfAbsent(source, _ -> new SourceSummary());
    summary.stopped |= stopped;
    if (!stopped
        && (outcome == SectorOutcome.VALID || outcome == SectorOutcome.PARTIAL || outcome == SectorOutcome.REFUSED)) {
      summary.usable++;
    } else {
      summary.failed++;
    }
  }

  /** @return whether a source rejected its key or failed on every attempt */
  public boolean hasFailedSource() {
    return summaries.values().stream().anyMatch(SourceSummary::failed);
  }

  /** @return one diagnostic per provider queried during either phase of this run */
  public List<String> diagnostics() {
    return summaries.entrySet().stream().map(e -> e.getKey().name() + ": " + e.getValue()).toList();
  }

  void beforeRequest(SectorSource source, Duration pause) throws InterruptedException {
    Long previous = lastRequest.get(source);
    if (previous != null) {
      Duration delay = pause.minusNanos(System.nanoTime() - previous);
      if (delay.isPositive()) {
        Thread.sleep(delay);
      }
    }
    lastRequest.put(source, System.nanoTime());
  }
}
