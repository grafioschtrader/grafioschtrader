package grafioschtrader.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.BaseConstants;
import grafiosch.entities.Globalparameters;
import grafiosch.entities.Role;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.TenantAccess;
import grafiosch.entities.User;
import grafiosch.exportdelete.DeleteScope;
import grafiosch.exportdelete.MySqlDeleteMyData;
import grafiosch.repository.RoleJpaRepository;
import grafiosch.repository.TenantAccessJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafiosch.types.TaskDataExecPriority;
import grafiosch.types.TenantAccessLevel;
import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.entities.Tenant;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.service.AlgoReplayRunRegistry;
import grafioschtrader.task.exec.CopyTenantToDemoAccountsTask;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManagerFactory;

/**
 * The nightly reset of the demo accounts against the test database. The demo accounts use addresses of the demo pattern
 * of {@code application.properties} ({@code gt5@grafioschtrader.info}, {@code gt6@grafioschtrader.info}), which the
 * test database holds nowhere else. The reset commits in its own transactions, so this class is not transactional:
 * every test removes the fixture of a previous failed run first and its own afterwards.
 */
@GTIntegrationTestContext
class DemoAccountResetTest {

  private static final String DEMO = "gt5@grafioschtrader.info";
  private static final String DEMO_2 = "gt6@grafioschtrader.info";
  private static final String SOURCE = "demo-reset-source@test.local";
  private static final String OTHER = "demo-reset-other@test.local";
  private static final String VIEWER = "demo-reset-viewer@test.local";
  private static final String CLIENT = "demo-reset-client@test.local";
  private static final String FOREIGN_CLIENT = "demo-reset-foreign@test.local";
  /** Users of the fixture, in the order the cleanup removes them. */
  private static final List<String> FIXTURE_USERS = List.of(VIEWER, CLIENT, FOREIGN_CLIENT, DEMO, DEMO_2, OTHER,
      SOURCE);
  private static final String NOTE = "demo-reset-test";

  @Autowired
  private CopyTenantToDemoAccountsTask task;
  @Autowired
  private UserJpaRepository users;
  @Autowired
  private RoleJpaRepository roles;
  @Autowired
  private TenantJpaRepository tenants;
  @Autowired
  private TenantAccessJpaRepository grants;
  @Autowired
  private AlgoReplayRunRegistry replayRegistry;
  @Autowired
  private JdbcTemplate jdbc;
  @Autowired
  private EntityManagerFactory emf;
  @Autowired
  private PlatformTransactionManager transactionManager;

  private Integer idSecurity;
  private String isin;
  private Integer idTradingPlatformPlan;
  private Integer originalSourceDE;
  private Integer originalSourceEN;
  private User source;
  private User other;

  @BeforeEach
  void fixture() {
    removeFixture();
    Map<String, Object> security = jdbc.queryForMap("""
        SELECT s.id_securitycurrency, s.isin FROM security s WHERE s.id_tenant_private IS NULL AND s.isin IS NOT NULL
        ORDER BY s.id_securitycurrency LIMIT 1""");
    idSecurity = ((Number) security.get("id_securitycurrency")).intValue();
    isin = (String) security.get("isin");
    idTradingPlatformPlan = jdbc.queryForObject(
        "SELECT id_trading_platform_plan FROM trading_platform_plan ORDER BY id_trading_platform_plan LIMIT 1",
        Integer.class);
    originalSourceDE = sourceParameter(GlobalParamKeyDefault.GLOB_KEY_SOURCE_DEMO_ID_TENANT_DE);
    originalSourceEN = sourceParameter(GlobalParamKeyDefault.GLOB_KEY_SOURCE_DEMO_ID_TENANT_EN);
    source = createUser(SOURCE, false, null);
    other = createUser(OTHER, false, null);
    fillTenant(source);
    jdbc.update("INSERT INTO user_dashboard (id_user, layout) VALUES (?, '{}')", source.getIdUser());
    // Both languages read the same source; there are no German demo accounts in the test database
    setSourceParameter(GlobalParamKeyDefault.GLOB_KEY_SOURCE_DEMO_ID_TENANT_DE, source.getIdTenant());
    setSourceParameter(GlobalParamKeyDefault.GLOB_KEY_SOURCE_DEMO_ID_TENANT_EN, source.getIdTenant());
  }

