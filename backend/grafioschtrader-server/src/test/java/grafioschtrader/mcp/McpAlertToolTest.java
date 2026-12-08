package grafioschtrader.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.client.RestTestClient.RequestHeadersSpec;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.entities.UserAccessToken;
import grafiosch.exceptions.LimitEntityTransactionException;
import grafiosch.exportdelete.MySqlDeleteMyData;
import grafiosch.repository.RoleJpaRepository;
import grafiosch.repository.UserAccessTokenJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafiosch.security.AccessTokenPrincipal;
import grafiosch.service.EntityLimitService;
import grafiosch.types.AccessTokenScope;
import grafiosch.types.LimitType;
import grafioschtrader.algo.strategy.model.AlgoStrategyImplementationType;
import grafioschtrader.algo.strategy.model.alerts.AbsoluteValuePriceAlert;
import grafioschtrader.algo.strategy.model.alerts.AlertConfigAdapter;
import grafioschtrader.algo.strategy.model.alerts.HoldingGainLosePercentAlert;
import grafioschtrader.algo.strategy.model.alerts.PeriodPriceGainLosePercentAlert;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.entities.AlgoAssetclass;
import grafioschtrader.entities.AlgoSecurity;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.entities.Watchlist;
import grafioschtrader.mcp.McpToolResults.AlertList;
import grafioschtrader.mcp.McpToolResults.PositionAlert;
import grafioschtrader.mcp.McpToolResults.PriceAlert;
import grafioschtrader.mcp.McpToolResults.PriceChangeAlert;
import grafioschtrader.repository.AlgoSecurityJpaRepository;
import grafioschtrader.repository.AlgoStrategyJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.rest.BaseIntegrationTest;
import grafioschtrader.service.AlgoAlertStateService;
import grafioschtrader.service.AlgoHoldingGainLossService;
import grafioschtrader.service.AlgoMonitoringService;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import io.modelcontextprotocol.spec.McpSchema.TextContent;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.PersistenceContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The alert tools of the MCP server against the test database: creation of the three alert types as standalone alerts,
 * the return of an identical alert, reactivation, the refusals of foreign or unsuitable instruments, the daily limits,
 * the read-only and feature switches, and the deletion. The scope of a token is checked over the real HTTP path.
 *
 * <p>
 * The class works with its own user and tenant, which it removes at the start and at the end, so it does not depend on
 * the order of a suite. Most cases call {@link McpAlertToolService} directly with the authentication the security
 * chain would install: the request bucket of the MCP server allows only ten calls a minute per user, which a test of
 * this size would exceed over HTTP. The HTTP cases are the three that concern the transport: the 403 answer of the
 * scope filter, a listing with a reading token and a creation with a writing token.
 * </p>
 *
 * <p>
 * The position for the position alert is a purchase stored directly as transaction of the own tenant. The hold tables
 * are not maintained for it, which is harmless: the alert values the position from the transactions, and the tenant is
 * deleted at the end. The last prices of the shared securities the test uses are restored at the end.
 * </p>
 */
@TestMethodOrder(OrderAnnotation.class)
@TestInstance(Lifecycle.PER_CLASS)
class McpAlertToolTest extends BaseIntegrationTest {

  private static final String EMAIL = "mcp-alert-tool@test.local";
  private static final String ISSUER = "https://host.example/gt";
  private static final String MCP = "/api/mcp";
  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final LocalDateTime PURCHASE_TIME = LocalDateTime.of(2024, 1, 15, 12, 0);
  private static final double PURCHASE_UNITS = 10;
  private static final double PURCHASE_PRICE = 100;

  @Autowired
  private McpAlertToolService service;
  @Autowired
  private McpToolExecutor executor;
  @Autowired
  private AlgoStrategyJpaRepository strategies;
  @Autowired
  private AlgoSecurityJpaRepository algoSecurities;
  @Autowired
  private AlgoMonitoringService monitoring;
  @Autowired
  private AlgoHoldingGainLossService holdings;
  @Autowired
  private FeatureConfig features;
  @Autowired
  private EntityLimitService entityLimitService;
  @Autowired
  private UserJpaRepository users;
  @Autowired
  private RoleJpaRepository roles;
  @Autowired
  private TenantJpaRepository tenants;
  @Autowired
  private UserAccessTokenJpaRepository tokens;
  @Autowired
  private JdbcTemplate jdbcTemplate;
  @Autowired
  private EntityManagerFactory entityManagerFactory;
  @Autowired
  private PlatformTransactionManager transactionManager;
  @PersistenceContext
  private EntityManager em;

