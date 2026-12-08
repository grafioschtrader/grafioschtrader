package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.exportdelete.MySqlDeleteMyData;
import grafiosch.repository.RoleJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafiosch.types.MessageTargetType;
import grafioschtrader.algo.strategy.model.AlgoStrategyImplementationType;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.entities.AlgoSecurity;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.repository.AlgoSecurityJpaRepository;
import grafioschtrader.repository.AlgoStrategyJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.AlgoSignalKind;
import grafioschtrader.types.MessageGTComType;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * An alert with {@code notifyOnce} against the test database, evaluated through {@link AlgoAlertEvaluationCoordinator}
 * as the manual evaluation of the user interface does: it notifies exactly once and switches itself off, re-arming
 * resets its baselines, changing only notifyOnce keeps them, and an alert without notifyOnce notifies again on the next
 * UTC day. Two concurrent recordings of one alert produce one notification, the notification that switched an alert
 * off is still delivered after a failed attempt, and an older pending notification of the spent alert is cancelled.
 *
 * <p>
 * The day of an evaluation is set through the clock of the coordinator. The last price of the security is written
 * before every evaluation with a quote time shortly before that clock, so the coordinator finds it fresh and never asks
 * a price provider. The class works with its own user and tenant, removed at the start and at the end, and restores the
 * last price of the shared security it uses.
 * </p>
 */
@GTIntegrationTestContext
@TestInstance(Lifecycle.PER_CLASS)
class AlgoAlertNotifyOnceTest {

  private static final String EMAIL = "alert-notify-once@test.local";
  private static final LocalDateTime PURCHASE_TIME = LocalDateTime.of(2024, 1, 15, 12, 0);

  @Autowired
  private AlgoAlertEvaluationCoordinator coordinator;
  @Autowired
  private AlgoMonitoringService monitoring;
  @Autowired
  private AlgoAlarmRecorder recorder;
  @Autowired
  private AlgoAlarmDeliveryService delivery;
  @Autowired
  private AlgoStrategyJpaRepository strategies;
  @Autowired
  private AlgoSecurityJpaRepository algoSecurities;
  @Autowired
  private FeatureConfig features;
  @Autowired
  private UserJpaRepository users;
  @Autowired
  private RoleJpaRepository roles;
  @Autowired
  private TenantJpaRepository tenants;
  @Autowired
  private JdbcTemplate jdbcTemplate;
  @Autowired
  private PlatformTransactionManager transactionManager;
  @PersistenceContext
  private EntityManager em;

  private User user;
  private Integer idTenant;
  private Integer idSecurity;
  private Object[] savedPrice;
  /** The UTC day of the first evaluation of a case; its noon is the clock of the coordinator. */
  private final LocalDate day = LocalDate.now(ZoneOffset.UTC);
  private boolean alertFeature;

  @BeforeAll
  void setUp() {
    removeUser();
    user = createUser();
    idTenant = user.getIdTenant();
    idSecurity = jdbcTemplate.queryForObject("""
        SELECT MIN(s.id_securitycurrency) FROM security s JOIN assetclass a ON a.id_asset_class = s.id_asset_class
        WHERE s.currency = 'CHF' AND s.id_tenant_private IS NULL AND s.id_link_securitycurrency IS NULL
          AND s.formula_prices IS NULL AND a.spec_invest_instrument = 0 AND s.active_to_date > UTC_DATE()
          AND (s.active_from_date IS NULL OR s.active_from_date <= ?)""", Integer.class, PURCHASE_TIME.toLocalDate());
    assertThat(idSecurity).as("an active CHF security of the test data").isNotNull();
    savedPrice = jdbcTemplate.queryForObject(
        "SELECT s_last, s_timestamp FROM securitycurrency WHERE id_securitycurrency = ?",
        (rs, _) -> new Object[] { rs.getObject(1), rs.getObject(2) }, idSecurity);
    alertFeature = features.isAlert();
    features.setAlert(true);
  }

