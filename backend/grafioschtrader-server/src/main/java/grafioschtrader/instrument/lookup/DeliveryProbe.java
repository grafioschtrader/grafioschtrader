package grafioschtrader.instrument.lookup;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.IFeedConnector.FeedSupport;
import grafioschtrader.dto.ConnectorAlternativeDto;
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.types.ConnectorProbeStatus;

/**
 * Probes only the requested feeds of one security and keeps the closing prices and dividends they delivered, so that
 * they can be compared with the stored ones without a second request. An instance belongs to a single lookup.
 */
class DeliveryProbe extends ConnectorProbe {

  /** Identifies a probed address of a connector. */
  private record Address(String idConnector, String urlExtension) {
  }

  private final Set<FeedSupport> requested;
  /** Concurrent, because a probe that misses the deadline of the lookup may still deliver. */
  private final Map<Address, List<Historyquote>> histories = new ConcurrentHashMap<>();
  private final Map<Address, List<Dividend>> dividends = new ConcurrentHashMap<>();

  DeliveryProbe(Set<FeedSupport> requested) {
    this.requested = requested;
  }

  @Override
  public ConnectorAlternativeDto probe(IFeedConnector connector, FeedSupport feedSupport, Security draft,
      String urlExtension, ProbeContext context) {
    return requested.contains(feedSupport) ? super.probe(connector, feedSupport, draft, urlExtension, context)
        : failed(connector, urlExtension, ConnectorProbeStatus.NO_DATA, null);
  }

  @Override
  protected void historyDelivered(IFeedConnector connector, String urlExtension, List<Historyquote> quotes) {
    histories.put(new Address(connector.getID(), urlExtension), List.copyOf(quotes));
  }

  @Override
  protected void dividendsDelivered(IFeedConnector connector, String urlExtension, List<Dividend> delivered) {
    dividends.put(new Address(connector.getID(), urlExtension), List.copyOf(delivered));
  }

  /** The closing prices an address delivered, empty when it delivered none. */
  List<Historyquote> historyOf(ConnectorAlternativeDto alternative) {
    return histories.getOrDefault(new Address(alternative.idConnector(), alternative.urlExtension()), List.of());
  }

  /** The dividends an address delivered, empty when it delivered none. */
  List<Dividend> dividendsOf(ConnectorAlternativeDto alternative) {
    return dividends.getOrDefault(new Address(alternative.idConnector(), alternative.urlExtension()), List.of());
  }
}
