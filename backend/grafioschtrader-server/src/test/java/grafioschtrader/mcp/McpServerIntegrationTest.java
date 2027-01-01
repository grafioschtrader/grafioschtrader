package grafioschtrader.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.client.EntityExchangeResult;
import org.springframework.test.web.servlet.client.RestTestClient.RequestHeadersSpec;

import grafiosch.dto.UserAccessTokenCreateRequest;
import grafiosch.dto.UserAccessTokenCreatedDto;
import grafiosch.entities.UserAccessToken;
import grafiosch.rest.RequestMappings;
import grafiosch.service.EntityLimitService;
import grafiosch.types.AccessTokenScope;
import grafiosch.types.LimitType;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Transaction;
import grafioschtrader.rest.BaseIntegrationTest;
import grafioschtrader.rest.RequestGTMappings;
import grafioschtrader.rest.RestTestHelper;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManagerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The MCP server over its real HTTP path: token creation, the separation of the security chains, the tools against the
 * reports of the user interface, ownership checks, the reproducible running sum and the atomic daily budget.
 *
 * <p>
 * It reads the portfolios that Playwright spec 055 created for alledit in {@code grafioschtrader_t}, so it runs inside
 * {@code ResourceTestSuite_50} and fails standalone. alledit has no transactions yet at that point, so the running sum
 * is checked on a series the test books itself. It opens the server through the global parameter {@code gt.mcp.use} for
 * its run and restores the previous state, and it cleans up the tokens, the bookings and the budget row it writes.
 * </p>
 */
@TestMethodOrder(OrderAnnotation.class)
@TestInstance(Lifecycle.PER_CLASS)
public class McpServerIntegrationTest extends BaseIntegrationTest {

  private static final String TOKEN_NAME = "mcp-integration-test";
  private static final String MCP = "/api/mcp";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  /**
   * The year of the bookings of {@link #runningSumIsReproducible()}. No fixture of alledit books in it, and the
   * transactions of alledit are only created by Playwright specs after this suite.
   */
  private static final LocalDate RUNNING_SUM_FIRST_DATE = LocalDate.of(2019, 3, 4);
  /** The default daily budget of tool calls, the value the production migration seeds. */
  private static final int DAILY_BUDGET = 500;

  @Autowired
  private JdbcTemplate jdbcTemplate;

  @Autowired
  private EntityManagerFactory entityManagerFactory;

  @Autowired
  private EntityLimitService entityLimitService;

  private String token;
  private Integer idUserAlledit;
  private int requestId;
  private boolean budgetRowInserted;
  private McpTestSwitch.State previousState;
  private final List<Integer> createdTransactionIds = new ArrayList<>();

  @BeforeAll
  void setUp() {
    RestTestHelper.inizializeUserTokens(restTestClient, jwtTokenHandler);
    idUserAlledit = RestTestHelper.getUserByNickname(RestTestHelper.ALLEDIT).idUser;
    deleteTestTokens();
    insertDefaultBudgetRow();
    previousState = McpTestSwitch.current(jdbcTemplate);
    McpTestSwitch.open(jdbcTemplate, entityManagerFactory, null);
  }

  @AfterAll
  void tearDown() {
    deleteBookedTransactions();
    McpTestSwitch.restore(jdbcTemplate, entityManagerFactory, previousState);
    deleteTestTokens();
    jdbcTemplate.update("DELETE FROM user_entity_change_count WHERE id_user = ? AND entity_name = 'McpToolCall'",
        idUserAlledit);
    deleteDefaultBudgetRow();
  }

