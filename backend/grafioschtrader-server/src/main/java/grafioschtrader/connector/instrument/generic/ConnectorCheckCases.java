package grafioschtrader.connector.instrument.generic;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import grafioschtrader.connector.instrument.generic.ConnectorDraft.InstrumentType;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.entities.Security;
import grafioschtrader.types.TickerBuildStrategy;

/**
 * A test case after it was checked, with the closing prices of GT already loaded, so that trying the endpoints needs no
 * database.
 *
 * @param security the case for endpoints of securities, null for none
 * @param currency the case for endpoints of currency pairs, null for none
 * @param fromDate first day of the history, null for as early as possible
 * @param kinds    the endpoints to try, such as {@code FS_HISTORY/SECURITY}, null for all
 */
record ConnectorCheckCases(Case security, Case currency, LocalDate fromDate, Set<String> kinds) {

  /** Cases for every feed. */
  ConnectorCheckCases(Case security, Case currency, LocalDate fromDate) {
    this(security, currency, fromDate, null);
  }

  /**
   * The instrument of one type.
   *
   * @param historyExtension URL extension of the history, may be null
   * @param intraExtension   URL extension of the last price, may be null
   * @param security         the security in GT, which also decides on the minor currency unit; may be null
   * @param currencyPair     holds the two currencies, may be null
   * @param reference        prices of GT to compare with, null for none
   */
  record Case(String historyExtension, String intraExtension, Security security, Currencypair currencyPair,
      Reference reference) {
  }

  /**
   * What GT knows about the instrument.
   *
   * @param closes           traded, positive closing prices by day
   * @param splits           splits of the security
   * @param minorUnitDivider 100 when its exchange quotes in pence or cents, otherwise 1
   */
  record Reference(Map<LocalDate, Double> closes, List<Split> splits, double minorUnitDivider) {
  }

  /** A split with the ratio of the shares after it to those before it. */
  record Split(LocalDate date, double factor) {
  }

  Case of(GenericConnectorEndpoint endpoint) {
    return InstrumentType.SECURITY.name().equals(endpoint.getInstrumentType()) ? security : currency;
  }

  /** The URL extension for an endpoint, null when there is none. */
  static String extension(Case testCase, GenericConnectorEndpoint endpoint) {
    return "FS_HISTORY".equals(endpoint.getFeedSupport()) ? testCase.historyExtension() : testCase.intraExtension();
  }

  /** Tells whether the case supplies everything the URL of the endpoint needs. */
  boolean covers(GenericConnectorEndpoint endpoint) {
    Case testCase = of(endpoint);
    if (testCase == null
        || kinds != null && !kinds.contains(endpoint.getFeedSupport() + "/" + endpoint.getInstrumentType())) {
      return false;
    }
    String template = endpoint.getUrlTemplate();
    boolean byPair = endpoint.getTickerBuildStrategy() == TickerBuildStrategy.CURRENCY_PAIR;
    boolean needsPair = byPair || template.contains("{fromCurrency}") || template.contains("{toCurrency}");
    boolean needsExtension = !byPair && template.contains("{ticker}");
    return (!needsPair || testCase.currencyPair() != null)
        && (!needsExtension || extension(testCase, endpoint) != null);
  }
}