  private User user;
  private Integer idTenant;
  /** Held by the tenant through the purchase; the price, position and price change alerts use it. */
  private Integer idSecurity;
  /** A second security of the same kind, without a position of the tenant. */
  private Integer idOtherSecurity;
  /** Last price and its time of the two securities before the test changed them. */
  private final List<Object[]> savedPrices = new ArrayList<>();
  private Integer insertedHistoryquote;
  private String readToken;
  private String writeToken;
  private int requestId;

  @BeforeAll
  void setUp() {
    removeUser();
    user = createUser();
    idTenant = user.getIdTenant();
    List<Integer> candidates = jdbcTemplate.queryForList("""
        SELECT s.id_securitycurrency FROM security s JOIN assetclass a ON a.id_asset_class = s.id_asset_class
        WHERE s.currency = 'CHF' AND s.id_tenant_private IS NULL AND s.id_link_securitycurrency IS NULL
          AND s.formula_prices IS NULL AND a.spec_invest_instrument = 0 AND s.active_to_date >= UTC_DATE()
          AND (s.active_from_date IS NULL OR s.active_from_date <= ?)
        ORDER BY s.id_securitycurrency LIMIT 2""", Integer.class, PURCHASE_TIME.toLocalDate());
    assertThat(candidates).as("two active CHF securities of the test data").hasSize(2);
    idSecurity = candidates.getFirst();
    idOtherSecurity = candidates.getLast();
    for (Integer id : candidates) {
      savedPrices.add(jdbcTemplate.queryForObject(
          "SELECT id_securitycurrency, s_last, s_timestamp FROM securitycurrency WHERE id_securitycurrency = ?",
          (rs, _) -> new Object[] { rs.getInt(1), rs.getObject(2), rs.getObject(3) }, id));
    }
    insertYesterdaysClose();
    bookPurchase();
    readToken = personalToken(AccessTokenScope.READ);
    writeToken = personalToken(AccessTokenScope.WRITE);
    McpTestSwitch.open(jdbcTemplate, entityManagerFactory, ISSUER);
  }

  @AfterAll
  void tearDown() {
    SecurityContextHolder.clearContext();
    McpTestSwitch.close(jdbcTemplate, entityManagerFactory);
    for (Object[] saved : savedPrices) {
      jdbcTemplate.update("UPDATE securitycurrency SET s_last = ?, s_timestamp = ? WHERE id_securitycurrency = ?",
          saved[1], saved[2], saved[0]);
    }
    if (insertedHistoryquote != null) {
      jdbcTemplate.update("DELETE FROM historyquote WHERE id_history_quote = ?", insertedHistoryquote);
    }
    removeUser();
  }

  /** Every case starts without alerts, counters and limits of its own. */
  @BeforeEach
  void clean() {
    features.setAlert(true);
    new TransactionTemplate(transactionManager).executeWithoutResult(_ -> {
      jdbcTemplate.update("DELETE FROM algo_message_alert WHERE id_tenant = ?", idTenant);
      strategies.deleteAll(strategies.findByIdTenant(idTenant));
      algoSecurities.deleteAll(algoSecurities.findByIdTenantAndIdAlgoSecurityParentIsNull(idTenant));
    });
    jdbcTemplate.update("DELETE FROM user_entity_change_count WHERE id_user = ?", user.getIdUser());
    jdbcTemplate.update("DELETE FROM entity_limit WHERE id_user = ?", user.getIdUser());
    entityLimitService.evictUser(user.getIdUser());
    user = users.findById(user.getIdUser()).orElseThrow();
    authenticate(user);
    setLastPrice(idSecurity, 121.0);
  }

  // -----------------------------------------------------------------------------------------------------------------
  // create_price_alert
  // -----------------------------------------------------------------------------------------------------------------