  @AfterEach
  void restore() {
    setSourceParameter(GlobalParamKeyDefault.GLOB_KEY_SOURCE_DEMO_ID_TENANT_DE, originalSourceDE);
    setSourceParameter(GlobalParamKeyDefault.GLOB_KEY_SOURCE_DEMO_ID_TENANT_EN, originalSourceEN);
    removeFixture();
  }

  @Test
  @DisplayName("Zero sources prevent scheduling and leave demo data untouched even for an already queued reset")
  void disabledSourcesSkipReset() {
    User demo = createUser(DEMO, false, null);
    Fill old = fillTenant(demo);
    setSourceParameter(GlobalParamKeyDefault.GLOB_KEY_SOURCE_DEMO_ID_TENANT_DE, 0);
    setSourceParameter(GlobalParamKeyDefault.GLOB_KEY_SOURCE_DEMO_ID_TENANT_EN, 0);

    task.createCopyTenantToDemoAccountsTask();
    assertThat(count("SELECT COUNT(*) FROM task_data_change WHERE id_task = ?",
        TaskTypeExtended.COPY_SOURCE_ACCOUNT_TO_DEMO_ACCOUNTS.getValue())).isZero();
    runScheduled();

    assertThat(count("SELECT COUNT(*) FROM portfolio WHERE id_portfolio = ?", old.idPortfolio)).isOne();
    assertThat(queuedTasks(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT, demo.getIdTenant(), "Tenant"))
        .isZero();
  }

  @Test
  @DisplayName("A queued retry skips a disabled language while another source is still configured")
  void disabledLanguageSkipsRetry() {
    User demo = createUser(DEMO, false, null);
    Fill old = fillTenant(demo);
    setSourceParameter(GlobalParamKeyDefault.GLOB_KEY_SOURCE_DEMO_ID_TENANT_EN, 0);
    TaskDataChange retry = new TaskDataChange(TaskTypeExtended.COPY_SOURCE_ACCOUNT_TO_DEMO_ACCOUNTS,
        TaskDataExecPriority.PRIO_LOW, LocalDateTime.now(), demo.getIdUser(), User.class.getSimpleName());
    retry.setOldValueNumber(1d);
    task.doWork(retry);
    assertThat(count("SELECT COUNT(*) FROM portfolio WHERE id_portfolio = ?", old.idPortfolio)).isOne();
  }

  @Test
  @DisplayName("The reset removes transfers, applications, algorithmic data, grants, viewers and the own clients")
  void resetRemovesRelationsAndBlockingRows() {
    User demo = createUser(DEMO, false, null);
    Fill old = fillTenant(demo);
    Integer idAlgoTop = insert("INSERT INTO algo_top_asset_security (dtype, id_tenant) VALUES ('T', ?)",
        demo.getIdTenant());
    jdbc.update("INSERT INTO algo_assetclass_security (id_algo_assetclass_security) VALUES (?)", idAlgoTop);
    jdbc.update("INSERT INTO algo_top (id_algo_assetclass_security, name, id_watchlist) VALUES (?, 'Demo top', ?)",
        idAlgoTop, old.idWatchlist);
    User viewer = createUser(VIEWER, true, demo.getIdTenant());
    Integer idForward = insert(
        "INSERT INTO mail_setting_forward (id_user, message_com_type, id_user_redirect) VALUES (?, 0, ?)",
        other.getIdUser(), viewer.getIdUser());
    grants.save(new TenantAccess(other.getIdUser(), demo.getIdTenant(), TenantAccessLevel.READ));
    User client = createClient(CLIENT, demo.getIdUser());
    grants.save(new TenantAccess(demo.getIdUser(), client.getIdTenant(), TenantAccessLevel.MANAGE));
    User foreignClient = createClient(FOREIGN_CLIENT, other.getIdUser());
    grants.save(new TenantAccess(demo.getIdUser(), foreignClient.getIdTenant(), TenantAccessLevel.MANAGE));

    runScheduled();

    assertThat(count("SELECT COUNT(*) FROM security_transfer WHERE id_security_transfer = ?", old.idTransfer)).isZero();
    assertThat(
        count("SELECT COUNT(*) FROM security_action_application WHERE id_security_action_app = ?", old.idApplication))
            .isZero();
    assertThat(count("SELECT COUNT(*) FROM algo_top_asset_security WHERE id_tenant = ?", demo.getIdTenant())).isZero();
    assertThat(count("SELECT COUNT(*) FROM tenant_access WHERE id_user = ? OR id_tenant = ?", demo.getIdUser(),
        demo.getIdTenant())).isZero();
    assertThat(users.findById(viewer.getIdUser())).isEmpty();
    assertThat(
        jdbc.queryForObject("SELECT id_user_redirect FROM mail_setting_forward WHERE id_mail_setting_forward = ?",
            Integer.class, idForward)).isNull();
    assertThat(tenants.findById(client.getIdTenant())).isEmpty();
    assertThat(users.findById(client.getIdUser())).isEmpty();
    assertThat(tenants.findById(foreignClient.getIdTenant())).isPresent();
    assertThat(users.findById(demo.getIdUser())).isPresent();
  }