  @Test
  @Order(1)
  @DisplayName("A created token comes back once with no-store and is stored only as its hash")
  void createToken() {
    EntityExchangeResult<UserAccessTokenCreatedDto> result = authenticatedClient(RestTestHelper.ALLEDIT).post()
        .uri(RequestMappings.USER_ACCESS_TOKEN_MAP)
        .body(new UserAccessTokenCreateRequest(TOKEN_NAME, AccessTokenScope.READ, 30)).exchange().expectStatus().isOk()
        .expectBody(UserAccessTokenCreatedDto.class).returnResult();
    assertThat(result.getResponseHeaders().getCacheControl()).contains("no-store");
    token = result.getResponseBody().plainToken();
    assertThat(token).startsWith(UserAccessToken.TOKEN_PREFIX).hasSize(48);
    Map<String, Object> row = jdbcTemplate.queryForMap(
        "SELECT token_hash, token_prefix FROM user_access_token WHERE id_user = ? AND token_name = ?", idUserAlledit,
        TOKEN_NAME);
    assertThat(row.get("token_hash")).isEqualTo(UserAccessToken.hashToken(token));
    assertThat(row.get("token_prefix")).isEqualTo(token.substring(0, 12));
    assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM user_access_token WHERE token_hash = ?", Integer.class,
        token)).isZero();
  }

  @Test
  @Order(2)
  @DisplayName("Tokens and JWTs never cross the two security chains, and a foreign Origin is refused")
  void chainSeparation() {
    restTestClient.post().uri(MCP).contentType(MediaType.APPLICATION_JSON).body(rpc("tools/list", Map.of())).exchange()
        .expectStatus().isUnauthorized();
    String jwt = RestTestHelper.getUserByNickname(RestTestHelper.ALLEDIT).authToken;
    restTestClient.post().uri(MCP).header("x-auth-token", jwt).contentType(MediaType.APPLICATION_JSON)
        .body(rpc("tools/list", Map.of())).exchange().expectStatus().isUnauthorized();
    int status = restTestClient.get().uri(RequestGTMappings.PORTFOLIO_MAP + "/tenant")
        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token).exchange().returnResult(String.class).getStatus().value();
    assertThat(status).isIn(401, 403);
    mcpRequest("tools/list", Map.of()).header(HttpHeaders.ORIGIN, "http://evil.example").exchange().expectStatus()
        .isForbidden();
    restTestClient.post().uri("/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .contentType(MediaType.APPLICATION_JSON).body(rpc("tools/list", Map.of())).exchange().expectStatus()
        .is4xxClientError();
  }

  @Test
  @Order(3)
  @DisplayName("tools/list names exactly the reading, the alert and the help tools")
  void toolsList() {
    JsonNode result = call("tools/list", Map.of()).get("result");
    List<String> names = new ArrayList<>();
    result.get("tools").forEach(t -> names.add(t.get("name").asString()));
    assertThat(names).containsExactlyInAnyOrder("list_portfolios", "account_summary", "holdings", "period_performance",
        "dividends", "security_transactions", "cashaccount_transactions", "find_instrument", "list_alerts",
        "search_help", "read_help", "create_price_alert", "create_position_alert", "create_price_change_alert",
        "delete_alert", "list_generic_connectors", "check_generic_connector", "create_generic_connector_draft",
        "get_generic_connector_draft", "update_generic_connector_draft", "list_import_templates", "get_import_template",
        "get_import_template_guide", "check_import_template", "create_import_template", "update_import_template",
        "list_trading_calendar_rule_sets", "get_trading_calendar_rule_set", "get_trading_calendar_rule_guide",
        "check_trading_calendar_rule_set", "create_trading_calendar_rule_set", "update_trading_calendar_rule_set");
    // Every offered tool has its own entry in the scope mapping
    assertThat(McpToolScopes.all().keySet()).containsExactlyInAnyOrderElementsOf(names);
    assertThat(McpToolScopes.all().values().stream().filter(s -> s == AccessTokenScope.READ).count()).isEqualTo(20);
    assertThat(McpToolScopes.all().values().stream().filter(s -> s == AccessTokenScope.WRITE).count()).isEqualTo(4);
    assertThat(McpToolScopes.all().values().stream().filter(s -> s == AccessTokenScope.WRITE_EXTERNAL).count())
        .isEqualTo(8);
  }

  @Test
  @Order(3)
  @DisplayName("An unknown method such as server/discover gives JSON-RPC -32601 with HTTP 200, not HTTP 500")
  void unknownMethodIsMethodNotFound() {
    JsonNode response = call("server/discover", Map.of());
    assertThat(response.get("id").asInt()).isEqualTo(requestId);
    assertThat(response.get("error").get("code").asInt()).isEqualTo(-32601);
  }

  @Test
  @Order(4)
  @DisplayName("holdings equal the currency grouping of SecurityaccountResource, at the client's day")
  void holdingsMatchUserInterface() throws Exception {
    String zone = "Pacific/Kiritimati";
    JsonNode holdings = toolWithZone("holdings", Map.of("limit", 500), zone);
    assertThat(holdings.get("asOfDate").asString()).isEqualTo(LocalDate.now(ZoneId.of(zone)).toString());
    String untilDate = holdings.get("asOfDate").asString();
    String ui = authenticatedClient(RestTestHelper.ALLEDIT).get()
        .uri(RequestGTMappings.SECURITYACCOUNT_MAP
            + "/tenantsecurityaccountsummary/currency?includeClosedPosition=false&untilDate=" + untilDate)
        .exchange().expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();
    JsonNode grand = JSON.readTree(ui);
    JsonNode totals = holdings.get("totalsOfAllPositions");
    assertThat(totals.get("valueMC").asDouble()).isEqualTo(grand.get("grandAccountValueSecurityMC").asDouble());
    assertThat(totals.get("gainLossCurrencyMC").asDouble()).isEqualTo(grand.get("grandGainLossCurrencyMC").asDouble());
    int uiPositions = 0;
    for (JsonNode group : grand.get("securityPositionGroupSummaryList")) {
      uiPositions += group.get("securityPositionSummaryList").size();
    }
    assertThat(holdings.get("page").get("totalCount").asInt()).isEqualTo(uiPositions);
  }

  @Test
  @Order(5)
  @DisplayName("An id of another tenant gives NOT_OWNED instead of an empty report")
  void foreignIdsAreNotOwned() {
    Integer foreignPortfolio = jdbcTemplate.queryForObject(
        "SELECT MIN(p.id_portfolio) FROM portfolio p JOIN user u ON u.id_tenant = p.id_tenant WHERE u.nickname = ?",
        Integer.class, RestTestHelper.USER);
    Integer foreignCashaccount = jdbcTemplate.queryForObject("""
        SELECT MIN(c.id_securitycash_account) FROM cashaccount c JOIN securitycashaccount s
          ON s.id_securitycash_account = c.id_securitycash_account JOIN portfolio p ON p.id_portfolio = s.id_portfolio
          JOIN user u ON u.id_tenant = p.id_tenant WHERE u.nickname = ?""", Integer.class, RestTestHelper.USER);
    assertError(toolResult("holdings", Map.of("idPortfolio", foreignPortfolio)), "NOT_OWNED");
    assertError(toolResult("cashaccount_transactions", Map.of("idCashaccount", foreignCashaccount, "year", 2024)),
        "NOT_OWNED");
    assertError(toolResult("dividends", Map.of("idsCashaccount", List.of(foreignCashaccount))), "NOT_OWNED");
    // A benchmark id that names no readable instrument is refused before the report is calculated
    assertError(toolResult("period_performance",
        Map.of("dateFrom", "2024-01-02", "dateTo", "2024-12-31", "idBenchmark", Integer.MAX_VALUE)), "NOT_OWNED");
    assertError(toolResult("find_instrument", Map.of("text", "a")), "INVALID_ARGUMENT");
  }

  @Test
  @Order(5)
  @DisplayName("search_help finds a page of the manual, and read_help reads it but no address outside the index")
  void helpIsReadFromTheIndex() {
    JsonNode found = tool("search_help", Map.of("query", "Abspaltung erfassen", "language", "de"));
    assertThat(found.get("language").asString()).isEqualTo("de");
    JsonNode hit = found.get("hits").get(0);
    assertThat(hit.get("url").asString()).contains("/de/basedata/securityaction/spinoff/");
    JsonNode page = tool("read_help", Map.of("url", hit.get("url").asString()));
    assertThat(page.get("title").asString()).isEqualTo("Abspaltung");
    assertThat(page.get("text").asString()).contains("Zielwertpapiere");
    assertError(toolResult("read_help", Map.of("url", "https://example.com/de/")), "INVALID_ARGUMENT");
    assertError(toolResult("search_help", Map.of("query", "alert", "language", "fr")), "INVALID_ARGUMENT");
  }

  @Test
  @Order(6)
  @DisplayName("runningSumOfSelection is the chronological sum of the whole selection, on every page")
  void runningSumIsReproducible() {
    Integer idCashaccount = jdbcTemplate.queryForObject("""
        SELECT MIN(c.id_securitycash_account) FROM cashaccount c JOIN securitycashaccount s
          ON s.id_securitycash_account = c.id_securitycash_account JOIN portfolio p ON p.id_portfolio = s.id_portfolio
          WHERE p.id_tenant = (SELECT id_tenant FROM user WHERE id_user = ?) AND c.currency = 'CHF'""", Integer.class,
        idUserAlledit);
    assertThat(idCashaccount).as("a CHF cash account of the portfolios Playwright spec 055 created").isNotNull();
    bookRunningSumSeries(idCashaccount);
    Integer count = jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM transaction WHERE id_cash_account = ? AND YEAR(transaction_time) = ?", Integer.class,
        idCashaccount, RUNNING_SUM_FIRST_DATE.getYear());
    Map<String, Object> args = Map.of("idCashaccount", idCashaccount, "year", RUNNING_SUM_FIRST_DATE.getYear(), "limit",
        3);
    List<JsonNode> rows = readAllPages("cashaccount_transactions", args);
    assertThat(rows).hasSize(count);
    double sum = 0;
    for (JsonNode row : rows) {
      sum += row.get("cashaccountAmount").asDouble();
      assertThat(row.get("runningSumOfSelection").asDouble()).isCloseTo(sum, offset(0.01));
    }
    assertThat(readAllPages("cashaccount_transactions", args).toString()).isEqualTo(rows.toString());
  }

  @Test
  @Order(7)
  @DisplayName("Parallel calls at the last free budget unit give exactly one success and never exceed the limit")
  void budgetIsAtomic() throws Exception {
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      // Several rounds, because a race or a lock conflict does not show on every run
      for (int round = 0; round < 5; round++) {
        jdbcTemplate.update("DELETE FROM user_entity_change_count WHERE id_user = ? AND entity_name = 'McpToolCall'",
            idUserAlledit);
        jdbcTemplate.update("""
            INSERT INTO user_entity_change_count (id_user, date, entity_name, count_insert, count_update, count_delete)
            VALUES (?, ?, 'McpToolCall', ?, 0, 0)""", idUserAlledit, today, DAILY_BUDGET - 1);
        List<Callable<JsonNode>> calls = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
          calls.add(() -> toolResult("list_portfolios", Map.of()));
        }
        int successes = 0;
        for (Future<JsonNode> future : pool.invokeAll(calls)) {
          JsonNode result = future.get();
          if (result.get("isError").asBoolean()) {
            assertError(result, "QUOTA_EXCEEDED");
          } else {
            successes++;
          }
        }
        assertThat(successes).as("round %d", round).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("""
            SELECT count_insert FROM user_entity_change_count
            WHERE id_user = ? AND date = ? AND entity_name = 'McpToolCall'""", Integer.class, idUserAlledit, today))
            .as("round %d", round).isEqualTo(DAILY_BUDGET);
      }
    } finally {
      pool.shutdown();
      jdbcTemplate.update("DELETE FROM user_entity_change_count WHERE id_user = ? AND entity_name = 'McpToolCall'",
          idUserAlledit);
    }
  }

  @Test
  @Order(8)
  @DisplayName("A revoked token is rejected with 401")
  void revokedTokenIsRejected() {
    Integer id = jdbcTemplate.queryForObject(
        "SELECT id_user_access_token FROM user_access_token WHERE id_user = ? AND token_name = ?", Integer.class,
        idUserAlledit, TOKEN_NAME);
    authenticatedClient(RestTestHelper.ALLEDIT).delete().uri(RequestMappings.USER_ACCESS_TOKEN_MAP + "/" + id)
        .exchange().expectStatus().isNoContent();
    mcpRequest("tools/list", Map.of()).exchange().expectStatus().isUnauthorized();
  }

  @Test
  @Order(9)
  @DisplayName("While the administrator keeps the server closed, /api/mcp answers 404 and no token can be created")
  void closedServer() {
    McpTestSwitch.close(jdbcTemplate, entityManagerFactory);
    restTestClient.post().uri(MCP).contentType(MediaType.APPLICATION_JSON).body(rpc("tools/list", Map.of())).exchange()
        .expectStatus().isNotFound();
    authenticatedClient(RestTestHelper.ALLEDIT).post().uri(RequestMappings.USER_ACCESS_TOKEN_MAP)
        .body(new UserAccessTokenCreateRequest(TOKEN_NAME + "-closed", AccessTokenScope.READ, 30)).exchange()
        .expectStatus().isBadRequest();
    // Listing stays possible, so a user can still revoke what was created before the server was closed
    authenticatedClient(RestTestHelper.ALLEDIT).get().uri(RequestMappings.USER_ACCESS_TOKEN_MAP).exchange()
        .expectStatus().isOk();
  }

  // -----------------------------------------------------------------------------------------------------------------

  /**
   * Books seven cash transactions, more than two pages of three. Two pairs share their timestamp, so the order and with
   * it the running sum depend on the id as tie-break. The rows are removed again in {@link #tearDown()}.
   */
  private void bookRunningSumSeries(Integer idCashaccount) {
    LocalDateTime first = LocalDateTime.of(RUNNING_SUM_FIRST_DATE, LocalTime.NOON);
    book(idCashaccount, TransactionType.DEPOSIT, 1000.0, first);
    book(idCashaccount, TransactionType.INTEREST_CASHACCOUNT, 12.35, first);
    book(idCashaccount, TransactionType.FEE, 7.5, first.plusDays(30));
    book(idCashaccount, TransactionType.DEPOSIT, 250.0, first.plusDays(61));
    book(idCashaccount, TransactionType.FEE, 3.25, first.plusDays(61));
    book(idCashaccount, TransactionType.INTEREST_CASHACCOUNT, 4.1, first.plusDays(92));
    book(idCashaccount, TransactionType.DEPOSIT, 80.0, first.plusDays(122));
  }

  private void book(Integer idCashaccount, TransactionType transactionType, double amount, LocalDateTime time) {
    Transaction created = authenticatedClient(RestTestHelper.ALLEDIT).post()
        .uri(RequestGTMappings.TRANSACTION_MAP + "/singlecashtrans")
        .body(new Transaction(new Cashaccount(idCashaccount, "CHF"), amount, transactionType, time)).exchange()
        .expectStatus().isOk().expectBody(Transaction.class).returnResult().getResponseBody();
    createdTransactionIds.add(created.getIdTransaction());
  }

  private void deleteBookedTransactions() {
    createdTransactionIds.reversed().forEach(id -> authenticatedClient(RestTestHelper.ALLEDIT).delete()
        .uri(RequestGTMappings.TRANSACTION_MAP + "/" + id).exchange().expectStatus().isNoContent());
    createdTransactionIds.clear();
  }

  private List<JsonNode> readAllPages(String tool, Map<String, Object> args) {
    List<JsonNode> rows = new ArrayList<>();
    Integer offset = 0;
    while (offset != null) {
      Map<String, Object> pageArgs = new HashMap<>(args);
      pageArgs.put("offset", offset);
      JsonNode result = tool(tool, pageArgs);
      result.get("transactions").forEach(rows::add);
      JsonNode next = result.get("page").get("nextOffset");
      offset = next == null || next.isNull() ? null : next.asInt();
    }
    return rows;
  }

  private void assertError(JsonNode toolResult, String code) {
    assertThat(toolResult.get("isError").asBoolean()).isTrue();
    JsonNode content = JSON.readTree(toolResult.get("content").get(0).get("text").asString());
    assertThat(content.get("code").asString()).isEqualTo(code);
  }

  private JsonNode tool(String name, Map<String, Object> args) {
    JsonNode result = toolResult(name, args);
    assertThat(result.get("isError").asBoolean()).as(result.toString()).isFalse();
    return JSON.readTree(result.get("content").get(0).get("text").asString());
  }

  private JsonNode toolWithZone(String name, Map<String, Object> args, String zone) {
    String body = mcpRequest("tools/call", Map.of("name", name, "arguments", args)).header("x-time-zone", zone)
        .exchange().expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();
    JsonNode result = JSON.readTree(body).get("result");
    assertThat(result.get("isError").asBoolean()).as(result.toString()).isFalse();
    return JSON.readTree(result.get("content").get(0).get("text").asString());
  }

  private JsonNode toolResult(String name, Map<String, Object> args) {
    return call("tools/call", Map.of("name", name, "arguments", args)).get("result");
  }

  private JsonNode call(String method, Map<String, Object> params) {
    String body = mcpRequest(method, params).exchange().expectStatus().isOk().expectBody(String.class).returnResult()
        .getResponseBody();
    return JSON.readTree(body);
  }

  private RequestHeadersSpec<?> mcpRequest(String method, Map<String, Object> params) {
    return restTestClient.post().uri(MCP).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM).contentType(MediaType.APPLICATION_JSON)
        .body(rpc(method, params));
  }

  private synchronized String rpc(String method, Map<String, Object> params) {
    return JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", ++requestId, "method", method, "params", params));
  }

  /**
   * Gives the test database the default daily budget of tool calls when it carries none. grafioschtrader_t holds only
   * the MAX defaults, because its dump is filtered to {@code limit_type = 0} and daily budgets are owned by the tests.
   * The resolver cache of alledit is dropped, so a limit resolved before the insert is not kept.
   */
  private void insertDefaultBudgetRow() {
    Integer existing = jdbcTemplate.queryForObject("""
        SELECT COUNT(*) FROM entity_limit WHERE limit_type = ? AND entity_name = ? AND id_role IS NULL
          AND id_user IS NULL""", Integer.class, LimitType.DAY_READ.getValue(),
        LimitKeyConfig.ENTITY_NAME_MCP_TOOL_CALL);
    if (existing == 0) {
      jdbcTemplate.update("""
          INSERT INTO entity_limit (limit_type, entity_name, limit_value, created_by, last_modified_by,
            last_modified_time, version) VALUES (?, ?, ?, 0, 0, CURRENT_TIMESTAMP, 0)""", LimitType.DAY_READ.getValue(),
          LimitKeyConfig.ENTITY_NAME_MCP_TOOL_CALL, DAILY_BUDGET);
      budgetRowInserted = true;
    }
    entityLimitService.evictUser(idUserAlledit);
  }

  /** Removes the default budget row again, but only when this class inserted it. */
  private void deleteDefaultBudgetRow() {
    if (budgetRowInserted) {
      jdbcTemplate.update("""
          DELETE FROM entity_limit WHERE limit_type = ? AND entity_name = ? AND id_role IS NULL
            AND id_user IS NULL""", LimitType.DAY_READ.getValue(), LimitKeyConfig.ENTITY_NAME_MCP_TOOL_CALL);
      entityLimitService.evictUser(idUserAlledit);
    }
  }

  /**
   * Removes the token of an earlier run and today's create/revoke counter, so that the class can be run any number of
   * times a day without reaching the daily budget of its user.
   */
  private void deleteTestTokens() {
    jdbcTemplate.update("DELETE FROM user_access_token WHERE token_name = ?", TOKEN_NAME);
    jdbcTemplate.update("DELETE FROM user_entity_change_count WHERE id_user = ? AND entity_name = 'UserAccessToken'",
        idUserAlledit);
  }
}
