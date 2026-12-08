package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.SecureRandom;
import java.security.interfaces.ECPublicKey;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.Globalparameters;
import grafiosch.entities.User;
import grafiosch.test.rest.RecordingWebPushTransport;
import grafiosch.test.rest.RecordingWebPushTransport.Request;
import grafiosch.types.MessageTargetType;
import grafiosch.webpush.P256;
import grafiosch.webpush.WebPushSubscriptionService;
import grafiosch.webpush.WebPushTransport;
import grafioschtrader.algo.strategy.model.AlgoStrategyImplementationType;
import grafioschtrader.entities.AlgoMessageAlert;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.Watchlist;
import grafioschtrader.rest.BaseIntegrationTest;
import grafioschtrader.types.AlgoSignalKind;
import grafioschtrader.types.MessageGTComType;
import grafioschtrader.types.TenantKindType;
import jakarta.mail.internet.InternetAddress;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.PersistenceContext;

/**
 * The push step of the durable alarm delivery against the test database: per-device progress across retries, the
 * independence of push and e-mail, the lifetime of 24 hours, push-only settings and alarms recorded before the push
 * channel existed. The push service is {@link RecordingWebPushTransport}; payload encryption, VAPID token, allow-list
 * and the bookkeeping of the subscriptions run as in production, and the e-mail goes to the in-process SMTP server.
 *
 * <p>
 * A failed pass schedules the next attempt minutes ahead; the tests move {@code next_attempt_at} back instead of
 * waiting, which is what the passing of time does.
 * </p>
 */
class AlgoAlarmDeliveryPushIntegrationTest extends BaseIntegrationTest {
  private static final String PUBLIC_BASE_URL = "https://gt-push-test.example.org";
  private static final SecureRandom RANDOM = new SecureRandom();

  @TestBean(methodName = "grafiosch.test.rest.RecordingWebPushTransport#create")
  private WebPushTransport transport;
  @Autowired
  private AlgoAlarmDeliveryService delivery;
  @Autowired
  private JdbcTemplate jdbc;
  @Autowired
  private EntityManagerFactory emf;
  @Autowired
  private PlatformTransactionManager manager;
  @PersistenceContext
  private EntityManager em;

  private TransactionTemplate tx;
  private String originalPublicUrl;
  private Integer idTenant;
  private Integer idStrategy;
  private User owner;
  private List<Integer> securities;

  @BeforeEach
  void fixture() throws Exception {
    tx = new TransactionTemplate(manager);
    recorder().reset();
    greenMail.purgeEmailFromAllMailboxes();
    originalPublicUrl = jdbc.queryForObject(
        "SELECT property_string FROM globalparameters WHERE property_name = 'g.public.base.url'", String.class);
    setPublicBaseUrl(PUBLIC_BASE_URL);
    tx.executeWithoutResult(_ -> monitoredTenant());
    securities = jdbc.queryForList(
        "SELECT id_securitycurrency FROM security ORDER BY id_securitycurrency LIMIT 2", Integer.class);
  }

  @AfterEach
  void cleanUp() {
    setPublicBaseUrl(originalPublicUrl);
    Integer idUser = owner.getIdUser();
    jdbc.update("DELETE FROM mail_entity WHERE id_entity = ? AND message_com_type = ?", idStrategy,
        MessageGTComType.USER_ALGO_ALARM_TRIGGERED.getValue());
    jdbc.update("DELETE FROM mail_send_recv_read_del WHERE id_user = ?", idUser);
    jdbc.update("DELETE FROM mail_send_recv WHERE id_user_to = ? OR id_user_from = ?", idUser, idUser);
    jdbc.update("DELETE FROM algo_message_alert WHERE id_tenant = ?", idTenant);
    jdbc.update("UPDATE tenant SET id_algo_top = NULL WHERE id_tenant = ?", idTenant);
    tx.executeWithoutResult(_ -> {
      for (String entity : new String[] { "AlgoStrategy", "AlgoTop", "Watchlist" })
        em.createQuery("DELETE FROM " + entity + " a WHERE a.idTenant = :tenant").setParameter("tenant", idTenant)
            .executeUpdate();
    });
    jdbc.update("DELETE FROM mail_setting_forward WHERE id_user = ?", idUser);
    // The devices go with the user through the cascading foreign key
    jdbc.update("DELETE FROM user WHERE id_user = ?", idUser);
    jdbc.update("DELETE FROM tenant WHERE id_tenant = ?", idTenant);
    emf.getCache().evict(User.class);
  }