  @Test
  @DisplayName("Two resets in a row leave the demo copy of the source, and source and unrelated tenant unchanged")
  void resetWritesTheDemoCopy() {
    setSourceParameter(GlobalParamKeyDefault.GLOB_KEY_SOURCE_DEMO_ID_TENANT_DE, 0);
    User demo = createUser(DEMO, false, null);
    fillTenant(demo);
    jdbc.update("INSERT INTO user_dashboard (id_user, layout) VALUES (?, '{}')", demo.getIdUser());
    Fill unrelated = fillTenant(other);
    String sourceBefore = snapshot(source.getIdTenant());
    String otherBefore = snapshot(other.getIdTenant());

    runScheduled();
    String afterFirst = snapshot(demo.getIdTenant());
    setSourceParameter(GlobalParamKeyDefault.GLOB_KEY_SOURCE_DEMO_ID_TENANT_DE, null);
    runScheduled();

    Integer demoTenant = demo.getIdTenant();
    assertThat(snapshot(demoTenant)).isEqualTo(afterFirst).isEqualTo(sourceBefore);
    assertThat(snapshot(source.getIdTenant())).isEqualTo(sourceBefore);
    assertThat(snapshot(other.getIdTenant())).isEqualTo(otherBefore);
    assertThat(count("SELECT COUNT(*) FROM portfolio WHERE id_portfolio = ?", unrelated.idPortfolio)).isOne();
    // Every reference of a copied transaction stays inside the demo tenant
    assertThat(count("""
        SELECT COUNT(*) FROM transaction t JOIN securitycashaccount c ON c.id_securitycash_account = t.id_cash_account
        LEFT JOIN securitycashaccount s ON s.id_securitycash_account = t.id_security_account
        WHERE t.id_tenant = ? AND (c.id_tenant <> t.id_tenant OR s.id_tenant <> t.id_tenant)""", demoTenant)).isZero();
    assertThat(count("""
        SELECT COUNT(*) FROM security_transfer st JOIN transaction s ON s.id_transaction = st.id_transaction_sell
        JOIN transaction b ON b.id_transaction = st.id_transaction_buy WHERE st.id_tenant = ? AND s.id_tenant = ?
        AND b.id_tenant = ? AND s.id_security_transfer = st.id_security_transfer
        AND b.id_security_transfer = st.id_security_transfer""", demoTenant, demoTenant, demoTenant)).isOne();
    assertThat(count(
        """
            SELECT COUNT(*) FROM security_action_application a JOIN transaction s ON s.id_transaction = a.id_transaction_sell
            JOIN transaction b ON b.id_transaction = a.id_transaction_buy WHERE a.id_tenant = ? AND s.id_tenant = ?
            AND b.id_tenant = ? AND s.id_security_action_app = a.id_security_action_app
            AND b.id_security_action_app = a.id_security_action_app""",
        demoTenant, demoTenant, demoTenant)).isOne();
    assertThat(count("""
        SELECT COUNT(*) FROM tenant t JOIN watchlist w ON w.id_watchlist = t.id_watchlist_performance
        WHERE t.id_tenant = ? AND w.id_tenant = ? AND t.id_algo_top IS NULL""", demoTenant, demoTenant)).isOne();
    assertThat(count("SELECT COUNT(*) FROM user_dashboard WHERE id_user = ?", demo.getIdUser())).isZero();
    assertThat(queuedTasks(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT, demoTenant, "Tenant")).isPositive();
  }

