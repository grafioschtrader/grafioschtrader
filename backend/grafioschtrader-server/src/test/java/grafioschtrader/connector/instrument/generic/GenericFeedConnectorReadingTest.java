package grafioschtrader.connector.instrument.generic;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.GlobalConstants;
import grafioschtrader.connector.instrument.generic.ProviderServer.Answer;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.entities.GenericConnectorFieldMapping;
import grafioschtrader.entities.GenericConnectorHttpHeader;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.types.DateFormatType;
import grafioschtrader.types.EndpointOption;
import grafioschtrader.types.HtmlExtractMode;
import grafioschtrader.types.JsonDataStructure;
import grafioschtrader.types.NumberFormatType;
import grafioschtrader.types.ResponseFormatType;
import grafioschtrader.types.SpecialInvestmentInstruments;

/** How a generic connector asks a provider and what it stores from the answer. */
class GenericFeedConnectorReadingTest {

  private static final LocalDate FROM = LocalDate.of(2026, 12, 1);
  private static final LocalDate TO = LocalDate.of(2026, 12, 4);

  private final ProviderServer provider = new ProviderServer();

  @AfterEach
  void close() {
    provider.close();
  }

  @Test
  @DisplayName("Closing prices alone are converted from pence, also without open, high and low")
  void minorUnitWithoutOpenHighLow() throws Exception {
    provider.answerJson("[{\"d\":\"2026-12-01\",\"c\":250},{\"d\":\"2026-12-02\",\"c\":260}]");
    GenericConnectorDef def = def(jsonHistory("h?t={ticker}"));
    def.setGbxDividerEnabled(true);

    List<Historyquote> quotes = connector(def).getEodSecurityHistory(london(), FROM, TO);

    assertThat(quotes).extracting(Historyquote::getClose).containsExactly(2.5, 2.6);
    assertThat(quotes).extracting(Historyquote::getOpen).containsOnlyNulls();
  }

  @Test
  @DisplayName("A pattern with a time reads the response, while the URL uses another placeholder")
  void patternWithTimeOnlyInResponse() throws Exception {
    provider.answerJson("[{\"d\":\"20261201220000\",\"c\":10}]");
    GenericConnectorEndpoint endpoint = jsonHistory("h?from={fromUnixMs}&y={toYear}");
    endpoint.setDateFormatType(DateFormatType.PATTERN);
    endpoint.setDateFormatPattern("yyyyMMddHHmmss");

    assertThat(connector(def(endpoint)).getEodSecurityHistory(london(), FROM, TO)).extracting(Historyquote::getDate)
        .containsExactly(FROM);
    assertThat(provider.requested().getFirst()).matches("/h\\?from=\\d{13}&y=2026");
  }

  @Test
  @DisplayName("Unix placeholders are filled for the last price as well")
  void unixPlaceholdersOfIntraday() {
    provider.answerJson("{\"last\": 12.5}");
    GenericConnectorEndpoint endpoint = endpoint("FS_INTRA", "q?from={fromUnix}&to={toUnixMs}", mapping("last", 0));
    endpoint.setJsonDataStructure(JsonDataStructure.SINGLE_OBJECT);

    assertThat(probe(def(endpoint)).intraday()).containsEntry("last", 12.5);
    assertThat(provider.requested().getFirst()).matches("/q\\?from=\\d{10}&to=\\d{13}");
  }

  @Test
  @DisplayName("A CSV row without its closing price is left out instead of getting the price zero")
  void csvRowWithoutClose() {
    provider.answer(_ -> new Answer(200, "text/csv",
        "date,close\n2026-12-01,10.5\n2026-12-02\n2026-12-03,\n2026-12-04,n/a\nTotal,3\n2026-12-04,10.7\n", 0));
    GenericConnectorEndpoint endpoint = endpoint("FS_HISTORY", "h", mapping("date", 0), mapping("close", 1));
    endpoint.setResponseFormat(ResponseFormatType.CSV);

    EndpointProbe probe = probe(def(endpoint));

    assertThat(probe.failure()).isNull();
    assertThat(probe.usable()).extracting(Historyquote::getClose).containsExactly(10.5, 10.7);
    assertThat(probe.droppedRows()).isEqualTo(4);
  }