  @Test
  @Order(1)
  @DisplayName("A price alert creates one standalone node and strategy with notifyOnce and a baseline above the bound")
  void createPriceAlert() throws Exception {
    PriceAlert alert = service.createPriceAlert(caller(AccessTokenScope.WRITE), idSecurity, "CHF", 120.0, null, null,
        null);
    assertThat(alert.outcome().created()).isTrue();
    assertThat(alert.baselinePrice()).isEqualTo(121.0);
    assertThat(alert.alreadyBeyond()).isFalse();
    List<AlgoSecurity> nodes = algoSecurities.findByIdTenantAndIdAlgoSecurityParentIsNull(idTenant);
    assertThat(nodes).singleElement().extracting(n -> n.getSecurity().getIdSecuritycurrency()).isEqualTo(idSecurity);
    AlgoStrategy strategy = strategy(alert.alert().idAlgoStrategy());
    assertThat(strategy.getAlgoStrategyImplementations())
        .isEqualTo(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_ABSOLUTE_PRICE);
    assertThat(strategy.isNotifyOnce()).isTrue();
    AbsoluteValuePriceAlert config = AlertConfigAdapter.read(strategy, AbsoluteValuePriceAlert.class);
    assertThat(config.getLowerValue()).isEqualTo(120.0);
    assertThat(config.getUpperValue()).isNull();
    assertThat(jdbcTemplate.queryForObject("""
        SELECT COUNT(*) FROM algo_alert_state WHERE id_algo_strategy = ? AND bound_key = ? AND last_side = 1""",
        Integer.class, strategy.getIdAlgoRuleStrategy(), AlgoAlertStateService.BOUND_LOWER)).isEqualTo(1);
  }

  @Test
  @Order(2)
  @DisplayName("The same call again returns the alert with created false and writes nothing")
  void identicalCallReturnsExisting() throws Exception {
    PriceAlert first = createLower120();
    int counted = changeCount("AlgoStrategy");
    PriceAlert second = createLower120();
    assertThat(second.outcome().created()).isFalse();
    assertThat(second.alert().idAlgoStrategy()).isEqualTo(first.alert().idAlgoStrategy());
    assertThat(strategyCount()).isEqualTo(1);
    assertThat(changeCount("AlgoStrategy")).isEqualTo(counted);
  }

