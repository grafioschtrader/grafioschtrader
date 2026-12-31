package grafioschtrader.connector.instrument.generic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.stream.Collectors;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import grafiosch.entities.User;
import grafiosch.exceptions.LimitEntityTransactionException;
import grafiosch.service.EntityLimitService;
import grafioschtrader.GlobalConstants;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.ComparisonStatus;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.FindingCode;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.NotCheckedReason;
import grafioschtrader.connector.instrument.generic.ConnectorCheckResult.Verdict;
import grafioschtrader.connector.instrument.generic.ConnectorDraftException.Reason;
import grafioschtrader.connector.instrument.generic.ProviderServer.Answer;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Example;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.GenericConnectorDefJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.rest.BaseIntegrationTest;

/**
 * The parts of a check that need the database: the prices of an instrument, the short ids in use and the daily budget.
 * It never writes a price; the user of the checks is only a number, so nothing but the counters of this class remains
 * to be removed.
 */
@TestInstance(Lifecycle.PER_CLASS)
class ConnectorDraftCheckServiceTest extends BaseIntegrationTest {

  private static final String CURRENCY_DRAFT = """
      {"shortId": "%s", "domainUrl": "%s", "endpoints": [{"feedSupport": "FS_HISTORY", "instrumentType": "CURRENCY",
       "urlTemplate": "h/{fromCurrency}{toCurrency}", "responseFormat": "JSON",
       "jsonDataStructure": "ARRAY_OF_OBJECTS", "options": ["SKIP_WEEKEND_DATA"],
       "fieldMappings": [{"targetField": "date", "source": "d"}, {"targetField": "close", "source": "c"}]}]}""";

  @Autowired
  private ConnectorDraftValidator validator;
  @Autowired
  private GenericConnectorApiKeys apiKeys;
  @Autowired
  private GenericConnectorDefJpaRepository connectorDefs;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private CurrencypairJpaRepository currencypairs;
  @Autowired
  private HistoryquoteJpaRepository historyquotes;
  @Autowired
  private SecuritysplitJpaRepository securitysplits;
  @Autowired
  private ConnectorCheckBudget budget;
  @Autowired
  private EntityLimitService entityLimitService;
  @Autowired
  private JdbcTemplate jdbcTemplate;

  private final ProviderServer provider = new ProviderServer();
  private ConnectorDraftCheckService service;
  private User user;
  private Integer idPair;
  private LocalDate lastQuote;

  @BeforeAll
  void setUp() {
    user = new User();
    user.setIdUser(jdbcTemplate.queryForObject("SELECT id_user FROM user WHERE nickname = 'alledit'", Integer.class));
    user.setIdTenant(
        jdbcTemplate.queryForObject("SELECT id_tenant FROM user WHERE nickname = 'alledit'", Integer.class));
    // The pair with the most prices of the last years in the test database
    idPair = jdbcTemplate.queryForObject("""
        SELECT h.id_securitycurrency FROM historyquote h JOIN currencypair c USING (id_securitycurrency)
        WHERE h.create_type = 0 AND WEEKDAY(h.date) < 5
        GROUP BY h.id_securitycurrency ORDER BY COUNT(*) DESC LIMIT 1""", Integer.class);
    lastQuote = jdbcTemplate.queryForObject("SELECT MAX(date) FROM historyquote WHERE id_securitycurrency = ?",
        LocalDate.class, idPair);
    service = service(Duration.ofSeconds(30));
    setLimit(3);
  }

  @AfterEach
  void removeCounters() {
    jdbcTemplate.update("DELETE FROM user_entity_change_count WHERE id_user = ? AND entity_name = ?", user.getIdUser(),
        LimitKeyConfig.ENTITY_NAME_CONNECTOR_DRAFT_CHECK);
  }

  @AfterAll
  void tearDown() {
    provider.close();
    removeLimit();
  }

