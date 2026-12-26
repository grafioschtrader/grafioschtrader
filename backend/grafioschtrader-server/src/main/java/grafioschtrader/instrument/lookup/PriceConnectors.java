package grafioschtrader.instrument.lookup;

import java.util.List;

import grafioschtrader.connector.instrument.IFeedConnector.FeedSupport;
import grafioschtrader.dto.ConnectorAlternativeDto;
import grafioschtrader.entities.Historyquote;

/**
 * The connectors that delivered prices of a stored security.
 *
 * @param history  the history connectors with everything they delivered
 * @param intraday the intraday connectors
 */
public record PriceConnectors(List<HistoryConnector> history, List<ConnectorAlternativeDto> intraday) {

  /** A history connector with the prices it delivered, in the order of the connector. */
  public record HistoryConnector(ConnectorAlternativeDto connector, List<Historyquote> quotes) {
  }

  /** An address of a connector that another source names for a security, e.g. another GTNet instance. */
  public record KnownAddress(FeedSupport feedSupport, String idConnector, String urlExtension) {
  }
}