  @Test
  @DisplayName("A running simulation postpones only its own account by a retry; the other account is reset")
  void runningSimulationQueuesRetry() {
    User demo = createUser(DEMO, false, null);
    fillTenant(demo);
    User busy = createUser(DEMO_2, false, null);
    Fill busyFill = fillTenant(busy);
    Integer idSimulation = insert("""
        INSERT INTO tenant (tenant_name, create_id_user, tenant_kind_type, currency, id_parent_tenant)
        VALUES ('Demo reset simulation', ?, ?, 'CHF', ?)""", busy.getIdUser(),
        TenantKindType.SIMULATION_COPY.getValue(), busy.getIdTenant());
    String sourceBefore = snapshot(source.getIdTenant());
    assertThat(replayRegistry.reserve(idSimulation)).isTrue();
    try {
      runScheduled();
    } finally {
      replayRegistry.release(idSimulation);
    }

    assertThat(snapshot(demo.getIdTenant())).isEqualTo(sourceBefore);
    assertThat(count("SELECT COUNT(*) FROM portfolio WHERE id_portfolio = ?", busyFill.idPortfolio)).isOne();
    assertThat(count("SELECT COUNT(*) FROM tenant WHERE id_tenant = ?", idSimulation)).isOne();
    assertThat(count("""
        SELECT COUNT(*) FROM task_data_change WHERE id_task = ? AND id_entity = ? AND entity = 'User'
        AND old_value_number = 1""", TaskTypeExtended.COPY_SOURCE_ACCOUNT_TO_DEMO_ACCOUNTS.getValue(),
        busy.getIdUser())).isOne();
    assertThat(queuedTasks(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT, busy.getIdTenant(), "Tenant"))
        .isZero();
    assertThat(snapshot(source.getIdTenant())).isEqualTo(sourceBefore);
  }

  @Test
  @DisplayName("A read-only login with a demo address is never reset, and its tenant keeps its data")
  void viewerWithDemoAddressIsNeverATarget() {
    User viewer = createUser(DEMO_2, true, other.getIdTenant());
    Fill otherFill = fillTenant(other);
    String otherBefore = snapshot(other.getIdTenant());

    assertThatThrownBy(this::runScheduled).isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("user " + viewer.getIdUser());

    assertThat(users.findById(viewer.getIdUser())).isPresent();
    assertThat(snapshot(other.getIdTenant())).isEqualTo(otherBefore);
    assertThat(count("SELECT COUNT(*) FROM portfolio WHERE id_portfolio = ?", otherFill.idPortfolio)).isOne();
  }

