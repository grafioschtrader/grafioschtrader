package grafioschtrader.instrument.lookup;

import java.util.List;
import java.util.stream.Stream;

import grafioschtrader.connector.instrument.IFeedConnector.FeedSupport;
import grafioschtrader.dto.ConnectorAlternativeDto;
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.types.ConnectorProbeStatus;

/**
 * The connectors that delivered data of a stored security. A feed that was not requested has none.
 *
 * @param history  the history connectors with everything they delivered
 * @param intraday the intraday connectors
 * @param dividend the dividend connectors with everything they delivered
 * @param unansweredHistory  number of history connectors that failed or did not answer in time. Whether they deliver
 *                           something is unknown
 * @param unansweredDividend number of dividend connectors that failed or did not answer in time
 */
public record DeliveringConnectors(List<HistoryConnector> history, List<ConnectorAlternativeDto> intraday,
    List<DividendConnector> dividend, int unansweredHistory, int unansweredDividend) {

  /** The same connectors and further intraday connectors after them. */
  public DeliveringConnectors withIntraday(List<ConnectorAlternativeDto> further) {
    return new DeliveringConnectors(history, Stream.concat(intraday.stream(), further.stream()).toList(), dividend,
        unansweredHistory, unansweredDividend);
  }

  /** Counts the connectors of which nobody knows whether they deliver something. */
  static int unanswered(Stream<ConnectorAlternativeDto> alternatives) {
    return (int) alternatives.filter(a -> a.probeStatus() == ConnectorProbeStatus.REQUEST_FAILED
        || a.probeStatus() == ConnectorProbeStatus.TIMEOUT).count();
  }

  /** A history connector with the prices it delivered, in the order of the connector. */
  public record HistoryConnector(ConnectorAlternativeDto connector, List<Historyquote> quotes) {
  }

  /** A dividend connector with the dividends of the last years it delivered. */
  public record DividendConnector(ConnectorAlternativeDto connector, List<Dividend> dividends) {
  }

  /** An address of a connector that another source names for a security, e.g. another GTNet instance. */
  public record KnownAddress(FeedSupport feedSupport, String idConnector, String urlExtension) {
  }
}
