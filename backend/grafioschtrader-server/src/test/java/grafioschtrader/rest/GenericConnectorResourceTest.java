package grafioschtrader.rest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.client.RestTestClient;

import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.entities.GenericConnectorFieldMapping;
import grafioschtrader.types.DateFormatType;
import grafioschtrader.types.NumberFormatType;
import grafioschtrader.types.ResponseFormatType;
import grafioschtrader.types.TickerBuildStrategy;

/**
 * The URL extension rule of a generic connector endpoint through the REST API, saved by a user who is not an
 * administrator: it is refused at an endpoint it does not apply to, it can be added to an endpoint that has already
 * delivered data, and the one-way flag of such an endpoint cannot be reset by the request.
 */
@TestMethodOrder(OrderAnnotation.class)
@TestInstance(Lifecycle.PER_CLASS)
class GenericConnectorResourceTest extends BaseIntegrationTest {

  private static final String SHORT_ID = "itrulegen";

  @Autowired
  private JdbcTemplate jdbcTemplate;

  @Autowired
  private MessageSource messageSource;

  private Integer idGenericConnector;

  @BeforeAll
  void setUp() {
    RestTestHelper.inizializeUserTokens(restTestClient, jwtTokenHandler);
    removeLeftover();
  }

  /** Removes a definition left behind by an earlier, failed run. */
  private void removeLeftover() {
    List<Integer> ids = jdbcTemplate.queryForList(
        "SELECT id_generic_connector FROM generic_connector_def WHERE short_id = ?", Integer.class, SHORT_ID);
    for (Integer id : ids) {
      jdbcTemplate.update("DELETE m FROM generic_connector_field_mapping m JOIN generic_connector_endpoint e "
          + "ON e.id_endpoint = m.id_endpoint WHERE e.id_generic_connector = ?", id);
      jdbcTemplate.update("DELETE FROM generic_connector_endpoint WHERE id_generic_connector = ?", id);
      jdbcTemplate.update("DELETE FROM generic_connector_http_header WHERE id_generic_connector = ?", id);
      jdbcTemplate.update("DELETE FROM generic_connector_def WHERE id_generic_connector = ?", id);
    }
  }