  @Test
  @DisplayName("A lasting push outage does not hold back the e-mail; after recovery only push is attempted again")
  void pushOutageDoesNotDelayMail() throws Exception {
    forwardSetting(MessageTargetType.EXTERNAL_MAIL, null);
    String device = device("Phone");
    recorder().answerAll(503, Duration.ofHours(2));
    Integer id = alarm(securities.get(0), LocalDateTime.now(ZoneOffset.UTC));

    deliver(id);
    assertThat(mailsToOwner()).isOne();
    Map<String, Object> state = state(id);
    assertThat(state.get("delivery_status")).isEqualTo("RETRY");
    assertThat(state.get("external_completed_at")).isNotNull();
    assertThat(state.get("push_completed_at")).isNull();
    // The Retry-After of the push service moves the next attempt beyond the regular five minutes
    assertThat(time(state.get("next_attempt_at")))
        .isAfter(LocalDateTime.now(ZoneOffset.UTC).plusMinutes(100));

    makeDue(id);
    deliver(id);
    assertThat(recorder().requestsTo(device)).hasSize(2);
    assertThat(mailsToOwner()).isOne();

    recorder().answerAll(201);
    makeDue(id);
    deliver(id);
    state = state(id);
    assertThat(state.get("delivery_status")).isEqualTo("DELIVERED");
    assertThat(state.get("push_outcome")).isEqualTo("ACCEPTED");
    assertThat(recorder().requestsTo(device)).hasSize(3);
    assertThat(mailsToOwner()).isOne();
    assertThat(jdbc.queryForObject("SELECT failure_count FROM web_push_subscription WHERE endpoint_hash = ?",
        Integer.class, WebPushSubscriptionService.endpointHash(device))).isZero();
  }

  @Test
  @DisplayName("One device accepts, another answers 503: the retry addresses only the second")
  void retryAddressesOnlyPendingDevice() {
    String phone = device("Phone");
    String tablet = device("Tablet");
    recorder().answer(tablet, 503);
    Integer id = alarm(securities.get(0), LocalDateTime.now(ZoneOffset.UTC));

    deliver(id);
    assertThat(recorder().requestsTo(phone)).hasSize(1);
    assertThat(recorder().requestsTo(tablet)).hasSize(1);
    assertThat(state(id).get("delivery_status")).isEqualTo("RETRY");
    int internalMails = internalMailsToOwner();

    recorder().reset();
    makeDue(id);
    deliver(id);
    assertThat(recorder().requestsTo(phone)).isEmpty();
    assertThat(recorder().requestsTo(tablet)).hasSize(1);
    Map<String, Object> state = state(id);
    assertThat(state.get("delivery_status")).isEqualTo("DELIVERED");
    assertThat(state.get("push_outcome")).isEqualTo("ACCEPTED");
    assertThat(internalMailsToOwner()).as("the completed internal step is not repeated").isEqualTo(internalMails);
  }