  @Test
  @DisplayName("A private instrument of the source reaches the demo account as its own clone, replaced at every reset")
  void privateInstrumentIsClonedForTheDemoAccount() {
    User demo = createUser(DEMO, false, null);
    Integer idPrivate = privateInstrument(source.getIdTenant());
    Integer idCa = jdbc.queryForObject("""
        SELECT id_securitycash_account FROM securitycashaccount WHERE id_tenant = ? AND dtype = 'C'""", Integer.class,
        source.getIdTenant());
    Integer idSa = jdbc.queryForObject("""
        SELECT MIN(id_securitycash_account) FROM securitycashaccount WHERE id_tenant = ? AND dtype = 'S'""",
        Integer.class, source.getIdTenant());
    jdbc.update("""
        INSERT INTO transaction (id_cash_account, id_security_account, id_securitycurrency, id_tenant, units,
        transaction_time, tt_date, quotation, transaction_type, cashaccount_amount, note)
        VALUES (?, ?, ?, ?, 10, '2024-01-15 12:00:00', '2024-01-15', 80, ?, -800, ?)""", idCa, idSa, idPrivate,
        source.getIdTenant(), TransactionType.ACCUMULATE.getValue(), NOTE);
    jdbc.update("""
        INSERT INTO watchlist_sec_cur (id_watchlist, id_securitycurrency) SELECT id_watchlist, ? FROM watchlist
        WHERE id_tenant = ?""", idPrivate, source.getIdTenant());
    jdbc.update("UPDATE portfolio SET id_benchmark = ? WHERE id_tenant = ?", idPrivate, source.getIdTenant());

    runScheduled();
    Integer firstClone = cloneOf(demo);
    runScheduled();
    Integer idClone = cloneOf(demo);

    assertThat(idClone).isNotEqualTo(idPrivate).isNotEqualTo(firstClone);
    assertThat(count("SELECT COUNT(*) FROM securitycurrency WHERE id_securitycurrency = ?", firstClone)).isZero();
    assertThat(count("SELECT COUNT(*) FROM transaction WHERE id_tenant = ? AND id_securitycurrency = ?",
        demo.getIdTenant(), idPrivate)).isZero();
    assertThat(count("""
        SELECT COUNT(*) FROM transaction WHERE id_tenant = ? AND id_securitycurrency = ? AND units = 10
        AND cashaccount_amount = -800""", demo.getIdTenant(), idClone)).isOne();
    assertThat(count("""
        SELECT COUNT(*) FROM watchlist_sec_cur ws JOIN watchlist w ON w.id_watchlist = ws.id_watchlist
        WHERE w.id_tenant = ? AND ws.id_securitycurrency = ?""", demo.getIdTenant(), idClone)).isOne();
    assertThat(count("""
        SELECT COUNT(*) FROM watchlist_sec_cur ws JOIN watchlist w ON w.id_watchlist = ws.id_watchlist
        WHERE w.id_tenant = ? AND ws.id_securitycurrency = ?""", demo.getIdTenant(), idPrivate)).isZero();
    assertThat(
        jdbc.queryForList("SELECT id_benchmark FROM portfolio WHERE id_tenant = ?", Integer.class, demo.getIdTenant()))
            .containsExactly(idClone);
    assertThat(jdbc.queryForMap("""
        SELECT s.name, s.currency, sc.id_connector_history, sc.id_connector_intra, s.id_connector_dividend,
        s.id_connector_split FROM security s JOIN securitycurrency sc ON sc.id_securitycurrency = s.id_securitycurrency
        WHERE s.id_securitycurrency = ?""", idClone)).containsEntry("name", "Demo reset private")
        .containsEntry("currency", "CHF").containsEntry("id_connector_history", null)
        .containsEntry("id_connector_intra", null).containsEntry("id_connector_dividend", null)
        .containsEntry("id_connector_split", null);
    for (String table : List.of("historyquote", "historyquote_period", "securitysplit", "dividend")) {
      assertThat(count("SELECT COUNT(*) FROM " + table + " WHERE id_securitycurrency = ?", idClone)).as(table)
          .isEqualTo(count("SELECT COUNT(*) FROM " + table + " WHERE id_securitycurrency = ?", idPrivate)).isPositive();
    }
    assertThat(
        jdbc.queryForObject("SELECT SUM(close) FROM historyquote WHERE id_securitycurrency = ?", Double.class, idClone))
            .isEqualTo(181.0);
    assertThat(count("SELECT COUNT(*) FROM security WHERE id_tenant_private = ?", source.getIdTenant())).isOne();
  }

  /** The only instrument private to the demo tenant. */
  private Integer cloneOf(User demo) {
    return jdbc.queryForObject("SELECT id_securitycurrency FROM security WHERE id_tenant_private = ?", Integer.class,
        demo.getIdTenant());
  }

  /**
   * An instrument private to a tenant, with the stock exchange and asset class of the shared fixture instrument, two
   * end-of-day prices, a price period, a split and a dividend.
   */
  private Integer privateInstrument(Integer idTenant) {
    Integer id = insert("""
        INSERT INTO securitycurrency (dtype, created_by, last_modified_by, version, gt_net_lastprice_send,
        gt_net_historical_send) VALUES ('S', ?, ?, 0, 0, 0)""", source.getIdUser(), source.getIdUser());
    jdbc.update("""
        INSERT INTO security (id_securitycurrency, name, currency, active_from_date, active_to_date, dist_frequency,
        denomination, leverage_factor, id_stockexchange, id_asset_class, id_tenant_private)
        SELECT ?, 'Demo reset private', 'CHF', '2011-01-01', '2036-01-01', 0, 100, 1, id_stockexchange,
        id_asset_class, ? FROM security WHERE id_securitycurrency = ?""", id, idTenant, idSecurity);
    jdbc.update("""
        INSERT INTO historyquote (id_securitycurrency, date, close, create_type) VALUES (?, '2024-01-15', 80, 1),
        (?, '2024-06-14', 101, 1)""", id, id);
    jdbc.update("""
        INSERT INTO historyquote_period (id_securitycurrency, from_date, to_date, price, create_type)
        VALUES (?, '2011-01-01', '2036-01-01', 80, 1)""", id);
    jdbc.update("""
        INSERT INTO securitysplit (id_securitycurrency, split_date, from_factor, to_factor, create_type)
        VALUES (?, '2024-03-01', 1, 2, 1)""", id);
    jdbc.update("""
        INSERT INTO dividend (id_securitycurrency, ex_date, amount, amount_adjusted, currency, create_type)
        VALUES (?, '2024-05-02', 1.5, 1.5, 'CHF', 1)""", id);
    return id;
  }

