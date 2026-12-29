package grafioschtrader.instrument.lookup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import grafiosch.entities.MultilanguageString;
import grafioschtrader.connector.instrument.generic.GenericConnectorHttp;
import grafioschtrader.connector.instrument.generic.GenericFeedConnector;
import grafioschtrader.connector.securitysearch.FixtureHttpServer;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.entities.GenericConnectorFieldMapping;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.DateFormatType;
import grafioschtrader.types.JsonDataStructure;
import grafioschtrader.types.NumberFormatType;
import grafioschtrader.types.ResponseFormatType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TickerBuildStrategy;
import tools.jackson.databind.json.JsonMapper;

/**
 * Exercises the seeded request templates against a loopback server using synthetic valuations and recorded listings.
 */
class CashChTest {
  static final String ISIN = "CH0000001237";
  static final String KEY = "123-393-1";
  static final String HISTORY = """
      {"data":{"integration":{"solid":{"chart":{"timeserie":{"listingKey":"123-393-1","isin":"CH0000001237",
      "prices":[{"date":"2025-02-03T00:00:00Z","close":123.45}]}}}}}}
      """;
  static final String QUOTE = """
      {"data":{"quoteList":{"quoteList":{"edges":[{"node":{"instrumentKey":"123-393-1","isin":"CH0000001237",
      "market":"SWF","mCur":"CHF","lval":123.45,"lvalDatetime":"2025-02-03T01:00:00+01:00"}}]}}}}
      """;
  static final String PATH = "/_/api/graphql/prod";
  private static final LocalDate DAY = LocalDate.of(2025, 2, 3);

  private static String migration() {
    return migration("V0_41_0__sector_classification_and_yahoo_cboe_bzx_code.sql",
        "CREATE OR REPLACE PROCEDURE SeedCashChFund");
  }

  /** The section that opened the connector for all securities and replaced its help text. */
  private static String extension() {
    return migration("V0_41_1__instrument_defect_cause.sql", "SECTION-BEGIN cashch_all_securities");
  }

  private static String migration(String script, String start) {
    try (var sql = CashChTest.class.getResourceAsStream("/db/migration/" + script)) {
      return new String(sql.readAllBytes(), StandardCharsets.UTF_8).split(start)[1];
    } catch (IOException ex) {
      throw new UncheckedIOException(ex);
    }
  }

  static GenericFeedConnector connector(FixtureHttpServer server) {
    var def = GenericConnectorDefs.securityDef("cashch", server.baseUrl().replaceFirst("/$", ""),
        extension().split("regex_url_pattern = '")[1].split("'")[0], "{valorCH}-393-1", false, null,
        extension().split("supported_categories = '")[1].split("'")[0]);
    var history = def.getEndpoints().getFirst();
    var intra = new GenericConnectorEndpoint();
    intra.setGenericConnectorDef(def);
    intra.setFeedSupport("FS_INTRA");
    intra.setInstrumentType("SECURITY");
    intra.setTickerBuildStrategy(TickerBuildStrategy.URL_EXTEND);
    intra.setUrlExtensionTemplate(history.getUrlExtensionTemplate());
    def.getEndpoints().add(intra);
    for (var endpoint : def.getEndpoints()) {
      String template = migration().lines().map(String::strip)
          .filter(line -> line.startsWith("'" + PATH) && line.contains(endpoint == history ? "GetChart" : "GetQuotes"))
          .findFirst().orElseThrow();
      endpoint.setUrlTemplate(template.split("'")[1]);
      endpoint.setResponseFormat(ResponseFormatType.JSON);
      endpoint.setNumberFormat(NumberFormatType.PLAIN);
    }
    history.setDateFormatType(DateFormatType.PATTERN);
    history.setDateFormatPattern("yyyy-MM-dd['T'HH:mm:ssX]");
    history.setJsonDataStructure(JsonDataStructure.ARRAY_OF_OBJECTS);
    history.setJsonDataPath("data.integration.solid.chart.timeserie.prices");
    history.setFieldMappings(fields(history, field(history, "date", "date"), field(history, "close", "close")));
    intra.setDateFormatType(DateFormatType.ISO_DATE_TIME);
    intra.setJsonDataStructure(JsonDataStructure.SINGLE_OBJECT);
    intra.setJsonDataPath("data.quoteList.quoteList.edges.0.node");
    intra.setFieldMappings(fields(intra, field(intra, "last", "lval"), field(intra, "timestamp", "lvalDatetime")));
    return new GenericFeedConnector(def, null, GenericConnectorHttp.withLoopback());
  }