  @Test
  @Order(3)
  @DisplayName("A switched off alert stays off without reactivate and is armed again with reactivate")
  void reactivation() throws Exception {
    Integer id = createLower120().alert().idAlgoStrategy();
    monitoring.setAlertEnabled(id, false);

    PriceAlert untouched = createLower120();
    assertThat(untouched.outcome().created()).isFalse();
    assertThat(untouched.alert().alertEnabled()).isFalse();
    assertThat(strategy(id).isAlertEnabled()).isFalse();

    PriceAlert armed = service.createPriceAlert(caller(AccessTokenScope.WRITE), idSecurity, "CHF", 120.0, null, null,
        true);
    assertThat(armed.outcome().reactivated()).isTrue();
    AlgoStrategy strategy = strategy(id);
    assertThat(strategy.isAlertEnabled()).isTrue();
    assertThat(strategy.getNotifiedOnceAt()).isNull();
    assertThat(armed.baselinePrice()).isEqualTo(121.0);
    assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM algo_alert_state WHERE id_algo_strategy = ?",
        Integer.class, id)).isEqualTo(1);
  }

  @Test
  @Order(4)
  @DisplayName("An omitted notifyOnce keeps the value of an identical existing alert")
  void omittedNotifyOnceKeepsExisting() throws Exception {
    Integer id = service.createPriceAlert(caller(AccessTokenScope.WRITE), idSecurity, "CHF", 120.0, null, false, null)
        .alert().idAlgoStrategy();
    PriceAlert again = createLower120();
    assertThat(again.alert().notifyOnce()).isFalse();
    assertThat(strategy(id).isNotifyOnce()).isFalse();
  }

  @Test
  @Order(5)
  @DisplayName("Two simultaneous first creations give one node, one strategy and the same id")
  void concurrentCreation() throws Exception {
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      List<Callable<Integer>> calls = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        calls.add(() -> {
          authenticate(user);
          try {
            return createLower120().alert().idAlgoStrategy();
          } finally {
            SecurityContextHolder.clearContext();
          }
        });
      }
      List<Integer> ids = new ArrayList<>();
      for (Future<Integer> future : pool.invokeAll(calls)) {
        ids.add(future.get());
      }
      assertThat(ids.get(0)).isEqualTo(ids.get(1));
    } finally {
      pool.shutdown();
    }
    assertThat(algoSecurities.findByIdTenantAndIdAlgoSecurityParentIsNull(idTenant)).hasSize(1);
    assertThat(strategyCount()).isEqualTo(1);
  }

  @Test
  @Order(6)
  @DisplayName("Wrong currency, crossed bounds, a currency pair and a foreign private security are refused")
  void invalidArguments() {
    McpCaller caller = caller(AccessTokenScope.WRITE);
    assertThatThrownBy(() -> service.createPriceAlert(caller, idSecurity, "EUR", 120.0, null, null, null))
        .isInstanceOfSatisfying(McpToolException.class, e -> {
          assertThat(e.getCode()).isEqualTo(McpErrorCode.INVALID_ARGUMENT);
          assertThat(e.getExtras()).containsEntry("securityCurrency", "CHF");
        });
    assertCode(() -> service.createPriceAlert(caller, idSecurity, "CHF", 130.0, 120.0, null, null),
        McpErrorCode.INVALID_ARGUMENT, null);

    Integer currencypair = jdbcTemplate.queryForObject("SELECT MIN(id_securitycurrency) FROM currencypair",
        Integer.class);
    assertCode(() -> service.createPriceAlert(caller, currencypair, "CHF", 1.0, null, null, null),
        McpErrorCode.INVALID_ARGUMENT, "algo.alert.currencypair.not.supported");

    List<Integer> foreign = jdbcTemplate.queryForList(
        "SELECT id_securitycurrency FROM security WHERE id_tenant_private IS NOT NULL AND id_tenant_private <> ? LIMIT 1",
        Integer.class, idTenant);
    if (!foreign.isEmpty()) {
      short breaches = users.findById(user.getIdUser()).orElseThrow().getSecurityBreachCount();
      assertCode(() -> service.createPriceAlert(caller, foreign.getFirst(), "CHF", 1.0, null, null, null),
          McpErrorCode.NOT_OWNED, null);
      assertThat(users.findById(user.getIdUser()).orElseThrow().getSecurityBreachCount()).isEqualTo(breaches);
    }
    assertThat(strategyCount()).isZero();
  }

  @Test
  @Order(7)
  @DisplayName("A security whose activeToDate lies before the UTC day is refused")
  void inactiveSecurity() {
    // The fixture security is ended yesterday for the duration of this case only.
    java.sql.Date activeTo = jdbcTemplate.queryForObject(
        "SELECT active_to_date FROM security WHERE id_securitycurrency = ?", java.sql.Date.class, idOtherSecurity);
    jdbcTemplate.update("UPDATE security SET active_to_date = UTC_DATE() - INTERVAL 1 DAY WHERE id_securitycurrency = ?",
        idOtherSecurity);
    entityManagerFactory.getCache().evictAll();
    try {
      assertCode(() -> service.createPriceAlert(caller(AccessTokenScope.WRITE), idOtherSecurity, "CHF", 1.0, null, null,
          null), McpErrorCode.DOMAIN_ERROR, "gt.mcp.alert.security.inactive");
    } finally {
      jdbcTemplate.update("UPDATE security SET active_to_date = ? WHERE id_securitycurrency = ?", activeTo,
          idOtherSecurity);
      entityManagerFactory.getCache().evictAll();
    }
  }

  @Test
  @Order(8)
  @DisplayName("alreadyBeyond is true below the lower bound and false above it")
  void alreadyBeyond() throws Exception {
    setLastPrice(idSecurity, 119.0);
    assertThat(createLower120().alreadyBeyond()).isTrue();
    setLastPrice(idSecurity, 121.0);
    assertThat(createLower120().alreadyBeyond()).isFalse();
  }

  @Test
  @Order(9)
  @DisplayName("An exhausted daily limit of AlgoSecurity writes no node, no strategy and no counter")
  void exhaustedDailyLimit() {
    jdbcTemplate.update("""
        INSERT INTO entity_limit (limit_type, entity_name, id_user, limit_value, created_by, last_modified_by,
          last_modified_time, version) VALUES (?, 'AlgoSecurity', ?, 0, 0, 0, CURRENT_TIMESTAMP, 0)""",
        LimitType.DAY_CUD.getValue(), user.getIdUser());
    entityLimitService.evictUser(user.getIdUser());
    assertThatThrownBy(() -> createLower120()).isInstanceOf(LimitEntityTransactionException.class);
    assertThat(algoSecurities.findByIdTenantAndIdAlgoSecurityParentIsNull(idTenant)).isEmpty();
    assertThat(strategyCount()).isZero();
    assertThat(changeCount("AlgoStrategy")).isZero();
    assertThat(changeCount("AlgoSecurity")).isZero();
  }

  @Test
  @Order(10)
  @DisplayName("A user whose home tenant became read-only cannot create an alert with a WRITE token")
  void readOnlyHomeTenant() {
    user.setHomeTenantReadOnly(true);
    try {
      assertCode(() -> createLower120(), McpErrorCode.DOMAIN_ERROR, "gt.mcp.tenant.read.only");
    } finally {
      user.setHomeTenantReadOnly(false);
    }
    assertThat(strategyCount()).isZero();
  }

  @Test
  @Order(11)
  @DisplayName("With the alert feature off, creating and deleting fail while listing still works")
  void featureOff() throws Exception {
    Integer id = createLower120().alert().idAlgoStrategy();
    features.setAlert(false);
    try {
      McpCaller caller = caller(AccessTokenScope.WRITE);
      assertCode(() -> service.createPriceAlert(caller, idSecurity, "CHF", 110.0, null, null, null),
          McpErrorCode.DOMAIN_ERROR, "gt.mcp.alert.feature.off");
      assertCode(() -> service.deleteAlert(caller, id), McpErrorCode.DOMAIN_ERROR, "gt.mcp.alert.feature.off");
      assertThat(service.listAlerts(caller, null, null, null, null).alerts()).hasSize(1);
    } finally {
      features.setAlert(true);
    }
  }

  // -----------------------------------------------------------------------------------------------------------------
  // create_position_alert
  // -----------------------------------------------------------------------------------------------------------------

  @Test
  @Order(20)
  @DisplayName("A position alert stores gainPercentage and reports the percentage the evaluation computes")
  void createPositionAlert() throws Exception {
    PositionAlert alert = service.createPositionAlert(caller(AccessTokenScope.WRITE), idSecurity, 10.0, null, null,
        null);
    AlgoStrategy strategy = strategy(alert.alert().idAlgoStrategy());
    assertThat(strategy.getAlgoStrategyImplementations())
        .isEqualTo(AlgoStrategyImplementationType.AS_HOLDING_TOP_GAIN_LOSE);
    assertThat(AlertConfigAdapter.read(strategy, HoldingGainLosePercentAlert.class).getGainPercentage()).isEqualTo(10);
    Double expected = new TransactionTemplate(transactionManager).execute(
        _ -> holdings.observe(idTenant, em.find(Security.class, idSecurity), 121.0).gainLossPercentage());
    assertThat(alert.currentGainLossPercent()).isEqualTo(DataBusinessHelper.roundPercentage(expected));
    assertThat(alert.shortPosition()).isFalse();
  }

  @Test
  @Order(21)
  @DisplayName("alreadyReached follows the position's gain at the last price")
  void positionAlreadyReached() throws Exception {
    // Bought at 100: 121 is a gain of 21 percent, 105 one of 5 percent
    assertThat(service.createPositionAlert(caller(AccessTokenScope.WRITE), idSecurity, 10.0, null, null, null)
        .alreadyReached()).isTrue();
    setLastPrice(idSecurity, 105.0);
    assertThat(service.createPositionAlert(caller(AccessTokenScope.WRITE), idSecurity, 10.0, null, null, null)
        .alreadyReached()).isFalse();
  }

  @Test
  @Order(22)
  @DisplayName("A security without position and a fractional percentage are refused without writing")
  void positionRefusals() {
    setLastPrice(idOtherSecurity, 50.0);
    McpCaller caller = caller(AccessTokenScope.WRITE);
    assertCode(() -> service.createPositionAlert(caller, idOtherSecurity, 10.0, null, null, null),
        McpErrorCode.DOMAIN_ERROR, "gt.mcp.alert.no.position");
    assertCode(() -> service.createPositionAlert(caller, idSecurity, 7.5, null, null, null),
        McpErrorCode.INVALID_ARGUMENT, "gt.mcp.alert.whole.number");
    assertThat(strategyCount()).isZero();
  }

  // -----------------------------------------------------------------------------------------------------------------
  // create_price_change_alert
  // -----------------------------------------------------------------------------------------------------------------

  @Test
  @Order(30)
  @DisplayName("A price change alert over one day measures against yesterday's close")
  void createPriceChangeAlert() throws Exception {
    PriceChangeAlert alert = service.createPriceChangeAlert(caller(AccessTokenScope.WRITE), idSecurity, 1.0, 10.0,
        10.0, null, null);
    AlgoStrategy strategy = strategy(alert.alert().idAlgoStrategy());
    assertThat(strategy.getAlgoStrategyImplementations())
        .isEqualTo(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_PERIOD_PRICE_GAIN_LOSE_PERCENT);
    assertThat(AlertConfigAdapter.read(strategy, PeriodPriceGainLosePercentAlert.class).getDaysInPeriod())
        .isEqualTo(1);
    assertThat(alert.referenceDate()).isEqualTo(LocalDate.now(ZoneOffset.UTC).minusDays(1));
  }

  @Test
  @Order(31)
  @DisplayName("A fractional number of days and a security without closes are refused")
  void priceChangeRefusals() {
    McpCaller caller = caller(AccessTokenScope.WRITE);
    assertCode(() -> service.createPriceChangeAlert(caller, idSecurity, 1.5, 10.0, null, null, null),
        McpErrorCode.INVALID_ARGUMENT, "gt.mcp.alert.whole.number");
    List<Integer> withoutCloses = jdbcTemplate.queryForList("""
        SELECT s.id_securitycurrency FROM security s WHERE s.id_tenant_private IS NULL AND s.active_to_date >= UTC_DATE()
          AND (s.active_from_date IS NULL OR s.active_from_date <= UTC_DATE())
          AND NOT EXISTS (SELECT 1 FROM historyquote h WHERE h.id_securitycurrency = s.id_securitycurrency)
          AND NOT EXISTS (SELECT 1 FROM currencypair c WHERE c.id_securitycurrency = s.id_securitycurrency)
        ORDER BY s.id_securitycurrency LIMIT 1""", Integer.class);
    assumeTrue(!withoutCloses.isEmpty(), "the test data holds an active security without closes");
    assertCode(() -> service.createPriceChangeAlert(caller, withoutCloses.getFirst(), 1.0, 10.0, null, null, null),
        McpErrorCode.DOMAIN_ERROR, "gt.mcp.alert.no.reference");
  }

  // -----------------------------------------------------------------------------------------------------------------
  // Scope over HTTP and in the executor
  // -----------------------------------------------------------------------------------------------------------------

  @Test
  @Order(40)
  @DisplayName("A READ token calling create_position_alert gets HTTP 403 with an insufficient_scope challenge")
  void readTokenIsRefusedByTheFilter() {
    String header = mcpRequest(readToken, "tools/call",
        Map.of("name", "create_position_alert", "arguments", Map.of("idSecuritycurrency", idSecurity,
            "gainPercentage", 10)))
        .exchange().expectStatus().isForbidden().returnResult(String.class).getResponseHeaders()
        .getFirst(HttpHeaders.WWW_AUTHENTICATE);
    assertThat(header).contains("error=\"insufficient_scope\"").contains("mcp.write");
    assertThat(strategyCount()).isZero();
  }

  @Test
  @Order(41)
  @DisplayName("The executor refuses a READ caller for a WRITE tool before any limit is touched")
  void executorChecksTheScope() {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setAttribute(AccessTokenPrincipal.REQUEST_ATTRIBUTE,
        new AccessTokenPrincipal(user.getIdUser(), null, AccessTokenScope.READ));
    RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    try {
      boolean[] ran = { false };
      var result = executor.execute("create_price_alert", AccessTokenScope.WRITE, false, _ -> {
        ran[0] = true;
        return null;
      });
      assertThat(result.isError()).isTrue();
      String text = ((TextContent) result.content().getFirst()).text();
      assertThat(JSON.readTree(text).get("code").asString()).isEqualTo("INSUFFICIENT_SCOPE");
      assertThat(ran[0]).isFalse();
      assertThat(changeCount("McpToolCall")).isZero();
    } finally {
      RequestContextHolder.resetRequestAttributes();
    }
  }

  @Test
  @Order(42)
  @DisplayName("A WRITE token creates over HTTP, a READ token lists the alerts of all three types")
  void createAndListOverHttp() throws Exception {
    JsonNode created = tool(writeToken, "create_price_alert",
        Map.of("idSecuritycurrency", idSecurity, "currency", "CHF", "lowerValue", 120));
    assertThat(created.get("created").asBoolean()).isTrue();
    service.createPositionAlert(caller(AccessTokenScope.WRITE), idSecurity, 10.0, null, null, null);
    service.createPriceChangeAlert(caller(AccessTokenScope.WRITE), idSecurity, 1.0, 10.0, null, null, null);

    JsonNode list = tool(readToken, "list_alerts", Map.of());
    List<String> types = new ArrayList<>();
    list.get("alerts").forEach(a -> types.add(a.get("type").asString()));
    assertThat(types).containsExactlyInAnyOrder("price", "position", "price_change");
    assertThat(list.get("page").get("totalCount").asInt()).isEqualTo(3);
  }

  // -----------------------------------------------------------------------------------------------------------------
  // delete_alert
  // -----------------------------------------------------------------------------------------------------------------

  @Test
  @Order(50)
  @DisplayName("delete_alert removes the own alert and keeps the node; a second call is NOT_OWNED")
  void deleteOwnAlert() throws Exception {
    Integer id = createLower120().alert().idAlgoStrategy();
    McpCaller caller = caller(AccessTokenScope.WRITE);
    assertThat(service.deleteAlert(caller, id).deleted()).isTrue();
    assertThat(strategies.findById(id)).isEmpty();
    assertThat(algoSecurities.findByIdTenantAndIdAlgoSecurityParentIsNull(idTenant)).hasSize(1);
    assertCode(() -> service.deleteAlert(caller, id), McpErrorCode.NOT_OWNED, null);
  }

  @Test
  @Order(51)
  @DisplayName("delete_alert refuses a strategy inside a hierarchy of the same tenant")
  void deleteRefusesHierarchyStrategy() {
    Integer id = createHierarchyStrategy();
    assertCode(() -> service.deleteAlert(caller(AccessTokenScope.WRITE), id), McpErrorCode.NOT_OWNED, null);
    assertThat(strategies.findById(id)).isPresent();
  }

  // -----------------------------------------------------------------------------------------------------------------

  private PriceAlert createLower120() throws Exception {
    return service.createPriceAlert(caller(AccessTokenScope.WRITE), idSecurity, "CHF", 120.0, null, null, null);
  }

  private McpCaller caller(AccessTokenScope scope) {
    return new McpCaller(user.getIdUser(), idTenant, null, scope, user.createAndGetJavaLocale(), user.getLanguage(),
        user.getLocaleStr(), LocalDate.now(ZoneOffset.UTC), ZoneOffset.UTC);
  }

  /** The authentication the token filter installs: the user as details of the security context. */
  private static void authenticate(User user) {
    UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(user.getUsername(), "",
        List.of());
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, McpErrorCode code,
      String messageKey) {
    assertThatThrownBy(call).isInstanceOfSatisfying(McpToolException.class, e -> {
      assertThat(e.getCode()).isEqualTo(code);
      if (messageKey != null) {
        assertThat(e.getMessageKey()).isEqualTo(messageKey);
      }
    });
  }

  private AlgoStrategy strategy(Integer id) {
    return new TransactionTemplate(transactionManager).execute(_ -> {
      AlgoStrategy strategy = strategies.findById(id).orElseThrow();
      strategy.getAlgoRuleStrategyParamMap().size();
      return strategy;
    });
  }

  private int strategyCount() {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM algo_strategy s JOIN algo_rule_strategy r ON r.id_algo_rule_strategy = s.id_algo_rule_strategy WHERE r.id_tenant = ?", Integer.class,
        idTenant);
  }

  private int changeCount(String entityName) {
    return jdbcTemplate.queryForObject("""
        SELECT COALESCE(SUM(count_insert + count_update + count_delete), 0) FROM user_entity_change_count
        WHERE id_user = ? AND entity_name = ?""", Integer.class, user.getIdUser(), entityName);
  }

  private void setLastPrice(Integer idSecuritycurrency, double price) {
    jdbcTemplate.update("UPDATE securitycurrency SET s_last = ?, s_timestamp = ? WHERE id_securitycurrency = ?", price,
        LocalDateTime.now(ZoneOffset.UTC), idSecuritycurrency);
    entityManagerFactory.getCache().evictAll();
  }

  /** A close on the previous UTC day, the reference of a price change alert over one day. */
  private void insertYesterdaysClose() {
    LocalDate yesterday = LocalDate.now(ZoneOffset.UTC).minusDays(1);
    Integer existing = jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM historyquote WHERE id_securitycurrency = ? AND date = ?", Integer.class, idSecurity,
        yesterday);
    if (existing == 0) {
      jdbcTemplate.update("INSERT INTO historyquote (id_securitycurrency, date, close, create_type) VALUES (?, ?, 110, 0)",
          idSecurity, yesterday);
      insertedHistoryquote = jdbcTemplate.queryForObject(
          "SELECT id_history_quote FROM historyquote WHERE id_securitycurrency = ? AND date = ?", Integer.class,
          idSecurity, yesterday);
    }
  }

  /** Ten units at 100 in a portfolio of the own tenant, the open position of the position alert. */
  private void bookPurchase() {
    new TransactionTemplate(transactionManager).executeWithoutResult(_ -> {
      Portfolio portfolio = new Portfolio(idTenant, "MCP alert", "CHF");
      em.persist(portfolio);
      Cashaccount cashaccount = new Cashaccount("MCP alert CHF", 0.0, "CHF", portfolio);
      cashaccount.setIdTenant(idTenant);
      cashaccount.setBorrowingRate(0.0);
      em.persist(cashaccount);
      Securityaccount securityaccount = new Securityaccount("MCP alert securities", portfolio);
      securityaccount.setIdTenant(idTenant);
      securityaccount.setTradingPlatformPlan(em
          .createQuery("SELECT p FROM TradingPlatformPlan p", TradingPlatformPlan.class).setMaxResults(1)
          .getSingleResult());
      em.persist(securityaccount);
      Transaction purchase = new Transaction(cashaccount, -PURCHASE_UNITS * PURCHASE_PRICE,
          TransactionType.ACCUMULATE, PURCHASE_TIME);
      purchase.setIdTenant(idTenant);
      purchase.setTaxableInterest(false);
      purchase.setSecuritycurrency(em.find(Security.class, idSecurity));
      purchase.setIdSecurityaccount(securityaccount.getIdSecuritycashAccount());
      purchase.setUnits(PURCHASE_UNITS);
      purchase.setQuotation(PURCHASE_PRICE);
      em.persist(purchase);
    });
  }

  /** A strategy below the AlgoTop of a hierarchy of the own tenant, which delete_alert must not reach. */
  private Integer createHierarchyStrategy() {
    return new TransactionTemplate(transactionManager).execute(_ -> {
      Watchlist watchlist = new Watchlist(idTenant, "MCP alert universe");
      em.persist(watchlist);
      AlgoTop top = new AlgoTop();
      top.setIdTenant(idTenant);
      top.setName("MCP alert hierarchy");
      top.setPercentage(100f);
      top.setIdWatchlist(watchlist.getId());
      em.persist(top);
      AlgoAssetclass bucket = new AlgoAssetclass();
      bucket.setIdTenant(idTenant);
      bucket.setIdAlgoAssetclassParent(top.getId());
      bucket.setName("MCP alert bucket");
      bucket.setPercentage(100f);
      em.persist(bucket);
      AlgoSecurity member = new AlgoSecurity();
      member.setIdTenant(idTenant);
      member.setIdAlgoSecurityParent(bucket.getId());
      member.setSecurity(em.find(Security.class, idSecurity));
      member.setPercentage(100f);
      em.persist(member);
      AlgoStrategy strategy = new AlgoStrategy();
      strategy.setIdTenant(idTenant);
      strategy.setIdAlgoAssetclassSecurity(member.getId());
      strategy.setAlgoStrategyImplementations(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_ABSOLUTE_PRICE);
      strategy.setStrategyConfig("{\"lowerValue\":120}");
      em.persist(strategy);
      return strategy.getId();
    });
  }

  private String personalToken(AccessTokenScope scope) {
    String plain = UserAccessToken.TOKEN_PREFIX + UUID.randomUUID().toString().replace("-", "");
    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
    tokens.save(new UserAccessToken(user.getIdUser(), "mcp-alert-" + scope, UserAccessToken.hashToken(plain),
        plain.substring(0, UserAccessToken.DISPLAY_PREFIX_LENGTH), scope, now, now.plusDays(1)));
    return plain;
  }

  private User createUser() {
    String nickname = EMAIL.substring(0, EMAIL.indexOf('@'));
    User created = new User(EMAIL, new BCryptPasswordEncoder().encode("A123abcd"), nickname, "en", 0);
    created.setEnabled(true);
    created.setRoles(List.of(roles.findByRolename(Role.ROLE_USER)));
    created = users.saveAndFlush(created);
    created.setIdTenant(tenants
        .saveAndFlush(new Tenant(nickname, "CHF", created.getIdUser(), TenantKindType.MAIN, false)).getIdTenant());
    return users.saveAndFlush(created);
  }

  /** Deletes the account of this class, including one a failed earlier run left behind. */
  private void removeUser() {
    new TransactionTemplate(transactionManager).executeWithoutResult(_ -> users.findByEmail(EMAIL).ifPresent(u -> {
      jdbcTemplate.update("DELETE FROM entity_limit WHERE id_user = ?", u.getIdUser());
      if (u.getIdTenant() == null) {
        jdbcTemplate.update("DELETE FROM user WHERE id_user = ?", u.getIdUser());
      } else {
        new MySqlDeleteMyData(jdbcTemplate, u).deleteMyData();
      }
    }));
  }

  private JsonNode tool(String token, String name, Map<String, Object> args) {
    String body = mcpRequest(token, "tools/call", Map.of("name", name, "arguments", args)).exchange().expectStatus()
        .isOk().expectBody(String.class).returnResult().getResponseBody();
    JsonNode result = JSON.readTree(body).get("result");
    assertThat(result.get("isError").asBoolean()).as(result.toString()).isFalse();
    return JSON.readTree(result.get("content").get(0).get("text").asString());
  }

  private RequestHeadersSpec<?> mcpRequest(String token, String method, Map<String, Object> params) {
    return restTestClient.post().uri(MCP).header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM).contentType(MediaType.APPLICATION_JSON)
        .body(JSON.writeValueAsString(
            Map.of("jsonrpc", "2.0", "id", ++requestId, "method", method, "params", params)));
  }
}