  // ---------------------------------------------------------------------------------------------------------------

  private void runScheduled() {
    task.doWork(
        new TaskDataChange(TaskTypeExtended.COPY_SOURCE_ACCOUNT_TO_DEMO_ACCOUNTS, TaskDataExecPriority.PRIO_LOW));
    emf.getCache().evictAll();
  }

  /** Ids of the rows that {@link #fillTenant} wrote into one tenant. */
  private record Fill(Integer idPortfolio, Integer idWatchlist, Integer idTransfer, Integer idApplication) {
  }

  /**
   * Writes a small portfolio into a tenant: two security accounts and a cash account, a purchase, a transfer between
   * the accounts with its two transactions, an ISIN change application with its two transactions and a watchlist that
   * is the performance watchlist of the tenant.
   */
  private Fill fillTenant(User owner) {
    Integer idTenant = owner.getIdTenant();
    Integer idPortfolio = insert("INSERT INTO portfolio (id_tenant, name, currency) VALUES (?, ?, 'CHF')", idTenant,
        "Demo reset " + idTenant);
    Integer sa1 = securityaccount(idTenant, idPortfolio, "Depot A");
    Integer sa2 = securityaccount(idTenant, idPortfolio, "Depot B");
    Integer ca = insert("""
        INSERT INTO securitycashaccount (name, id_portfolio, dtype, id_tenant) VALUES ('Konto', ?, 'C', ?)""",
        idPortfolio, idTenant);
    jdbc.update("INSERT INTO cashaccount (id_securitycash_account, currency) VALUES (?, 'CHF')", ca);
    transaction(idTenant, ca, sa1, TransactionType.ACCUMULATE, 10, LocalDate.of(2024, 1, 10));
    Integer sell = transaction(idTenant, ca, sa1, TransactionType.REDUCE, 4, LocalDate.of(2024, 2, 1));
    Integer buy = transaction(idTenant, ca, sa2, TransactionType.ACCUMULATE, 4, LocalDate.of(2024, 2, 1));
    Integer idTransfer = insert("""
        INSERT INTO security_transfer (id_tenant, id_security, id_securityaccount_source, id_securityaccount_target,
        transfer_date, units, quotation, id_transaction_sell, id_transaction_buy, note)
        VALUES (?, ?, ?, ?, '2024-02-01', 4, 100, ?, ?, ?)""", idTenant, idSecurity, sa1, sa2, sell, buy, NOTE);
    jdbc.update("UPDATE transaction SET id_security_transfer = ? WHERE id_transaction IN (?, ?)", idTransfer, sell,
        buy);
    Integer idAction = jdbc
        .queryForList("SELECT id_security_action FROM security_action WHERE note = ?", Integer.class, NOTE).stream()
        .findFirst().orElseGet(() -> insert("""
            INSERT INTO security_action (id_security_old, isin_old, action_date, created_by, note)
            VALUES (?, ?, '2024-03-01', ?, ?)""", idSecurity, isin, source.getIdUser(), NOTE));
    Integer actionSell = transaction(idTenant, ca, sa1, TransactionType.REDUCE, 6, LocalDate.of(2024, 3, 1));
    Integer actionBuy = transaction(idTenant, ca, sa1, TransactionType.ACCUMULATE, 6, LocalDate.of(2024, 3, 1));
    Integer idApplication = insert("""
        INSERT INTO security_action_application (id_security_action, id_tenant, id_transaction_sell, id_transaction_buy,
        applied_time) VALUES (?, ?, ?, ?, '2024-03-01 12:00:00')""", idAction, idTenant, actionSell, actionBuy);
    jdbc.update("UPDATE transaction SET id_security_action_app = ? WHERE id_transaction IN (?, ?)", idApplication,
        actionSell, actionBuy);
    Integer idWatchlist = insert("INSERT INTO watchlist (id_tenant, name) VALUES (?, 'Demo reset')", idTenant);
    jdbc.update("INSERT INTO watchlist_sec_cur (id_watchlist, id_securitycurrency) VALUES (?, ?)", idWatchlist,
        idSecurity);
    jdbc.update("UPDATE tenant SET id_watchlist_performance = ? WHERE id_tenant = ?", idWatchlist, idTenant);
    return new Fill(idPortfolio, idWatchlist, idTransfer, idApplication);
  }