  @Test
  @DisplayName("A currency pair is compared with its prices in the database")
  void comparesCurrencyPair() {
    provider.answerJson(pricesOfPair(1));
    ConnectorCheckResult same = check("cmp", Map.of("currency", Map.of("idSecuritycurrency", idPair)));
    assertThat(same.endpoints().getFirst().comparison().status()).as(same.endpoints().getFirst().findings().toString())
        .isEqualTo(ComparisonStatus.MATCH);

    provider.answerJson(pricesOfPair(1.05));
    ConnectorCheckResult other = check("cmp", Map.of("currency", Map.of("idSecuritycurrency", idPair)));
    assertThat(other.endpoints().getFirst().findings()).extracting(ConnectorCheckResult.Finding::code)
        .contains(FindingCode.PRICE_FACTOR);
    assertThat(counted()).isEqualTo(2);
  }

  @Test
  @DisplayName("An offered connector is asked only for the feeds the example of the peer names")
  void checksOnlyTheFeedsOfTheExample() {
    provider.answerJson(pricesOfPair(1));
    Map<String, Object> offered = new HashMap<>(
        ConnectorDraftValidatorTest.map(CURRENCY_DRAFT.formatted("offered", provider.baseUrl())));
    List<Object> endpoints = new ArrayList<>((List<?>) offered.get("endpoints"));
    endpoints.add(ConnectorDraftValidatorTest.map("""
        {"feedSupport": "FS_INTRA", "instrumentType": "CURRENCY", "urlTemplate": "q/{fromCurrency}{toCurrency}",
         "responseFormat": "JSON", "jsonDataStructure": "SINGLE_OBJECT",
         "fieldMappings": [{"targetField": "last", "source": "l"}]}"""));
    offered.put("endpoints", endpoints);
    int before = provider.requested().size();

    ConnectorCheckResult result = service.checkOffer(ConnectorDraftReader.readDraft(offered),
        List.of(new Example("CURRENCY", List.of("FS_HISTORY"), null, null, "EUR", "CHF", null, null)), null, user);

    assertThat(result.endpoints()).filteredOn(check -> "FS_INTRA".equals(String.valueOf(check.feedSupport())))
        .singleElement().satisfies(check -> {
          assertThat(check.verdict()).isEqualTo(Verdict.NOT_CHECKED);
          assertThat(check.notCheckedReason()).isEqualTo(NotCheckedReason.NO_TEST_CASE);
        });
    assertThat(provider.requested().subList(before, provider.requested().size())).isNotEmpty()
        .allMatch(path -> path.startsWith("/h/"));
  }

  @Test
  @DisplayName("Refusals before the first request consume no budget")
  void refusals() {
    String usedShortId = jdbcTemplate.queryForObject("SELECT MIN(short_id) FROM generic_connector_def", String.class);
    Map<String, Object> pair = Map.of("currency", Map.of("fromCurrency", "EUR", "toCurrency", "CHF"));

    assertRefused(usedShortId, pair, Reason.INVALID, "shortId");
    assertRefused("finnhub", pair, Reason.INVALID, "shortId");
    assertRefused("x1", Map.of("currency", Map.of("fromCurrency", "EUR")), Reason.INVALID,
        "testCase.currency.toCurrency");
    assertRefused("x1", Map.of("currency", Map.of("idSecuritycurrency", Integer.MAX_VALUE)), Reason.NOT_VISIBLE,
        "testCase.currency.idSecuritycurrency");
    assertRefused("x1", Map.of("security", Map.of("idSecuritycurrency", idPair)), Reason.NOT_VISIBLE,
        "testCase.security.idSecuritycurrency");
    assertRefused("x1", Map.of("fromDate", "2030-13-01"), Reason.INVALID, "testCase.fromDate");
    assertThat(check("x1", Map.of()).verdict()).isEqualTo(Verdict.NOT_CHECKED);
    assertThat(counted()).isZero();
  }