  @AfterAll
  void tearDown() {
    coordinator.setClock(Clock.systemUTC());
    features.setAlert(alertFeature);
    SecurityContextHolder.clearContext();
    jdbcTemplate.update("UPDATE securitycurrency SET s_last = ?, s_timestamp = ? WHERE id_securitycurrency = ?",
        savedPrice[0], savedPrice[1], idSecurity);
    removeUser();
  }

  @BeforeEach
  void clean() {
    new TransactionTemplate(transactionManager).executeWithoutResult(_ -> {
      jdbcTemplate.update("DELETE FROM algo_message_alert WHERE id_tenant = ?", idTenant);
      jdbcTemplate.update("DELETE FROM mail_setting_forward WHERE id_user = ?", user.getIdUser());
      jdbcTemplate.update("DELETE FROM transaction WHERE id_tenant = ?", idTenant);
      strategies.deleteAll(strategies.findByIdTenant(idTenant));
      algoSecurities.deleteAll(algoSecurities.findByIdTenantAndIdAlgoSecurityParentIsNull(idTenant));
    });
    user = users.findById(user.getIdUser()).orElseThrow();
    UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(user.getUsername(),
        "", List.of());
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  @Test
  @DisplayName("110, 99, 121: baseline, exactly one notification that switches the alert off, then silence")
  void notifiesOnce() {
    Integer id = createAlert(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_ABSOLUTE_PRICE,
        "{\"lowerValue\":100,\"upperValue\":120}", true);
    evaluate(day, 110);
    assertThat(messages(id)).isEmpty();
    evaluate(day, 99);
    List<Map<String, Object>> rows = messages(id);
    assertThat(rows).singleElement().satisfies(row -> {
      assertThat(((Number) row.get("signal_direction")).intValue()).isEqualTo(-1);
      assertThat(row.get("notify_once_trigger")).isIn(true, 1, (byte) 1);
    });
    Map<String, Object> strategy = strategyRow(id);
    assertThat(strategy.get("alert_enabled")).isIn(false, 0, (byte) 0);
    assertThat(strategy.get("notified_once_at")).isEqualTo(rows.getFirst().get("alert_time"));
    evaluate(day, 121);
    assertThat(messages(id)).hasSize(1);
  }

  @Test
  @DisplayName("Re-armed on the same UTC day the same signal adds nothing; the next UTC day notifies once more")
  void reArmedSameDayAndNextDay() {
    Integer id = createAlert(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_ABSOLUTE_PRICE,
        "{\"lowerValue\":100}", true);
    evaluate(day, 110);
    evaluate(day, 99);
    monitoring.setAlertEnabled(id, true);
    evaluate(day, 110);
    evaluate(day, 99);
    assertThat(messages(id)).hasSize(1);
    assertThat(strategyRow(id).get("alert_enabled")).isIn(true, 1, (byte) 1);

    evaluate(day.plusDays(1), 110);
    evaluate(day.plusDays(1), 99);
    assertThat(messages(id)).hasSize(2).extracting(r -> r.get("alert_day").toString()).containsExactlyInAnyOrder(
        day.toString(), day.plusDays(1).toString());
    assertThat(strategyRow(id).get("alert_enabled")).isIn(false, 0, (byte) 0);
  }

  @Test
  @DisplayName("Re-arming clears notifiedOnceAt and the baselines; the next evaluation only establishes one")
  void reArmingResetsBaselines() {
    Integer id = createAlert(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_ABSOLUTE_PRICE,
        "{\"lowerValue\":100}", true);
    evaluate(day, 110);
    evaluate(day, 99);
    monitoring.setAlertEnabled(id, true);
    assertThat(strategyRow(id).get("notified_once_at")).isNull();
    assertThat(alertStates(id)).isZero();
    // Below the bound again, but without a baseline this establishes one instead of reporting a crossing
    evaluate(day.plusDays(1), 98);
    assertThat(messages(id)).hasSize(1);
    assertThat(alertStates(id)).isPositive();
  }

  @Test
  @DisplayName("Changing only notifyOnce keeps the baseline, so the next crossing is reported")
  void notifyOnceChangeKeepsBaseline() {
    Integer id = createAlert(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_ABSOLUTE_PRICE,
        "{\"lowerValue\":120}", false);
    evaluate(day, 121);
    monitoring.setNotifyOnce(id, true);
    assertThat(alertStates(id)).isPositive();
    evaluate(day, 119);
    assertThat(messages(id)).singleElement()
        .satisfies(row -> assertThat(row.get("notify_once_trigger")).isIn(true, 1, (byte) 1));
  }

  @Test
  @DisplayName("A position alert whose price and percentage thresholds fire together records one notification")
  void positionAlertTwoSignalsOneNotification() {
    bookPurchase();
    Integer id = createAlert(AlgoStrategyImplementationType.AS_HOLDING_TOP_GAIN_LOSE,
        "{\"upperValue\":115,\"gainPercentage\":10}", true);
    // Bought at 100: 105 is below both thresholds, 121 is above the price bound and 21 percent up
    evaluate(day, 105);
    assertThat(messages(id)).isEmpty();
    evaluate(day, 121);
    assertThat(messages(id)).hasSize(1);
    assertThat(strategyRow(id).get("alert_enabled")).isIn(false, 0, (byte) 0);
  }

  @Test
  @DisplayName("A position alert without notifyOnce notifies on each UTC day the condition holds")
  void positionAlertWithoutNotifyOnce() {
    bookPurchase();
    Integer id = createAlert(AlgoStrategyImplementationType.AS_HOLDING_TOP_GAIN_LOSE, "{\"gainPercentage\":10}",
        false);
    evaluate(day, 121);
    evaluate(day.plusDays(1), 121);
    assertThat(messages(id)).extracting(r -> r.get("alert_day").toString()).containsExactlyInAnyOrder(day.toString(),
        day.plusDays(1).toString());
    assertThat(strategyRow(id).get("alert_enabled")).isIn(true, 1, (byte) 1);
  }

  @Test
  @DisplayName("Two concurrent recordings of different signals of one alert produce one notification")
  void concurrentRecordingsOneNotification() throws Exception {
    Integer id = createAlert(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_ABSOLUTE_PRICE,
        "{\"lowerValue\":100,\"upperValue\":120}", true);
    AlgoAlertScope scope = new AlgoAlertScope(idTenant, strategies.findById(id).orElseThrow(),
        em.find(Security.class, idSecurity), "Notify once", true);
    CountDownLatch firstRecorded = new CountDownLatch(1);
    CountDownLatch commitFirst = new CountDownLatch(1);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      // The first recording holds its transaction open, so the second one has to wait for the row lock of the alert
      Future<?> first = executor.submit(() -> new TransactionTemplate(transactionManager).executeWithoutResult(_ -> {
        recorder.record(scope, AlgoSignalKind.PRICE_ALERT, (byte) -1, "{}", day);
        firstRecorded.countDown();
        await(commitFirst);
      }));
      assertThat(firstRecorded.await(30, TimeUnit.SECONDS)).isTrue();
      Future<?> second = executor
          .submit(() -> recorder.record(scope, AlgoSignalKind.PRICE_ALERT, (byte) 1, "{}", day));
      Thread.sleep(500);
      assertThat(second.isDone()).as("the second recording waits for the lock of the first").isFalse();
      commitFirst.countDown();
      first.get(60, TimeUnit.SECONDS);
      second.get(60, TimeUnit.SECONDS);
    } finally {
      commitFirst.countDown();
      executor.shutdownNow();
    }
    assertThat(messages(id)).singleElement().satisfies(row -> {
      assertThat(((Number) row.get("signal_direction")).intValue()).isEqualTo(-1);
      assertThat(row.get("notify_once_trigger")).isIn(true, 1, (byte) 1);
    });
    assertThat(strategyRow(id).get("alert_enabled")).isIn(false, 0, (byte) 0);
  }