  /** Adds the optional fields of the migration to the required ones. */
  private static List<GenericConnectorFieldMapping> fields(GenericConnectorEndpoint endpoint,
      GenericConnectorFieldMapping... required) {
    var fields = new ArrayList<>(List.of(required));
    var row = Pattern
        .compile("SELECT '" + endpoint.getFeedSupport() + "'(?: AS \\w+)?, '(\\w+)'(?: AS \\w+)?, '(\\w+)'")
        .matcher(extension());
    while (row.find()) {
      var mapping = field(endpoint, row.group(1), row.group(2));
      mapping.setRequired(false);
      fields.add(mapping);
    }
    return fields;
  }

  private static GenericConnectorFieldMapping field(GenericConnectorEndpoint endpoint, String target, String source) {
    var mapping = new GenericConnectorFieldMapping();
    mapping.setEndpoint(endpoint);
    mapping.setTargetField(target);
    mapping.setSourceExpression(source);
    mapping.setRequired(true);
    return mapping;
  }

  static Stockexchange market() {
    var market = new Stockexchange();
    market.setCountryCode("CH");
    return market;
  }

  private Security fund() {
    var fund = new Security();
    fund.setAssetClass(
        new Assetclass(AssetclassType.EQUITIES, SpecialInvestmentInstruments.MUTUAL_FUND, "Fund", "Fund"));
    fund.setIsin(ISIN);
    fund.setCurrency("CHF");
    fund.setStockexchange(market());
    fund.setUrlHistoryExtend(KEY);
    fund.setUrlIntraExtend(KEY);
    return fund;
  }

  @Test
  void seededRequestsAndUtcTime() throws Exception {
    try (var server = new FixtureHttpServer()) {
      var connector = connector(server);
      var security = fund();
      server.status(PATH, 200, HISTORY);
      var quotes = connector.getEodSecurityHistory(security, DAY, DAY);
      assertEquals(1, quotes.size());
      assertEquals(DAY, quotes.getFirst().getDate());
      assertEquals(123.45, quotes.getFirst().getClose());
      server.status(PATH, 200, QUOTE);
      security.setSPrevClose(100d);
      security.setSChangePercentage(1d);
      connector.updateSecurityLastPrice(security);
      assertEquals(123.45, security.getSLast());
      assertEquals(DAY.atStartOfDay(), security.getSTimestamp());
      assertTrue(security.getIntradayUpdateTime().isAfter(security.getSTimestamp()));
      assertNull(security.getSPrevClose());
      assertNull(security.getSChangePercentage());
      assertEquals(2, server.requests().size());
      for (String request : server.requests()) {
        String decoded = URLDecoder.decode(request, StandardCharsets.UTF_8);
        assertTrue(decoded.startsWith(PATH + "?query=query Get"));
        assertFalse(decoded.contains("@api"));
        var variables = JsonMapper.builder().build().readTree(decoded.split("&variables=")[1]);
        if (variables.has("id")) {
          assertEquals(KEY, variables.get("id").asString());
          assertEquals(DAY.toString(), variables.get("from").asString());
          assertEquals(DAY.toString(), variables.get("to").asString());
        } else {
          assertEquals(KEY, variables.get("listingKeys").asString());
        }
      }
      server.status(PATH, 200, QUOTE.replace("01:00:00+01:00", "15:10:00-02:00"));
      var result = connector.testEndpoint("FS_INTRA", "SECURITY", KEY, null, null, null, null);
      assertEquals("2025-02-03T17:10:00Z", result.getParsedRows().getFirst().get("timestamp"));
      connector.updateSecurityLastPrice(security);
      connector.updateSecurityLastPrice(security);
      assertEquals(DAY.atTime(17, 10), security.getSTimestamp());
      security.setUrlIntraExtend("456-393-1");
      assertNull(security.getSQuoteTime());
      assertThrows(IllegalArgumentException.class, () -> connector.updateSecurityLastPrice(security));
    }
  }