  @Test
  @Order(1)
  @DisplayName("A URL extension rule at a currency endpoint is refused")
  void ruleAtCurrencyEndpointRefused() {
    GenericConnectorEndpoint currency = endpoint("FS_HISTORY", "CURRENCY", TickerBuildStrategy.CURRENCY_PAIR);
    currency.setUrlExtensionTemplate("{isin}");
    GenericConnectorDef def = def(List.of(currency));
    def.setSupportsCurrency(true);

    String body = authenticatedClient(RestTestHelper.USER).post().uri(RequestGTMappings.GENERIC_CONNECTOR_MAP).body(def)
        .exchange().expectStatus().isBadRequest().expectBody(String.class).returnResult().getResponseBody();

    assertThat(body).containsAnyOf(message(Locale.ENGLISH), message(Locale.GERMAN));
    assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM generic_connector_def WHERE short_id = ?",
        Integer.class, SHORT_ID)).isZero();
  }

  @Test
  @Order(2)
  @DisplayName("The creator adds a rule to a used endpoint; the request cannot reset the used flag")
  void ruleAddedToUsedEndpoint() {
    GenericConnectorDef created = authenticatedClient(RestTestHelper.USER).post()
        .uri(RequestGTMappings.GENERIC_CONNECTOR_MAP)
        .body(def(List.of(endpoint("FS_HISTORY", "SECURITY", TickerBuildStrategy.URL_EXTEND),
            endpoint("FS_INTRA", "SECURITY", TickerBuildStrategy.URL_EXTEND))))
        .exchange().expectStatus().isOk().expectBody(GenericConnectorDef.class).returnResult().getResponseBody();
    idGenericConnector = created.getIdGenericConnector();
    // One endpoint has delivered data, the other not, so the definition still belongs to its creator
    jdbcTemplate.update("UPDATE generic_connector_endpoint SET ever_used_successfully = 1 "
        + "WHERE id_generic_connector = ? AND feed_support = 'FS_HISTORY'", idGenericConnector);

    GenericConnectorDef stored = authenticatedClient(RestTestHelper.USER).get()
        .uri(RequestGTMappings.GENERIC_CONNECTOR_MAP + "/{id}", idGenericConnector).exchange().expectStatus().isOk()
        .expectBody(GenericConnectorDef.class).returnResult().getResponseBody();
    GenericConnectorEndpoint history = stored.getEndpoints().stream()
        .filter(e -> "FS_HISTORY".equals(e.getFeedSupport())).findFirst().orElseThrow();
    history.setUrlExtensionTemplate(" {isin} ");
    history.setEverUsedSuccessfully(false);

    authenticatedClient(RestTestHelper.USER).put().uri(RequestGTMappings.GENERIC_CONNECTOR_MAP).body(stored).exchange()
        .expectStatus().isOk();

    Map<String, Object> row = jdbcTemplate.queryForMap(
        "SELECT url_extension_template, ever_used_successfully "
            + "FROM generic_connector_endpoint WHERE id_generic_connector = ? AND feed_support = 'FS_HISTORY'",
        idGenericConnector);
    assertThat(row.get("url_extension_template")).isEqualTo("{isin}");
    // The driver maps TINYINT(1) to Boolean
    assertThat(row.get("ever_used_successfully")).isEqualTo(Boolean.TRUE);
  }

  @Test
  @Order(3)
  @DisplayName("The creator deletes the definition")
  void deleteDefinition() {
    authenticatedClient(RestTestHelper.USER).delete()
        .uri(RequestGTMappings.GENERIC_CONNECTOR_MAP + "/{id}", idGenericConnector).exchange().expectStatus()
        .isNoContent();
    assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM generic_connector_def WHERE short_id = ?",
        Integer.class, SHORT_ID)).isZero();
  }

  @Test
  @Order(4)
  @DisplayName("The short ID of a programmed connector is refused, because its API key would go to the new address")
  void shortIdOfOtherProviderRefused() {
    GenericConnectorDef def = def(List.of(endpoint("FS_HISTORY", "SECURITY", TickerBuildStrategy.URL_EXTEND)));
    def.setShortId("finnhub");
    def.setNeedsApiKey(true);

    String body = authenticatedClient(RestTestHelper.USER).post().uri(RequestGTMappings.GENERIC_CONNECTOR_MAP).body(def)
        .exchange().expectStatus().isBadRequest().expectBody(String.class).returnResult().getResponseBody();

    assertThat(body).containsAnyOf(reservedMessage(Locale.ENGLISH), reservedMessage(Locale.GERMAN));
    assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM generic_connector_def WHERE short_id = 'finnhub'",
        Integer.class)).isZero();
  }

  @Test
  @Order(5)
  @DisplayName("A user who is not an administrator cannot create an activated connector")
  void activationOfNewConnectorIgnored() {
    GenericConnectorDef def = def(List.of(endpoint("FS_HISTORY", "SECURITY", TickerBuildStrategy.URL_EXTEND)));
    def.setActivated(true);
    try {
      for (String nickname : List.of(RestTestHelper.USER, RestTestHelper.ALLEDIT)) {
        GenericConnectorDef created = authenticatedClient(nickname).post().uri(RequestGTMappings.GENERIC_CONNECTOR_MAP)
            .body(def).exchange().expectStatus().isOk().expectBody(GenericConnectorDef.class).returnResult()
            .getResponseBody();
        assertThat(created.isActivated()).as(nickname).isFalse();
        assertThat(jdbcTemplate.queryForObject("SELECT activated FROM generic_connector_def WHERE short_id = ?",
            Boolean.class, SHORT_ID)).as(nickname).isFalse();
        removeLeftover();
      }
    } finally {
      removeLeftover();
    }
  }

  @Test
  @Order(6)
  @DisplayName("Only an administrator reaches the exchange of definitions over GTNet")
  void gtNetExchangeNeedsAdministrator() {
    String path = RequestGTMappings.GENERIC_CONNECTOR_MAP;
    for (String nickname : List.of(RestTestHelper.USER, RestTestHelper.ALLEDIT)) {
      var client = authenticatedClient(nickname);
      assertRefused(nickname, client.get().uri(path + "/1/gtnetoffer"));
      assertRefused(nickname, client.post().uri(path + "/1/gtnetoffer").body(Map.of("offered", true)));
      assertRefused(nickname, client.get().uri(path + "/gtnet"));
      assertRefused(nickname, client.post().uri(path + "/gtnet/check").body(Map.of()));
      assertRefused(nickname, client.post().uri(path + "/gtnet").body(Map.of()));
      assertRefused(nickname, client.put().uri(path + "/gtnet/1").body(Map.of()));
    }
    var admin = authenticatedClient(RestTestHelper.ADMIN);
    admin.get().uri(path + "/2147483647/gtnetoffer").exchange().expectStatus().isNotFound();
    assertThat(admin.post().uri(path + "/gtnet").body(Map.of()).exchange().expectStatus().isBadRequest()
        .expectBody(String.class).returnResult().getResponseBody()).contains("definition");
  }

  /** A refused request counts as a security breach, and too many of them would lock the user of the other tests out. */
  private void assertRefused(String nickname, RestTestClient.RequestHeadersSpec<?> request) {
    String breaches = "security_breach_count FROM user WHERE nickname = ?";
    Integer before = jdbcTemplate.queryForObject("SELECT " + breaches, Integer.class, nickname);
    try {
      request.exchange().expectStatus().isUnauthorized();
    } finally {
      jdbcTemplate.update("UPDATE user SET security_breach_count = ? WHERE nickname = ?", before, nickname);
    }
  }

  private String reservedMessage(Locale locale) {
    return messageSource.getMessage("gt.connector.def.short.id.reserved", new Object[] { "finnhub" }, locale);
  }

  private String message(Locale locale) {
    return messageSource.getMessage("gt.connector.url.extension.template.not.applicable", null, locale);
  }

  private static GenericConnectorDef def(List<GenericConnectorEndpoint> endpoints) {
    GenericConnectorDef def = new GenericConnectorDef();
    def.setShortId(SHORT_ID);
    def.setReadableName("Integration test URL extension rule");
    def.setDomainUrl("https://example.org/");
    def.setRegexUrlPattern("^[A-Z]{2}[A-Z0-9]{9}[0-9]$");
    def.setEndpoints(new ArrayList<>(endpoints));
    def.setHttpHeaders(new ArrayList<>());
    return def;
  }

  private static GenericConnectorEndpoint endpoint(String feedSupport, String instrumentType,
      TickerBuildStrategy tickerBuildStrategy) {
    GenericConnectorEndpoint endpoint = new GenericConnectorEndpoint();
    endpoint.setFeedSupport(feedSupport);
    endpoint.setInstrumentType(instrumentType);
    endpoint.setUrlTemplate("data/{ticker}.csv");
    endpoint.setResponseFormat(ResponseFormatType.CSV);
    endpoint.setNumberFormat(NumberFormatType.PLAIN);
    endpoint.setDateFormatType(DateFormatType.ISO_DATE);
    endpoint.setCsvDelimiter(",");
    endpoint.setTickerBuildStrategy(tickerBuildStrategy);
    List<GenericConnectorFieldMapping> mappings = new ArrayList<>();
    mappings.add(mapping("date", 0));
    mappings.add(mapping("close", 1));
    endpoint.setFieldMappings(mappings);
    return endpoint;
  }

  private static GenericConnectorFieldMapping mapping(String targetField, int column) {
    GenericConnectorFieldMapping mapping = new GenericConnectorFieldMapping();
    mapping.setTargetField(targetField);
    mapping.setSourceExpression(targetField);
    mapping.setCsvColumnIndex((short) column);
    mapping.setRequired(true);
    return mapping;
  }
}
