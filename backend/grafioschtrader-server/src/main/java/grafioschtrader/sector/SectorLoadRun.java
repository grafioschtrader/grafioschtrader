package grafioschtrader.sector;

import java.time.Duration;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import grafioschtrader.connector.sector.IFundCompositionConnector;
import grafioschtrader.types.SectorSource;

/** Provider limits, credentials rejected during this run and the refresh periods used for unsuccessful requests. */
public final class SectorLoadRun {
  private final int holdingsDays;
  private final int otherDays;
  private final Set<SectorSource> stopped = EnumSet.noneOf(SectorSource.class);
  private final Map<SectorSource, Long> lastRequest = new EnumMap<>(SectorSource.class);

  /**
   * Use the same instance for all securities of one load.
   *
   * @param holdingsDays refresh interval for funds with holdings
   * @param otherDays    refresh interval for funds with only aggregated sources
   */
  public SectorLoadRun(int holdingsDays, int otherDays) {
    this.holdingsDays = holdingsDays;
    this.otherDays = otherDays;
  }

  int interval(boolean holdings) {
    return holdings ? holdingsDays : otherDays;
  }

  /** Whether the provider rejected its configured credentials during this run. */
  public boolean stopped(SectorSource source) {
    return stopped.contains(source);
  }

  void stop(SectorSource source) {
    stopped.add(source);
  }

  void beforeRequest(IFundCompositionConnector connector) throws InterruptedException {
    Long previous = lastRequest.get(connector.getSectorSource());
    if (previous != null) {
      Duration delay = connector.getPause().minusNanos(System.nanoTime() - previous);
      if (delay.isPositive()) {
        Thread.sleep(delay);
      }
    }
    lastRequest.put(connector.getSectorSource(), System.nanoTime());
  }
}
