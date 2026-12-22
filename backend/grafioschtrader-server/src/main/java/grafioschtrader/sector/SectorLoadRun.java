package grafioschtrader.sector;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.gtnet.PeerCompositionConnector;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;

/** Provider limits, credentials rejected during this run and the refresh periods used for unsuccessful requests. */
public final class SectorLoadRun {
  private final int holdingsDays;
  private final int otherDays;
  private final LocalDate today;
  private final LocalDate loadDate;
  private final Map<SectorSource, SourceSummary> summaries = new EnumMap<>(SectorSource.class);
  private final Map<SectorSource, Long> lastRequest = new EnumMap<>(SectorSource.class);
  private final List<ProductLinkNotice> productLinkNotices = new ArrayList<>();
  private Map<Integer, List<PeerCompositionConnector>> peerFunds = Map.of();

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
    this(holdingsDays, otherDays, null, null);
  }

  /**
   * @param today    day of the load, which enables the age gate
   * @param loadDate date of the last completed full load; data obtained after it is reloaded, null for none
   */
  SectorLoadRun(int holdingsDays, int otherDays, LocalDate today, LocalDate loadDate) {
    this.holdingsDays = holdingsDays;
    this.otherDays = otherDays;
    this.today = today;
    this.loadDate = loadDate;
  }

  /** A single, immediate refresh outside a scheduled load has no age gate. */
  LocalDate today() {
    return today;
  }

  int interval(boolean holdings) {
    return holdings ? holdingsDays : otherDays;
  }

  /** Data obtained after this date is reloaded even within its interval; null when nothing is reset. */
  LocalDate loadDate() {
    return loadDate;
  }

  /**
   * Whether a profile still counts as current in this load and is skipped. It is current within its interval unless it
   * was obtained after the load date, which an administrator resets to repeat the loads since then.
   *
   * @param fetched  time the profile was obtained, null for a profile never loaded
   * @param interval refresh interval in calendar days
   * @return false without an age gate, for a missing profile, an expired interval or a profile after the load date
   */
  boolean isCurrent(LocalDateTime fetched, int interval) {
    if (today == null || fetched == null) {
      return false;
    }
    LocalDate fetchedDay = fetched.toLocalDate();
    return fetchedDay.plusDays(interval).isAfter(today) && (loadDate == null || !fetchedDay.isAfter(loadDate));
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

  /**
   * Whether a source rejected its key or failed on every attempt. The GTNet peers do not count: one that is offline or
   * knows none of the instruments is no fault of this installation.
   */
  public boolean hasFailedSource() {
    return summaries.entrySet().stream()
        .anyMatch(entry -> entry.getKey() != SectorSource.GTNET && entry.getValue().failed());
  }

  /**
   * Takes over what the GTNet peers offer. The offers belong to this run, so overlapping loads cannot see each other's.
   *
   * @param offers one connector per usable offer by fund, in the order to ask them
   */
  void setPeerFunds(Map<Integer, List<PeerCompositionConnector>> offers) {
    peerFunds = Map.copyOf(offers);
  }

  /** @return the offers of the peers for one fund, empty for every fund outside a load */
  List<PeerCompositionConnector> peerFunds(Integer idSecuritycurrency) {
    return peerFunds.getOrDefault(idSecuritycurrency, List.of());
  }

  /** Collects a fund whose product link no longer leads to the fund; the messages are sent after the run. */
  void addProductLinkNotice(ProductLinkNotice notice) {
    productLinkNotices.add(notice);
  }

  /** @return the funds of this run whose creators are told about a product link the issuer no longer knows */
  List<ProductLinkNotice> productLinkNotices() {
    return List.copyOf(productLinkNotices);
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