  private Integer securityaccount(Integer idTenant, Integer idPortfolio, String name) {
    Integer id = insert("""
        INSERT INTO securitycashaccount (name, id_portfolio, dtype, id_tenant) VALUES (?, ?, 'S', ?)""", name,
        idPortfolio, idTenant);
    jdbc.update("INSERT INTO securityaccount (id_securitycash_account, id_trading_platform_plan) VALUES (?, ?)", id,
        idTradingPlatformPlan);
    return id;
  }

  private Integer transaction(Integer idTenant, Integer ca, Integer sa, TransactionType type, double units,
      LocalDate date) {
    double amount = (type == TransactionType.REDUCE ? 1 : -1) * units * 100;
    return insert("""
        INSERT INTO transaction (id_cash_account, id_security_account, id_securitycurrency, id_tenant, units,
        transaction_time, tt_date, quotation, transaction_type, cashaccount_amount, note)
        VALUES (?, ?, ?, ?, ?, ?, ?, 100, ?, ?, ?)""", ca, sa, idSecurity, idTenant, units, date.atTime(12, 0), date,
        type.getValue(), amount, NOTE);
  }

  /**
   * A comparable picture of the data of a tenant without its ids: names of portfolios and accounts, the transactions
   * with their account names, transfers, applications and watchlists.
   */
  private String snapshot(Integer idTenant) {
    List<String> parts = new ArrayList<>();
    parts.addAll(
        jdbc.queryForList("SELECT CONCAT(name, '/', dtype) FROM securitycashaccount WHERE id_tenant = ? ORDER BY name",
            String.class, idTenant));
    parts.addAll(jdbc.queryForList("""
        SELECT CONCAT(c.name, '/', IFNULL(s.name, '-'), '/', t.transaction_type, '/', t.units, '/', t.tt_date, '/',
        t.id_security_transfer IS NOT NULL, '/', t.id_security_action_app IS NOT NULL)
        FROM transaction t JOIN securitycashaccount c ON c.id_securitycash_account = t.id_cash_account
        LEFT JOIN securitycashaccount s ON s.id_securitycash_account = t.id_security_account
        WHERE t.id_tenant = ? ORDER BY 1""", String.class, idTenant));
    parts.addAll(jdbc.queryForList("""
        SELECT CONCAT('transfer/', units, '/', transfer_date) FROM security_transfer WHERE id_tenant = ? ORDER BY 1""",
        String.class, idTenant));
    parts.addAll(jdbc.queryForList("""
        SELECT CONCAT('application/', id_security_action, '/', is_reversed) FROM security_action_application
        WHERE id_tenant = ? ORDER BY 1""", String.class, idTenant));
    parts.addAll(jdbc.queryForList(
        """
            SELECT CONCAT('watchlist/', w.name, '/', COUNT(sc.id_securitycurrency)) FROM watchlist w
            LEFT JOIN watchlist_sec_cur sc ON sc.id_watchlist = w.id_watchlist WHERE w.id_tenant = ? GROUP BY w.id_watchlist,
            w.name ORDER BY 1""",
        String.class, idTenant));
    return String.join("\n", parts);
  }

  private User createUser(String email, boolean readOnly, Integer idTenant) {
    String nickname = email.substring(0, email.indexOf('@')).replace('.', '-');
    User user = new User(email, new BCryptPasswordEncoder().encode("A123abcd"), nickname, "en", 0);
    user.setEnabled(true);
    user.setHomeTenantReadOnly(readOnly);
    user.setRoles(List.of(roles.findByRolename(Role.ROLE_USER)));
    user = users.saveAndFlush(user);
    if (idTenant == null) {
      idTenant = tenants.saveAndFlush(new Tenant(nickname, "CHF", user.getIdUser(), TenantKindType.MAIN, false))
          .getIdTenant();
    }
    user.setIdTenant(idTenant);
    return users.saveAndFlush(user);
  }