  @Test
  @DisplayName("The notification that switched the alert off survives a failed attempt and is delivered after retry")
  void triggerDeliveredAfterFailedAttempt() {
    deliverInternalMailOnly();
    Integer id = createAlert(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_ABSOLUTE_PRICE,
        "{\"lowerValue\":100}", true);
    evaluate(day, 110);
    evaluate(day, 99);
    Integer trigger = alarm(id, true);

    // A disabled owner leaves the tenant without recipient, which fails the attempt after the permission check
    setUserEnabled(false);
    try {
      delivery.deliverDue(trigger);
    } finally {
      setUserEnabled(true);
    }
    assertThat(deliveryStatus(trigger)).isEqualTo("RETRY");

    // An alarm whose attempts are used up waits for an explicit retry
    jdbcTemplate.update("UPDATE algo_message_alert SET delivery_status = 'FAILED', next_attempt_at = NULL "
        + "WHERE id_algo_message_alert = ?", trigger);
    delivery.retry(idTenant, trigger);
    assertThat(deliveryStatus(trigger)).isEqualTo("PENDING");
    delivery.deliverDue(trigger);
    assertThat(deliveryStatus(trigger)).isEqualTo("DELIVERED");
    assertThat(strategyRow(id).get("alert_enabled")).isIn(false, 0, (byte) 0);
  }