  @Test
  @DisplayName("A second check waits for the first one, also after the time limit, and the budget ends the checks")
  void oneAtATimeAndBudget() throws Exception {
    Map<String, Object> pair = Map.of("currency", Map.of("fromCurrency", "EUR", "toCurrency", "CHF"));
    CountDownLatch requested = new CountDownLatch(1);
    CountDownLatch answer = new CountDownLatch(1);
    provider.answer(_ -> {
      requested.countDown();
      try {
        answer.await();
      } catch (InterruptedException _) {
        Thread.currentThread().interrupt();
      }
      return Answer.json("[]");
    });
    CompletableFuture<ConnectorCheckResult> first = CompletableFuture.supplyAsync(() -> check("x1", pair));
    requested.await();
    assertRefused("x1", pair, Reason.BUSY, null);
    answer.countDown();
    first.get();
    provider.answerJson("[]");

    check("x1", pair);
    check("x1", pair);
    assertThatThrownBy(() -> check("x1", pair)).isInstanceOf(LimitEntityTransactionException.class);
    assertThat(counted()).isEqualTo(3);
    assertThatThrownBy(() -> check("x1", pair)).as("a refused check gives its place back")
        .isInstanceOf(LimitEntityTransactionException.class);
  }

  // ------------------------------------------------ Helpers ----------------------------------------------

  private ConnectorDraftCheckService service(Duration timeLimit) {
    Clock clock = Clock.fixed(lastQuote.plusDays(1).atTime(12, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
    return new ConnectorDraftCheckService(validator, apiKeys, connectorDefs, securities, currencypairs, historyquotes,
        securitysplits, budget, GenericConnectorHttp.withLoopback(), clock, timeLimit);
  }

  private ConnectorCheckResult check(String shortId, Map<String, Object> testCase) {
    return service.check(
        ConnectorDraftReader
            .readDraft(ConnectorDraftValidatorTest.map(CURRENCY_DRAFT.formatted(shortId, provider.baseUrl()))),
        ConnectorDraftReader.readTestCase(testCase), user);
  }

  private void assertRefused(String shortId, Map<String, Object> testCase, Reason reason, String path) {
    ConnectorDraftException refusal = catchThrowableOfType(ConnectorDraftException.class,
        () -> check(shortId, testCase));
    assertThat(refusal).as("%s %s", shortId, testCase).isNotNull();
    assertThat(refusal.getReason()).isEqualTo(reason);
    assertThat(refusal.getPath()).isEqualTo(path);
  }

  private String pricesOfPair(double factor) {
    List<String> rows = jdbcTemplate.query("""
        SELECT date, close FROM historyquote WHERE id_securitycurrency = ? AND create_type = 0 AND date >= ?
        ORDER BY date""", (rs, _) -> "{\"d\":\"%s\",\"c\":%s}".formatted(rs.getString(1), rs.getDouble(2) * factor),
        idPair, GlobalConstants.OLDEST_TRADING_DAY);
    return rows.stream().collect(Collectors.joining(",", "[", "]"));
  }

  private int counted() {
    return jdbcTemplate.queryForObject("""
        SELECT COALESCE(SUM(count_insert), 0) FROM user_entity_change_count
        WHERE id_user = ? AND entity_name = ?""", Integer.class, user.getIdUser(),
        LimitKeyConfig.ENTITY_NAME_CONNECTOR_DRAFT_CHECK);
  }

  private void setLimit(int limit) {
    removeLimit();
    jdbcTemplate.update("""
        INSERT INTO entity_limit (limit_type, entity_name, id_user, limit_value, created_by, last_modified_by,
          last_modified_time, version) VALUES (2, ?, ?, ?, 0, 0, CURRENT_TIMESTAMP, 0)""",
        LimitKeyConfig.ENTITY_NAME_CONNECTOR_DRAFT_CHECK, user.getIdUser(), limit);
    entityLimitService.evictUser(user.getIdUser());
  }

  private void removeLimit() {
    jdbcTemplate.update("DELETE FROM entity_limit WHERE id_user = ? AND entity_name = ?", user.getIdUser(),
        LimitKeyConfig.ENTITY_NAME_CONNECTOR_DRAFT_CHECK);
    entityLimitService.evictUser(user.getIdUser());
  }
}