  @Test
  @DisplayName("A CSV or HTML answer without the last price is an error, not an empty quote")
  void intradayWithoutLast() {
    GenericConnectorEndpoint csv = endpoint("FS_INTRA", "q", mapping("last", 3));
    csv.setResponseFormat(ResponseFormatType.CSV);
    provider.answer(_ -> new Answer(200, "text/csv", "symbol,last\nABC,10\n", 0));
    assertThat(probe(def(csv)).failure()).hasMessageContaining("Incomplete");

    GenericConnectorEndpoint html = html("(\\d+) CHF");
    provider.answer(_ -> new Answer(200, "text/html", "<p class='p'>no price</p>", 0));
    assertThat(probe(def(html)).failure()).hasMessageContaining("Incomplete");
  }

  @Test
  @DisplayName("The rows of the provider stay visible beside those that remain after the endpoint options")
  void deliveredAndUsableRows() {
    provider.answerJson("""
        [{"d":"2026-12-04","c":1},{"d":"2026-12-05","c":2},{"d":"2026-12-04","c":3}]""");
    GenericConnectorEndpoint endpoint = jsonHistory("h");
    endpoint.setEndpointOptions(EnumSet.of(EndpointOption.SKIP_WEEKEND_DATA, EndpointOption.REMOVE_DUPLICATE_DATES));

    EndpointProbe probe = probe(def(endpoint));

    assertThat(probe.delivered()).hasSize(3);
    assertThat(probe.usable()).extracting(Historyquote::getClose).containsExactly(1.0);
  }

  @Test
  @DisplayName("The test of an endpoint shows both ends of a long history and all rows of a short one")
  void endsOfALongHistory() {
    provider.answerJson(dailyRows(450));
    GenericConnectorTestResult result = testHistory();
    assertThat(result.getParsedRowCount()).isEqualTo(450);
    assertThat(result.getParsedRows()).hasSize(200).extracting(row -> row.get("date")).doesNotHaveDuplicates()
        .startsWith(FROM.toString()).endsWith(FROM.plusDays(449).toString());

    provider.answerJson(dailyRows(200));
    assertThat(testHistory().getParsedRows()).hasSize(200).extracting(row -> row.get("date")).doesNotHaveDuplicates();
  }

  private GenericConnectorTestResult testHistory() {
    return connector(def(jsonHistory("h"))).testEndpoint("FS_HISTORY", "SECURITY", "ABC", FROM, TO, null, null);
  }

  private static String dailyRows(int days) {
    return IntStream.range(0, days).mapToObj(day -> "{\"d\":\"" + FROM.plusDays(day) + "\",\"c\":10}")
        .collect(Collectors.joining(",", "[", "]"));
  }

  @Test
  @DisplayName("A header of the definition replaces the default instead of being sent beside it")
  void ownUserAgent() {
    provider.answerJson("[]");
    GenericConnectorDef def = def(jsonHistory("h"));
    var header = new GenericConnectorHttpHeader();
    header.setHeaderName("user-agent");
    header.setHeaderValue("Reader");
    def.setHttpHeaders(new ArrayList<>(List.of(header)));

    probe(def);
    assertThat(provider.lastHeader("User-agent")).containsExactly("Reader");
    probe(def(jsonHistory("h")));
    assertThat(provider.lastHeader("User-agent")).containsExactly(GlobalConstants.USER_AGENT_HTTPCLIENT);
  }

  @Test
  @DisplayName("A response is read up to the maximum size; a larger one is not requested a second time")
  void maximumSize() {
    String body = "[{\"d\":\"2026-12-01\",\"c\":10}]";
    provider.answerJson(body);
    GenericConnectorDef def = def(jsonHistory("h"));

    assertThat(probe(def, body.length()).usable()).hasSize(1);
    assertThat(probe(def, body.length() - 1).failure()).isInstanceOf(BodyTooLargeException.class);
    assertThat(provider.requested()).hasSize(2);
  }