  @Test
  void overlappingHistoryPreservesGapsAndRejectsDuplicateDays() throws Exception {
    try (var server = new FixtureHttpServer()) {
      var connector = connector(server);
      var security = fund();
      String full = HISTORY.replace("}]", "},{\"date\":\"2025-02-05\",\"close\":124.55}]");
      server.status(PATH, 200, full);
      var quotes = connector.getEodSecurityHistory(security, DAY, DAY.plusDays(2));
      assertEquals(2, quotes.size());
      assertEquals(DAY.plusDays(2), quotes.getLast().getDate());
      server.status(PATH, 200, HISTORY);
      var partial = connector.getEodSecurityHistory(security, DAY, DAY.plusDays(1));
      assertEquals(1, partial.size());
      assertEquals(quotes.getFirst().getClose(), partial.getFirst().getClose());
      server.status(PATH, 200, full.replace("2025-02-05", "2025-02-03"));
      assertThrows(IllegalArgumentException.class, () -> connector.getEodSecurityHistory(security, DAY, DAY));
    }
  }

  @Test
  void genericJsonWithoutTimestampUsesFetchTimeAndRequiresPrices() throws Exception {
    try (var server = new FixtureHttpServer()) {
      var def = connector(server).getConnectorDef();
      def.setShortId("fixture");
      var intra = def.getEndpoints().getLast();
      intra.setFieldMappings(List.of(field(intra, "last", "lval")));
      var connector = new GenericFeedConnector(def, null, GenericConnectorHttp.withLoopback());
      var security = fund();
      security.setIntradayTimes(DAY.atStartOfDay(), DAY.atStartOfDay());
      server.status(PATH, 200, QUOTE);
      connector.updateSecurityLastPrice(security);
      assertNull(security.getSQuoteTime());
      assertTrue(security.getSTimestamp().isAfter(DAY.atStartOfDay()));
      server.status(PATH, 200, QUOTE.replace("123.45", "null"));
      assertThrows(IllegalArgumentException.class, () -> connector.updateSecurityLastPrice(security));
      server.status(PATH, 200, HISTORY.replace("123.45", "null"));
      assertThrows(IllegalArgumentException.class, () -> connector.getEodSecurityHistory(security, DAY, DAY));
    }
  }

  private static Security security(String isin, String currency, String mic, String key) {
    var security = new Security();
    security.setAssetClass(
        new Assetclass(AssetclassType.EQUITIES, SpecialInvestmentInstruments.DIRECT_INVESTMENT, "Share", "Aktie"));
    security.setIsin(isin);
    security.setCurrency(currency);
    var exchange = new Stockexchange();
    exchange.setMic(mic);
    exchange.setTimeZone("Europe/Zurich");
    exchange.setTimeClose(LocalTime.of(17, 40));
    security.setStockexchange(exchange);
    security.setUrlHistoryExtend(key);
    security.setUrlIntraExtend(key);
    return security;
  }