  @Test
  @DisplayName("The TTL is the time remaining to 24 hours after the alarm; an older alarm expires without a request")
  void ttlAndExpiry() {
    String device = device("Phone");
    Integer recent = alarm(securities.get(0), LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
    Integer old = alarm(securities.get(1), LocalDateTime.now(ZoneOffset.UTC).minusHours(25));

    deliver(recent, old);
    List<Request> requests = recorder().requestsTo(device);
    assertThat(requests).hasSize(1);
    long ttl = Long.parseLong(requests.getFirst().header("TTL"));
    assertThat(ttl).isBetween(Duration.ofHours(23).toSeconds() - 120, Duration.ofHours(23).toSeconds());
    assertThat(requests.getFirst().header("Topic")).isEqualTo("a" + recent);
    assertThat(requests.getFirst().header("Urgency")).isEqualTo("high");
    assertThat(state(old).get("push_outcome")).isEqualTo("EXPIRED");
    assertThat(state(old).get("delivery_status")).isEqualTo("DELIVERED");
  }

  @Test
  @DisplayName("Push only without a device fails visibly with NO_DEVICE; a retry after the activation sends it")
  void pushOnlyWithoutDevice() {
    forwardSetting(MessageTargetType.NO_MAIL, true);
    Integer id = alarm(securities.get(0), LocalDateTime.now(ZoneOffset.UTC));

    deliver(id);
    Map<String, Object> state = state(id);
    assertThat(state.get("delivery_status")).isEqualTo("FAILED");
    assertThat(state.get("delivery_error")).isEqualTo("NO_DEVICE");
    assertThat(state.get("push_outcome")).isEqualTo("NO_DEVICE");
    assertThat(internalMailsToOwner()).as("push only writes no internal message").isZero();

    String device = device("Phone");
    delivery.retry(idTenant, id);
    deliver(id);
    assertThat(recorder().requestsTo(device)).hasSize(1);
    state = state(id);
    assertThat(state.get("delivery_status")).isEqualTo("DELIVERED");
    assertThat(state.get("push_outcome")).isEqualTo("ACCEPTED");
  }

  @Test
  @DisplayName("NO_MAIL with push switched off is cancelled and not retried")
  void noChannelIsCancelled() {
    forwardSetting(MessageTargetType.NO_MAIL, false);
    device("Phone");
    Integer id = alarm(securities.get(0), LocalDateTime.now(ZoneOffset.UTC));

    deliver(id);
    Map<String, Object> state = state(id);
    assertThat(state.get("delivery_status")).isEqualTo("CANCELLED");
    assertThat(state.get("next_attempt_at")).isNull();
    assertThat(recorder().requests()).isEmpty();
  }

  @Test
  @DisplayName("An alarm whose recipient was resolved before the push channel existed is not pushed")
  void resolvedBeforeUpgradeIsNotPushed() {
    String device = device("Phone");
    Integer id = alarm(securities.get(0), LocalDateTime.now(ZoneOffset.UTC));
    jdbc.update("""
        UPDATE algo_message_alert SET recipient_user_id = ?, recipient_email = ?, delivery_channels = ?,
        delivery_subject = 'Alarm', delivery_body = 'Body', delivery_push = NULL WHERE id_algo_message_alert = ?""",
        owner.getIdUser(), owner.getUsername(), MessageTargetType.INTERNAL_MAIL.name(), id);

    deliver(id);
    assertThat(recorder().requestsTo(device)).isEmpty();
    Map<String, Object> state = state(id);
    assertThat(state.get("delivery_status")).isEqualTo("DELIVERED");
    assertThat(state.get("push_outcome")).isNull();
    assertThat(internalMailsToOwner()).isPositive();
  }

  @Test
  @DisplayName("Two alarms of one strategy for two instruments carry different topics")
  void separateAlarmsHaveSeparateTopics() {
    String device = device("Phone");
    Integer first = alarm(securities.get(0), LocalDateTime.now(ZoneOffset.UTC));
    Integer second = alarm(securities.get(1), LocalDateTime.now(ZoneOffset.UTC));

    deliver(first, second);
    assertThat(recorder().requestsTo(device)).extracting(r -> r.header("Topic"))
        .containsExactlyInAnyOrder("a" + first, "a" + second);
  }

  @Test
  @DisplayName("A forward setting stored before the upgrade, push flag null, receives the push of the alarm default")
  void settingFromBeforeUpgradeIsPushed() {
    forwardSetting(MessageTargetType.INTERNAL_MAIL, null);
    String device = device("Phone");
    Integer id = alarm(securities.get(0), LocalDateTime.now(ZoneOffset.UTC));

    deliver(id);
    assertThat(recorder().requestsTo(device)).hasSize(1);
    Map<String, Object> state = state(id);
    assertThat(((Number) state.get("delivery_push")).intValue()).isOne();
    assertThat(state.get("push_outcome")).isEqualTo("ACCEPTED");
    assertThat(state.get("delivery_status")).isEqualTo("DELIVERED");
    assertThat(internalMailsToOwner()).isPositive();
  }

  // ---------------------------------------------------------------------------------------------------------------

  /**
   * A main tenant with one enabled owner and an alert-enabled strategy on the AlgoTop assigned to portfolio monitoring,
   * which {@link AlgoMonitoringService#permitsAlert(Integer, Integer)} requires.
   */
  private void monitoredTenant() {
    String suffix = UUID.randomUUID().toString().substring(0, 8);
    Tenant tenant = new Tenant("Push delivery " + suffix, "CHF", 0, TenantKindType.MAIN, false);
    em.persist(tenant);
    owner = new User("push-delivery-" + suffix + "@test.local", "unused", "Push delivery " + suffix, "en", 0);
    owner.setIdTenant(tenant.getId());
    owner.setEnabled(true);
    em.persist(owner);
    Watchlist watchlist = new Watchlist(tenant.getId(), "Push delivery");
    em.persist(watchlist);
    AlgoTop top = new AlgoTop();
    top.setIdTenant(tenant.getId());
    top.setName("Push delivery");
    top.setPercentage(100f);
    top.setIdWatchlist(watchlist.getId());
    em.persist(top);
    tenant.setIdAlgoTop(top.getId());
    AlgoStrategy strategy = new AlgoStrategy();
    strategy.setIdTenant(tenant.getId());
    strategy.setIdAlgoAssetclassSecurity(top.getId());
    strategy.setAlgoStrategyImplementations(AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_ABSOLUTE_PRICE);
    strategy.setStrategyConfig("{\"upperValue\":100}");
    strategy.setAlertEnabled(true);
    em.persist(strategy);
    idTenant = tenant.getId();
    idStrategy = strategy.getId();
  }

  /** A pending price alarm of the strategy, recorded at the given UTC time. */
  private Integer alarm(Integer idSecuritycurrency, LocalDateTime alertTime) {
    return tx.execute(_ -> {
      AlgoMessageAlert a = new AlgoMessageAlert();
      a.setIdTenant(idTenant);
      a.setIdAlgoStrategy(idStrategy);
      a.setIdSecurityCurrency(idSecuritycurrency);
      a.setAlarmType(AlgoSignalKind.PRICE_ALERT);
      a.setSignalDirection((byte) 1);
      a.setAlertDay(alertTime.toLocalDate());
      a.setAlertTime(alertTime);
      a.setAlarmDetails("{}");
      a.setContextName("Push delivery");
      a.setSecurityName("Instrument " + idSecuritycurrency);
      em.persist(a);
      return a.getIdAlgoMessageAlert();
    });
  }

  /** Registers a device of the owner with a real P-256 client key and returns its endpoint. */
  private String device(String name) {
    String endpoint = "https://fcm.googleapis.com/fcm/send/" + UUID.randomUUID();
    byte[] auth = new byte[16];
    RANDOM.nextBytes(auth);
    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
    jdbc.update("""
        INSERT INTO web_push_subscription (id_user, endpoint, endpoint_hash, p256dh, auth, device_name, full_content,
        created_at, last_seen_at) VALUES (?, ?, ?, ?, ?, ?, 0, ?, ?)""", owner.getIdUser(), endpoint,
        WebPushSubscriptionService.endpointHash(endpoint),
        P256.base64Url(P256.encodePoint((ECPublicKey) P256.generate().getPublic())), P256.base64Url(auth), name, now,
        now);
    return endpoint;
  }

  private void forwardSetting(MessageTargetType target, Boolean push) {
    jdbc.update("""
        INSERT INTO mail_setting_forward (id_user, message_com_type, message_target_type, push_notification)
        VALUES (?, ?, ?, ?)""", owner.getIdUser(), MessageGTComType.USER_ALGO_ALARM_TRIGGERED.getValue(),
        target.getValue(), push);
  }

  /**
   * Runs delivery passes until none of the given alarms is due any more. The batch takes the due alarms of the whole
   * test database in id order, so leftovers of other tests can occupy a first pass.
   */
  private void deliver(Integer... ids) {
    for (int pass = 0; pass < 10 && isAnyDue(ids); pass++) {
      delivery.deliverPending();
    }
    assertThat(isAnyDue(ids)).as("alarms still due after the delivery passes").isFalse();
  }

  private boolean isAnyDue(Integer... ids) {
    for (Integer id : ids) {
      Map<String, Object> state = state(id);
      LocalDateTime next = time(state.get("next_attempt_at"));
      if (List.of("PENDING", "RETRY", "SENDING").contains(state.get("delivery_status"))
          && (next == null || !next.isAfter(LocalDateTime.now(ZoneOffset.UTC)))) {
        return true;
      }
    }
    return false;
  }

  /** Lets the scheduled retry become due, as the passing of time would. */
  private void makeDue(Integer id) {
    jdbc.update("UPDATE algo_message_alert SET next_attempt_at = ? WHERE id_algo_message_alert = ?",
        LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1), id);
  }

