package grafioschtrader.instrument.lookup;

import java.util.ArrayList;
import java.util.List;

import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.entities.GenericConnectorFieldMapping;
import grafioschtrader.types.DateFormatType;
import grafioschtrader.types.NumberFormatType;
import grafioschtrader.types.ResponseFormatType;
import grafioschtrader.types.TickerBuildStrategy;

/**
 * Generic connector definitions built in the test, whose history endpoint reads a CSV file of date and close from a
 * local {@code FixtureHttpServer}. The request path is {@code history/<ticker>} for securities and
 * {@code fx/<from><to>} for currency pairs.
 */
final class GenericConnectorDefs {

  /** Two closing prices in the CSV format of the history endpoints. */
  static final String HISTORY_CSV = "date,close\n2026-12-01,10.5\n2026-12-02,10.7\n";

  static final String ISIN_PATTERN = "^[A-Z]{2}[A-Z0-9]{9}[0-9]$";

  private GenericConnectorDefs() {
  }

  /**
   * An activated connector with a history endpoint for securities.
   *
   * @param shortId              short id, the connector id becomes {@code gt.datafeed.<shortId>}
   * @param domainUrl            base URL of the fixture server
   * @param regexUrlPattern      URL pattern the derived extension is checked against
   * @param urlExtensionTemplate rule of the endpoint, may be null
   * @param tickerUppercase      whether the endpoint writes its ticker in capitals
   * @param geoRestrictions      exchanges the connector serves
   * @param supportedCategories  asset class categories the connector serves
   */
  static GenericConnectorDef securityDef(String shortId, String domainUrl, String regexUrlPattern,
      String urlExtensionTemplate, boolean tickerUppercase, String geoRestrictions, String supportedCategories) {
    GenericConnectorEndpoint endpoint = csvHistoryEndpoint("SECURITY", TickerBuildStrategy.URL_EXTEND,
        "history/{ticker}");
    endpoint.setTickerUppercase(tickerUppercase);
    endpoint.setUrlExtensionTemplate(urlExtensionTemplate);
    GenericConnectorDef def = def(shortId, domainUrl, endpoint);
    def.setRegexUrlPattern(regexUrlPattern);
    def.setGeoRestrictions(geoRestrictions);
    def.setSupportedCategories(supportedCategories);
    return def;
  }

  /** An activated connector for fiat currency pairs that builds its ticker from the two currencies. */
  static GenericConnectorDef currencyPairDef(String shortId, String domainUrl) {
    GenericConnectorDef def = def(shortId, domainUrl,
        csvHistoryEndpoint("CURRENCY", TickerBuildStrategy.CURRENCY_PAIR, "fx/{ticker}"));
    def.setSupportsSecurity(false);
    def.setSupportsCurrency(true);
    def.setSupportedCategories("CURRENCY_PAIR");
    return def;
  }

  private static GenericConnectorDef def(String shortId, String domainUrl, GenericConnectorEndpoint endpoint) {
    GenericConnectorDef def = new GenericConnectorDef();
    def.setShortId(shortId);
    def.setReadableName(shortId);
    def.setDomainUrl(domainUrl);
    def.setActivated(true);
    endpoint.setGenericConnectorDef(def);
    def.setEndpoints(new ArrayList<>(List.of(endpoint)));
    def.setHttpHeaders(new ArrayList<>());
    return def;
  }

  private static GenericConnectorEndpoint csvHistoryEndpoint(String instrumentType,
      TickerBuildStrategy tickerBuildStrategy, String urlTemplate) {
    GenericConnectorEndpoint endpoint = new GenericConnectorEndpoint();
    endpoint.setFeedSupport("FS_HISTORY");
    endpoint.setInstrumentType(instrumentType);
    endpoint.setUrlTemplate(urlTemplate);
    endpoint.setResponseFormat(ResponseFormatType.CSV);
    endpoint.setNumberFormat(NumberFormatType.PLAIN);
    endpoint.setDateFormatType(DateFormatType.ISO_DATE);
    endpoint.setCsvDelimiter(",");
    endpoint.setCsvSkipHeaderLines((byte) 1);
    endpoint.setTickerBuildStrategy(tickerBuildStrategy);
    endpoint.setFieldMappings(List.of(mapping(endpoint, "date", 0), mapping(endpoint, "close", 1)));
    return endpoint;
  }

  private static GenericConnectorFieldMapping mapping(GenericConnectorEndpoint endpoint, String targetField,
      int column) {
    GenericConnectorFieldMapping mapping = new GenericConnectorFieldMapping();
    mapping.setEndpoint(endpoint);
    mapping.setTargetField(targetField);
    mapping.setCsvColumnIndex((short) column);
    mapping.setRequired(true);
    return mapping;
  }
}