  /** Answers of cash.ch for Medacta (SIX) and Apple (Nasdaq), recorded on 2026-12-26; Apple comes without an ISIN. */
  @Test
  void exchangeListingsDeliverDailyValues() throws Exception {
    LocalDate day = LocalDate.of(2026, 12, 23);
    try (var server = new FixtureHttpServer()) {
      var connector = connector(server);
      var medacta = security("CH0468525222", "CHF", "XSWX", "46852522-4-1");
      server.status(PATH, 200, """
          {"data":{"integration":{"solid":{"chart":{"timeserie":{"listingKey":"46852522-4-1","name":"Medacta Grp Rg",
          "isin":"CH0468525222","prices":[{"close":105.2,"open":105.8,"volume":11643,"high":106.2,"low":105,
          "date":"2026-12-23T00:00:00Z"}]}}}}}}""");
      var quote = connector.getEodSecurityHistory(medacta, day, day).getFirst();
      assertEquals(105.2, quote.getClose());
      assertEquals(105.8, quote.getOpen());
      assertEquals(106.2, quote.getHigh());
      assertEquals(105d, quote.getLow());
      assertEquals(11643L, quote.getVolume());
      String share = """
          {"data":{"quoteList":{"quoteList":{"edges":[{"node":{"instrumentKey":"46852522-4-1","isin":"CH0468525222",
          "mName":"Medacta Grp Rg","mCur":"CHF","market":"SWX","lval":"105.2","lvalDatetime":"2026-12-23T16:31:44Z",
          "dayBefore":"105.4","iNetVperprVPr":"-0.189753","high":"106.2","low":"105"}}]}}}}""";
      server.status(PATH, 200, share);
      connector.updateSecurityLastPrice(medacta);
      assertEquals(105.2, medacta.getSLast());
      assertEquals(105.4, medacta.getSPrevClose());
      assertEquals(-0.19, medacta.getSChangePercentage());
      assertEquals(106.2, medacta.getSHigh());
      for (Security wrong : List.of(security("CH0468525222", "USD", "XSWX", "46852522-4-1"),
          security("CH0038863350", "CHF", "XSWX", "46852522-4-1"),
          security("CH0468525222", "CHF", "XSWX", "46852522-393-1"),
          security("DE0008404005", "CHF", "XSWX", "46852522-4-1"))) {
        assertThrows(IllegalArgumentException.class, () -> connector.updateSecurityLastPrice(wrong));
      }

      var apple = security("US0378331005", "USD", "XNAS", "908440-67-333");
      apple.setSHigh(1d);
      server.status(PATH, 200, """
          {"data":{"quoteList":{"quoteList":{"edges":[{"node":{"instrumentKey":"908440-67-333","isin":null,
          "mName":"Apple Rg","mCur":"USD","market":"NMS","lval":"345.67","lvalDatetime":"2026-12-24T22:00:10Z",
          "dayBefore":"345.67","iNetVperprVPr":null,"high":null,"low":null}}]}}}}""");
      connector.updateSecurityLastPrice(apple);
      assertEquals(345.67, apple.getSLast());
      assertNull(apple.getSPrevClose());
      assertNull(apple.getSHigh());
      server.status(PATH, 200, """
          {"data":{"integration":{"solid":{"chart":{"timeserie":{"listingKey":"908440-67-333","name":null,"isin":null,
          "prices":[]}}}}}}""");
      assertThrows(IllegalArgumentException.class, () -> connector.getEodSecurityHistory(apple, day, day));
    }
  }

  @Test
  void runningTradingDayHasNoClosingPrice() throws Exception {
    LocalDate today = ZonedDateTime.now(ZoneOffset.UTC).toLocalDate();
    try (var server = new FixtureHttpServer()) {
      var share = security("CH0468525222", "CHF", "XSWX", "46852522-4-1");
      share.getStockexchange().setTimeZone("UTC");
      server.status(PATH, 200,
          HISTORY.replace(KEY, "46852522-4-1").replace(ISIN, "CH0468525222").replace("2025-02-03", today.toString()));
      share.getStockexchange().setTimeClose(LocalTime.MAX);
      assertTrue(connector(server).getEodSecurityHistory(share, today, today).isEmpty());
      share.getStockexchange().setTimeClose(LocalTime.MIN);
      assertEquals(1, connector(server).getEodSecurityHistory(share, today, today).size());
    }
  }

  @Test
  void refusesPricesForAnInstrumentThatWouldSendThem() throws Exception {
    try (var server = new FixtureHttpServer()) {
      var connector = connector(server);
      var security = fund();
      server.status(PATH, 200, HISTORY);
      security.setGtNetHistoricalRecv(true);
      security.setGtNetLastpriceSend(true);
      assertEquals(1, connector.getEodSecurityHistory(security, DAY, DAY).size());
      connector.getConnectorDef().setGtNetSendAllowed(false);
      server.requests().clear();
      assertThrows(IllegalArgumentException.class, () -> connector.getEodSecurityHistory(security, DAY, DAY));
      assertThrows(IllegalArgumentException.class, () -> connector.updateSecurityLastPrice(security));
      assertTrue(server.requests().isEmpty());
      security.setGtNetLastpriceSend(false);
      assertEquals(1, connector.getEodSecurityHistory(security, DAY, DAY).size());
    }
  }