  @Test
  @DisplayName("An expression with excessive backtracking ends when its thread is interrupted")
  void runawayExpression() throws Exception {
    provider.answer(_ -> new Answer(200, "text/html", "<p class='p'>" + "a".repeat(40) + "</p>", 0));
    GenericConnectorDef def = def(html("^(a*)*\\1b$"));
    var probe = new EndpointProbe[1];
    Thread thread = Thread.ofVirtual().start(() -> probe[0] = probe(def));

    assertThat(thread.join(Duration.ofMillis(1500))).as("still running").isFalse();
    thread.interrupt();

    assertThat(thread.join(Duration.ofSeconds(2))).as("ended").isTrue();
    assertThat(probe[0].failure()).hasMessageContaining("takes too long");
  }

  private EndpointProbe probe(GenericConnectorDef def) {
    return probe(def, GenericConnectorHttp.MAX_BODY_BYTES);
  }

  private EndpointProbe probe(GenericConnectorDef def, long maxBodyBytes) {
    GenericConnectorEndpoint endpoint = def.getEndpoints().getFirst();
    var connector = new GenericFeedConnector(def, null,
        GenericConnectorHttp.withLoopback().withMaxBodyBytes(maxBodyBytes));
    return connector.probe(endpoint, "ABC", FROM, TO, null, null);
  }

  private static GenericFeedConnector connector(GenericConnectorDef def) {
    return new GenericFeedConnector(def, null, GenericConnectorHttp.withLoopback());
  }

  private GenericConnectorDef def(GenericConnectorEndpoint... endpoints) {
    var def = new GenericConnectorDef();
    def.setShortId("fixture");
    def.setReadableName("Fixture");
    def.setDomainUrl(provider.baseUrl());
    def.setEndpoints(new ArrayList<>(Arrays.asList(endpoints)));
    return def;
  }

  private static GenericConnectorEndpoint jsonHistory(String urlTemplate) {
    GenericConnectorEndpoint endpoint = endpoint("FS_HISTORY", urlTemplate, mapping("date", 0), mapping("close", 1));
    endpoint.getFieldMappings().get(0).setSourceExpression("d");
    endpoint.getFieldMappings().get(1).setSourceExpression("c");
    endpoint.setJsonDataStructure(JsonDataStructure.ARRAY_OF_OBJECTS);
    return endpoint;
  }

  private static GenericConnectorEndpoint html(String regex) {
    GenericConnectorEndpoint endpoint = endpoint("FS_INTRA", "q", mapping("last", 0));
    endpoint.getFieldMappings().getFirst().setSourceExpression("1");
    endpoint.setResponseFormat(ResponseFormatType.HTML);
    endpoint.setHtmlExtractMode(HtmlExtractMode.REGEX_GROUPS);
    endpoint.setHtmlCssSelector("p.p");
    endpoint.setHtmlExtractRegex(regex);
    return endpoint;
  }

  private static GenericConnectorEndpoint endpoint(String feedSupport, String urlTemplate,
      GenericConnectorFieldMapping... mappings) {
    var endpoint = new GenericConnectorEndpoint();
    endpoint.setFeedSupport(feedSupport);
    endpoint.setInstrumentType("SECURITY");
    endpoint.setUrlTemplate(urlTemplate);
    endpoint.setResponseFormat(ResponseFormatType.JSON);
    endpoint.setNumberFormat(NumberFormatType.PLAIN);
    endpoint.setDateFormatType(DateFormatType.ISO_DATE);
    endpoint.setFieldMappings(new ArrayList<>(Arrays.asList(mappings)));
    return endpoint;
  }

  private static GenericConnectorFieldMapping mapping(String target, int column) {
    var mapping = new GenericConnectorFieldMapping();
    mapping.setTargetField(target);
    mapping.setSourceExpression(target);
    mapping.setCsvColumnIndex((short) column);
    mapping.setRequired(true);
    return mapping;
  }

  private static Security london() {
    var assetclass = new Assetclass();
    assetclass.setSpecialInvestmentInstrument(SpecialInvestmentInstruments.DIRECT_INVESTMENT);
    var stockexchange = new Stockexchange();
    stockexchange.setMic("XLON");
    var security = new Security();
    security.setUrlHistoryExtend("ABC");
    security.setCurrency("GBP");
    security.setAssetClass(assetclass);
    security.setStockexchange(stockexchange);
    return security;
  }
}