  /** A managed client: a tenant created by the advisor whose only user is a read-only login. */
  private User createClient(String email, Integer idAdvisor) {
    Integer idTenant = tenants.saveAndFlush(
        new Tenant("Client " + email.substring(11, email.indexOf('@')), "CHF", idAdvisor, TenantKindType.MAIN, false))
        .getIdTenant();
    return createUser(email, true, idTenant);
  }

  /**
   * Removes read-only logins first, with the scope that keeps the data of their tenant, then the owners with their
   * whole account. A tenant left without any user, such as a managed client, goes with its last login.
   */
  private void removeFixture() {
    new TransactionTemplate(transactionManager).executeWithoutResult(_ -> {
      // The shared action must outlive its applications, but its creator is one of the users removed below.
      jdbc.update("UPDATE security_action SET created_by = ? WHERE note = ?", BaseConstants.SYSTEM_ID_USER, NOTE);
      for (String email : FIXTURE_USERS) {
        users.findByEmail(email).filter(User::isHomeTenantReadOnly).ifPresent(this::removeUser);
      }
      for (String email : FIXTURE_USERS) {
        users.findByEmail(email).ifPresent(this::removeUser);
      }
      jdbc.update("DELETE FROM security_action WHERE note = ?", NOTE);
      jdbc.update("DELETE FROM task_data_change WHERE id_task = ?",
          TaskTypeExtended.COPY_SOURCE_ACCOUNT_TO_DEMO_ACCOUNTS.getValue());
    });
    emf.getCache().evictAll();
  }

  private void removeUser(User user) {
    Integer idTenant = user.getIdTenant();
    jdbc.update("DELETE FROM tenant_access WHERE id_user = ? OR id_tenant = ?", user.getIdUser(), idTenant);
    jdbc.update("UPDATE mail_setting_forward SET id_user_redirect = NULL WHERE id_user_redirect = ?", user.getIdUser());
    jdbc.update("DELETE FROM task_data_change WHERE entity = 'Tenant' AND id_entity = ?", idTenant);
    if (user.isHomeTenantReadOnly()) {
      new MySqlDeleteMyData(jdbc, user, DeleteScope.USER).deleteMyData();
      jdbc.update("DELETE FROM user WHERE id_user = ?", user.getIdUser());
      jdbc.update("DELETE FROM tenant WHERE id_tenant = ? AND NOT EXISTS (SELECT 1 FROM user WHERE id_tenant = ?)",
          idTenant, idTenant);
    } else if (idTenant != null && count("SELECT COUNT(*) FROM tenant WHERE id_tenant = ?", idTenant) > 0) {
      jdbc.update("DELETE FROM tenant WHERE id_parent_tenant = ?", idTenant);
      new MySqlDeleteMyData(jdbc, user).deleteMyData();
    } else {
      jdbc.update("DELETE FROM user WHERE id_user = ?", user.getIdUser());
    }
  }

  private Integer sourceParameter(String key) {
    List<Integer> values = jdbc.queryForList("SELECT property_int FROM globalparameters WHERE property_name = ?",
        Integer.class, key);
    return values.isEmpty() ? null : values.getFirst();
  }

  private void setSourceParameter(String key, Integer idTenant) {
    jdbc.update("UPDATE globalparameters SET property_int = ? WHERE property_name = ?", idTenant, key);
    emf.getCache().evict(Globalparameters.class);
  }

  private long queuedTasks(TaskTypeExtended type, Integer idEntity, String entity) {
    return count("SELECT COUNT(*) FROM task_data_change WHERE id_task = ? AND id_entity = ? AND entity = ?",
        type.getValue(), idEntity, entity);
  }

  private long count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }

  private Integer insert(String sql, Object... args) {
    KeyHolder keys = new GeneratedKeyHolder();
    jdbc.update(connection -> {
      PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
      for (int i = 0; i < args.length; i++) {
        statement.setObject(i + 1, args[i]);
      }
      return statement;
    }, keys);
    return keys.getKey().intValue();
  }
}