  @Test
  @DisplayName("An older pending notification of an alert that switched itself off is cancelled, the trigger delivered")
  void olderPendingNotificationCancelled() {
    deliverInternalMailOnly();
    Integer id = createAlert(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_ABSOLUTE_PRICE,
        "{\"lowerValue\":100}", false);
    evaluate(day, 110);
    evaluate(day, 99);
    Integer older = alarm(id, false);
    monitoring.setNotifyOnce(id, true);
    evaluate(day.plusDays(1), 110);
    evaluate(day.plusDays(1), 99);
    Integer trigger = alarm(id, true);
    assertThat(deliveryStatus(older)).isEqualTo("PENDING");

    delivery.deliverDue(older);
    delivery.deliverDue(trigger);
    assertThat(deliveryStatus(older)).isEqualTo("CANCELLED");
    assertThat(deliveryStatus(trigger)).isEqualTo("DELIVERED");
  }

  // -----------------------------------------------------------------------------------------------------------------

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(60, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  /** An alarm notification goes only to the internal mailbox, without push, whatever the default is. */
  private void deliverInternalMailOnly() {
    jdbcTemplate.update("""
        INSERT INTO mail_setting_forward (id_user, message_com_type, message_target_type, push_notification)
        VALUES (?, ?, ?, 0)""", user.getIdUser(), MessageGTComType.USER_ALGO_ALARM_TRIGGERED.getValue(),
        MessageTargetType.INTERNAL_MAIL.getValue());
  }

  /** User sits in the second-level cache, which a JDBC update does not reach. */
  private void setUserEnabled(boolean enabled) {
    jdbcTemplate.update("UPDATE user SET enabled = ? WHERE id_user = ?", enabled, user.getIdUser());
    em.getEntityManagerFactory().getCache().evict(User.class, user.getIdUser());
  }

  /** The single notification of a strategy with or without the trigger mark. */
  private Integer alarm(Integer idStrategy, boolean trigger) {
    return jdbcTemplate.queryForObject("""
        SELECT id_algo_message_alert FROM algo_message_alert WHERE id_algo_strategy = ? AND notify_once_trigger = ?""",
        Integer.class, idStrategy, trigger);
  }

  private String deliveryStatus(Integer idAlarm) {
    return jdbcTemplate.queryForObject("SELECT delivery_status FROM algo_message_alert WHERE id_algo_message_alert = ?",
        String.class, idAlarm);
  }

  /**
   * Evaluates the alerts of the tenant on a UTC day at the given last price. The quote time lies a minute before the
   * clock, so the coordinator takes the price as fresh.
   */
  private void evaluate(LocalDate evaluationDay, double price) {
    LocalDateTime now = evaluationDay.atTime(LocalTime.NOON);
    coordinator.setClock(Clock.fixed(now.toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
    jdbcTemplate.update("UPDATE securitycurrency SET s_last = ?, s_timestamp = ? WHERE id_securitycurrency = ?", price,
        now.minusMinutes(1), idSecurity);
    coordinator.manual(idTenant);
  }

  /** A standalone alert on the security, as the user interface creates one. */
  private Integer createAlert(AlgoStrategyImplementationType type, String config, boolean notifyOnce) {
    return new TransactionTemplate(transactionManager).execute(_ -> {
      AlgoSecurity node = new AlgoSecurity();
      node.setIdTenant(idTenant);
      node.setSecurity(em.find(Security.class, idSecurity));
      em.persist(node);
      AlgoStrategy strategy = new AlgoStrategy();
      strategy.setIdTenant(idTenant);
      strategy.setIdAlgoAssetclassSecurity(node.getId());
      strategy.setAlgoStrategyImplementations(type);
      strategy.setStrategyConfig(config);
      strategy.setNotifyOnce(notifyOnce);
      em.persist(strategy);
      return strategy.getId();
    });
  }

  private List<Map<String, Object>> messages(Integer idStrategy) {
    return jdbcTemplate.queryForList("""
        SELECT signal_direction, alert_day, alert_time, notify_once_trigger, delivery_status FROM algo_message_alert
        WHERE id_algo_strategy = ? ORDER BY id_algo_message_alert""", idStrategy);
  }

  private Map<String, Object> strategyRow(Integer idStrategy) {
    return jdbcTemplate.queryForMap(
        "SELECT alert_enabled, notify_once, notified_once_at FROM algo_strategy WHERE id_algo_rule_strategy = ?",
        idStrategy);
  }

  private int alertStates(Integer idStrategy) {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM algo_alert_state WHERE id_algo_strategy = ?",
        Integer.class, idStrategy);
  }

  /** Ten units at 100, the open position of the position alert. */
  private void bookPurchase() {
    new TransactionTemplate(transactionManager).executeWithoutResult(_ -> {
      Portfolio portfolio = em.createQuery("SELECT p FROM Portfolio p WHERE p.idTenant = :t", Portfolio.class)
          .setParameter("t", idTenant).getResultStream().findFirst().orElse(null);
      Cashaccount cashaccount;
      Securityaccount securityaccount;
      if (portfolio == null) {
        portfolio = new Portfolio(idTenant, "Notify once", "CHF");
        em.persist(portfolio);
        cashaccount = new Cashaccount("Notify once CHF", 0.0, "CHF", portfolio);
        cashaccount.setIdTenant(idTenant);
        cashaccount.setBorrowingRate(0.0);
        em.persist(cashaccount);
        securityaccount = new Securityaccount("Notify once securities", portfolio);
        securityaccount.setIdTenant(idTenant);
        securityaccount.setTradingPlatformPlan(em
            .createQuery("SELECT p FROM TradingPlatformPlan p", TradingPlatformPlan.class).setMaxResults(1)
            .getSingleResult());
        em.persist(securityaccount);
      } else {
        cashaccount = em.createQuery("SELECT c FROM Cashaccount c WHERE c.idTenant = :t", Cashaccount.class)
            .setParameter("t", idTenant).getSingleResult();
        securityaccount = em
            .createQuery("SELECT s FROM Securityaccount s WHERE s.idTenant = :t", Securityaccount.class)
            .setParameter("t", idTenant).getSingleResult();
      }
      Transaction purchase = new Transaction(cashaccount, -1000.0, TransactionType.ACCUMULATE, PURCHASE_TIME);
      purchase.setIdTenant(idTenant);
      purchase.setTaxableInterest(false);
      purchase.setSecuritycurrency(em.find(Security.class, idSecurity));
      purchase.setIdSecurityaccount(securityaccount.getIdSecuritycashAccount());
      purchase.setUnits(10.0);
      purchase.setQuotation(100.0);
      em.persist(purchase);
    });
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

  private void removeUser() {
    new TransactionTemplate(transactionManager).executeWithoutResult(_ -> users.findByEmail(EMAIL).ifPresent(u -> {
      if (u.getIdTenant() == null) {
        jdbcTemplate.update("DELETE FROM user WHERE id_user = ?", u.getIdUser());
      } else {
        new MySqlDeleteMyData(jdbcTemplate, u).deleteMyData();
      }
    }));
  }
}