  @Test
  void invalidQuoteLeavesPreviousNavAndBothTimesIntact() {
    try (var server = new FixtureHttpServer()) {
      var connector = connector(server);
      var security = fund();
      security.setSLast(99d);
      LocalDateTime fetch = DAY.plusDays(2).atStartOfDay();
      security.setIntradayTimes(fetch, DAY.atStartOfDay());
      for (String response : List.of("{}", QUOTE.replace(KEY, "124-393-1"), QUOTE.replace(ISIN, "CH0023406561"),
          QUOTE.replace("CHF", "USD"), QUOTE.replace("SWF", "SWX"), QUOTE.replace("123.45", "null"),
          QUOTE.replace("123.45", "0"), QUOTE.replace("123.45", "\"NaN\""), QUOTE.replace("lvalDatetime", "missing"),
          QUOTE.replace("2025-02-03", "2025-02-02"), QUOTE.replace("+01:00", ""),
          QUOTE.replace("\"data\"", "\"errors\":[{}],\"data\""),
          "{\"data\":{\"quoteList\":{\"quoteList\":{\"edges\":[]}}}}")) {
        server.status(PATH, 200, response);
        assertThrows(Exception.class, () -> connector.updateSecurityLastPrice(security), response);
        assertEquals(99d, security.getSLast());
        assertEquals(fetch, security.getIntradayUpdateTime());
        assertEquals(DAY.atStartOfDay(), security.getSTimestamp());
      }
      server.status(PATH, 503, QUOTE);
      assertThrows(Exception.class, () -> connector.updateSecurityLastPrice(security));
      security.setIdConnectorIntra("gt.datafeed.other");
      assertNull(security.getSQuoteTime());
    }
  }

  @Test
  void emptyWindowIsValidOnlyForTheRequestedFund() throws Exception {
    try (var server = new FixtureHttpServer()) {
      var connector = connector(server);
      var security = fund();
      server.status(PATH, 200, HISTORY.replaceFirst("\\[.*\\]", "[]"));
      assertTrue(connector.getEodSecurityHistory(security, DAY, DAY).isEmpty());
      for (String response : List.of(HISTORY.replace(KEY, "124-393-1"), HISTORY.replace("\"" + ISIN + "\"", "null"),
          HISTORY.replace("prices", "missing"), HISTORY.replace("123.45", "null"), HISTORY.replace("123.45", "-1"),
          HISTORY.replace("123.45", "\"Infinity\""), HISTORY.replace("2025-02-03", "2025-02-04"),
          HISTORY.replace("00:00:00Z", "12:00:00Z"), HISTORY.replace("}]", "},{\"date\":\"2025-02-03\"}]"))) {
        server.status(PATH, 200, response);
        assertThrows(IllegalArgumentException.class, () -> connector.getEodSecurityHistory(security, DAY, DAY),
            response);
        assertFalse(connector.testEndpoint("FS_HISTORY", "SECURITY", KEY, DAY, DAY, null, null).isSuccess());
      }
    }
  }

  @Test
  void helpIncludesLimitAndOnlyTheRelevantSection() {
    try (var server = new FixtureHttpServer()) {
      var connector = connector(server);
      for (String language : List.of("de", "en")) {
        String help = extension().split("SET t.text = '")[language.equals("de") ? 1 : 2].split("'\\R")[0];
        assertTrue(help.length() <= 2000);
        connector.getConnectorDef().setDescriptionNLS(new MultilanguageString("en", help));
        var description = connector.getDescription();
        String limit = language.equals("de") ? "10 Jahre" : "10 years";
        assertTrue(description.historicalDescription.contains(limit));
        assertFalse(description.intraDescription.contains(limit));
        for (String example : List.of("2340656-393-1", "46852522-4-1", "322646-44-814")) {
          assertTrue(description.historicalDescription.contains(example));
          assertTrue(description.intraDescription.contains(example));
        }
        assertFalse(description.intraDescription.contains("[intra]"));
      }
    }
  }
}