  private Map<String, Object> state(Integer id) {
    return jdbc.queryForMap("""
        SELECT delivery_status, delivery_error, next_attempt_at, external_completed_at,
        CAST(delivery_push AS SIGNED) AS delivery_push, push_outcome, push_completed_at
        FROM algo_message_alert WHERE id_algo_message_alert = ?""", id);
  }

  /** A DATETIME as the driver returns it, as UTC wall-clock time. */
  private static LocalDateTime time(Object value) {
    return value instanceof Timestamp t ? t.toLocalDateTime() : (LocalDateTime) value;
  }

  private int internalMailsToOwner() {
    return jdbc.queryForObject("SELECT COUNT(*) FROM mail_send_recv WHERE id_user_to = ?", Integer.class,
        owner.getIdUser());
  }

  private long mailsToOwner() throws Exception {
    long count = 0;
    for (var message : greenMail.getReceivedMessages()) {
      var recipients = message.getAllRecipients();
      if (recipients != null) {
        for (var address : recipients) {
          if (address instanceof InternetAddress ia && owner.getUsername().equalsIgnoreCase(ia.getAddress())) {
            count++;
          }
        }
      }
    }
    return count;
  }

  private RecordingWebPushTransport recorder() {
    return (RecordingWebPushTransport) transport;
  }

  private void setPublicBaseUrl(String value) {
    jdbc.update("UPDATE globalparameters SET property_string = ? WHERE property_name = 'g.public.base.url'", value);
    emf.getCache().evict(Globalparameters.class);
  }
}
