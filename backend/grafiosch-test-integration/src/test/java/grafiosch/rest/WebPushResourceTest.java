package grafiosch.rest;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.KeyPair;
import java.security.SecureRandom;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.jasypt.encryption.pbe.PooledPBEStringEncryptor;
import org.jasypt.encryption.pbe.config.SimpleStringPBEConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.client.RestTestClient;

import grafiosch.entities.Globalparameters;
import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.entities.UserAccessToken;
import grafiosch.entities.UserPasswordReset;
import grafiosch.entities.WebPushVapidKey;
import grafiosch.integration.entities.Tenant;
import grafiosch.integration.repository.TenantJpaRepository;
import grafiosch.integration.rest.RequestIntegrationMappings;
import grafiosch.repository.RoleJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafiosch.repository.UserPasswordResetJpaRepository;
import grafiosch.test.rest.RecordingWebPushTransport;
import grafiosch.webpush.P256;
import grafiosch.webpush.WebPushSubscriptionService;
import grafiosch.webpush.WebPushTransport;
import grafiosch.webpush.WebPushVapidKeyService;
import jakarta.persistence.EntityManagerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The device registry of Web Push through the HTTP security chain and MariaDB: activation, takeover between two users
 * of one browser, the limit of ten devices under parallel requests, ownership, the confirmation after a sign-in, the
 * credential paths that remove or keep the devices, and the handling of the instance key. The push service is replaced
 * by {@link RecordingWebPushTransport}; encryption and VAPID token are the production code. Every test creates its own
 * users and removes them, which removes their devices through the cascading foreign key.
 */
class WebPushResourceTest extends BaseIntegrationTest {
  private static final String PASSWORD = "A123abcd";
  private static final String NEW_PASSWORD = "B456defg";
  private static final String PUBLIC_BASE_URL = "https://push-test.example.org";
  private static final String WEBPUSH = "/api/webpush";
  private static final String HASH_HEADER = "X-Push-Endpoint-Hash";
  private static final String ENTITY_NAME = "WebPushSubscription";
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final SecureRandom RANDOM = new SecureRandom();

  @TestBean(methodName = "grafiosch.test.rest.RecordingWebPushTransport#create")
  private WebPushTransport transport;
  @Autowired
  private UserJpaRepository users;
  @Autowired
  private RoleJpaRepository roles;
  @Autowired
  private UserPasswordResetJpaRepository resets;
  @Autowired
  private WebPushVapidKeyService keyService;
  @Autowired
  private TenantJpaRepository tenants;
  @Autowired
  private JdbcTemplate jdbc;
  @Autowired
  private EntityManagerFactory emf;
  private String originalPublicUrl;
  private final List<User> created = new ArrayList<>();
  private final List<Integer> createdTenants = new ArrayList<>();
  private RestTestClient client;

  @BeforeEach
  void prepare() {
    originalPublicUrl = jdbc.queryForObject(
        "SELECT property_string FROM globalparameters WHERE property_name = 'g.public.base.url'", String.class);
    setPublicBaseUrl(PUBLIC_BASE_URL);
    recorder().reset();
    client = restTestClient.mutate().defaultHeader("X-Forwarded-For", "203.0.113." + (RANDOM.nextInt(250) + 1))
        .build();
  }

  @AfterEach
  void restore() {
    setPublicBaseUrl(originalPublicUrl);
    for (User user : created) {
      jdbc.update("DELETE FROM user_entity_change_count WHERE id_user = ?", user.getIdUser());
      jdbc.update("UPDATE user SET id_tenant = NULL WHERE id_user = ?", user.getIdUser());
      jdbc.update("DELETE FROM user WHERE id_user = ?", user.getIdUser());
    }
    createdTenants.forEach(id -> jdbc.update("DELETE FROM tenant WHERE id_tenant = ?", id));
    emf.getCache().evict(User.class);
  }

  @Test
  @DisplayName("Activation stores the device with the short text; a repeated activation refreshes it without budget")
  void activateAndRefresh() {
    User user = newUser("push", Role.ROLE_USER);
    Device device = Device.create();
    JsonNode dto = activate(user, device, "iPhone · Safari").expectStatus().isOk().expectBody(JsonNode.class)
        .returnResult().getResponseBody();
    assertThat(dto.get("deviceName").stringValue()).isEqualTo("iPhone · Safari");
    assertThat(dto.get("fullContent").booleanValue()).isFalse();
    assertThat(dto.get("platform").stringValue()).isEqualTo("GOOGLE");
    assertThat(dto.get("thisDevice").booleanValue()).isTrue();
    assertThat(budget(user)).isEqualTo(1);

    activate(user, device.withNewKeys(), "Renamed").expectStatus().isOk();
    assertThat(budget(user)).as("refreshing an own row uses no budget").isEqualTo(1);
    assertThat(jdbc.queryForObject("SELECT p256dh FROM web_push_subscription WHERE endpoint_hash = ?", String.class,
        device.hash())).isNotEqualTo(device.p256dh());
    assertThat(deviceCount(user)).isOne();

    String list = own(user).get().uri(WEBPUSH + "/subscription").header(HASH_HEADER, device.hash()).exchange()
        .expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();
    assertThat(list).contains("\"thisDevice\":true").doesNotContain(device.endpoint()).doesNotContain("p256dh");
  }

  @Test
  @DisplayName("A second user of the same browser takes the device over with the short text")
  void takeover() {
    User first = newUser("push-a", Role.ROLE_USER);
    User second = newUser("push-b", Role.ROLE_USER);
    Device device = Device.create();
    Integer id = id(activate(first, device, "Shared tablet"));
    own(first).put().uri(WEBPUSH + "/subscription/" + id)
        .body(Map.of("deviceName", "Shared tablet", "fullContent", true)).exchange().expectStatus().isOk();

    assertThat(id(activate(second, device.withNewKeys(), "Tablet of B"))).isEqualTo(id);
    assertThat(jdbc.queryForObject("SELECT id_user FROM web_push_subscription WHERE id_web_push_subscription = ?",
        Integer.class, id)).isEqualTo(second.getIdUser());
    assertThat(jdbc.queryForObject(
        "SELECT full_content FROM web_push_subscription WHERE id_web_push_subscription = ?", Boolean.class, id))
        .isFalse();
    assertThat(deviceCount(first)).isZero();
  }

  @Test
  @DisplayName("At the limit the takeover is refused and the other user's device stays unchanged")
  void takeoverRefusedAtLimit() {
    User owner = newUser("push-owner", Role.ROLE_USER);
    User full = newUser("push-full", Role.ROLE_USER);
    Device shared = Device.create();
    Integer id = id(activate(owner, shared, "Owner phone"));
    for (int i = 0; i < 10; i++) {
      activate(full, Device.create(), "Device " + i).expectStatus().isOk();
    }
    activate(full, shared.withNewKeys(), "Taken").expectStatus().is4xxClientError();
    assertThat(jdbc.queryForMap(
        "SELECT id_user, device_name, p256dh FROM web_push_subscription WHERE id_web_push_subscription = ?", id))
        .containsEntry("id_user", owner.getIdUser()).containsEntry("device_name", "Owner phone")
        .containsEntry("p256dh", shared.p256dh());
    assertThat(deviceCount(full)).isEqualTo(10);
  }

  @Test
  @DisplayName("Two parallel activations at nine of ten devices yield ten")
  void parallelActivationsStayWithinLimit() throws Exception {
    User user = newUser("push-par", Role.ROLE_USER);
    for (int i = 0; i < 9; i++) {
      activate(user, Device.create(), "Device " + i).expectStatus().isOk();
    }
    var statuses = parallel(() -> status(activate(user, Device.create(), "Tenth A")),
        () -> status(activate(user, Device.create(), "Tenth B")));
    assertThat(statuses).containsExactlyInAnyOrder(200, 400);
    assertThat(deviceCount(user)).isEqualTo(10);
  }

  @Test
  @DisplayName("Rename, delete and test of a device of another user answer 404 and change nothing")
  void foreignDevice() {
    User owner = newUser("push-own", Role.ROLE_USER);
    User intruder = newUser("push-foreign", Role.ROLE_USER);
    Device device = Device.create();
    Integer id = id(activate(owner, device, "Mine"));

    own(intruder).put().uri(WEBPUSH + "/subscription/" + id).body(Map.of("deviceName", "Yours", "fullContent", true))
        .exchange().expectStatus().isNotFound();
    own(intruder).delete().uri(WEBPUSH + "/subscription/" + id).exchange().expectStatus().isNotFound();
    own(intruder).post().uri(WEBPUSH + "/subscription/" + id + "/test").exchange().expectStatus().isNotFound();
    own(intruder).delete().uri(WEBPUSH + "/subscription/this").header(HASH_HEADER, device.hash()).exchange()
        .expectStatus().isNotFound();
    assertThat(recorder().requests()).isEmpty();
    assertThat(jdbc.queryForObject(
        "SELECT device_name FROM web_push_subscription WHERE id_web_push_subscription = ?", String.class, id))
        .isEqualTo("Mine");

    own(owner).post().uri(WEBPUSH + "/subscription/" + id + "/test").exchange().expectStatus().isOk()
        .expectBody(String.class).isEqualTo("{\"outcome\":\"ACCEPTED\"}");
    var request = recorder().requestsTo(device.endpoint());
    assertThat(request).hasSize(1);
    assertThat(request.getFirst().header("Authorization")).startsWith("vapid t=");
    assertThat(request.getFirst().header("Content-Encoding")).isEqualTo("aes128gcm");
    own(owner).delete().uri(WEBPUSH + "/subscription/this").header(HASH_HEADER, device.hash()).exchange()
        .expectStatus().isNoContent();
    assertThat(deviceCount(owner)).isZero();
  }

  @Test
  @DisplayName("Confirmation answers OWN, OTHER_USER and UNKNOWN, uses no budget and never creates a row")
  void confirm() {
    User owner = newUser("push-conf", Role.ROLE_USER);
    User other = newUser("push-conf-b", Role.ROLE_USER);
    Device device = Device.create();
    Integer id = id(activate(owner, device, "Phone"));
    jdbc.update("UPDATE web_push_subscription SET last_seen_at = ? WHERE id_web_push_subscription = ?",
        LocalDateTime.now(ZoneOffset.UTC).minusDays(3), id);
    int budgetBefore = budget(owner);

    assertThat(confirm(owner, device.hash())).isEqualTo("OWN");
    assertThat(jdbc.queryForObject(
        "SELECT last_seen_at > UTC_TIMESTAMP() - INTERVAL 1 HOUR FROM web_push_subscription WHERE id_web_push_subscription = ?",
        Boolean.class, id)).isTrue();
    assertThat(confirm(other, device.hash())).isEqualTo("OTHER_USER");
    String unknown = WebPushSubscriptionService.endpointHash(Device.create().endpoint());
    assertThat(confirm(owner, unknown)).isEqualTo("UNKNOWN");

    assertThat(budget(owner)).isEqualTo(budgetBefore);
    assertThat(budget(other)).isZero();
    assertThat(deviceCount(other)).isZero();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM web_push_subscription WHERE endpoint_hash = ?",
        Integer.class, unknown)).isZero();
  }

  @Test
  @DisplayName("A reset by mail removes the devices, an ordinary password change keeps them")
  void credentialPaths() {
    User user = newUser("push-cred", Role.ROLE_USER);
    activate(user, Device.create(), "Phone").expectStatus().isOk();
    activate(user, Device.create(), "Tablet").expectStatus().isOk();

    own(user).put().uri("/api/user/password").body(Map.of("passwordOld", PASSWORD, "passwordNew", NEW_PASSWORD))
        .exchange().expectStatus().isOk();
    assertThat(deviceCount(user)).isEqualTo(2);

    String token = UUID.randomUUID().toString();
    resets.saveAndFlush(new UserPasswordReset(user.getIdUser(), UserAccessToken.hashToken(token),
        LocalDateTime.now(ZoneOffset.UTC)));
    client.post().uri("/api/user/passwordreset/confirm").body(Map.of("token", token, "passwordNew", "C789ghij"))
        .exchange().expectStatus().isOk();
    assertThat(deviceCount(user)).isZero();
  }

  @Test
  @DisplayName("Deleting the account removes the devices")
  void accountDeletion() {
    User user = newUser("push-del", Role.ROLE_USER);
    Tenant tenant = new Tenant();
    tenant.setTenantName("Push deletion " + user.getIdUser());
    tenant.setCreateIdUser(user.getIdUser());
    Integer idTenant = tenants.saveAndFlush(tenant).getIdTenant();
    createdTenants.add(idTenant);
    jdbc.update("UPDATE user SET id_tenant = ? WHERE id_user = ?", idTenant, user.getIdUser());
    emf.getCache().evict(User.class);
    activate(user, Device.create(), "Phone").expectStatus().isOk();

    own(user).delete().uri(RequestIntegrationMappings.TENANT_MAP).exchange().expectStatus().isNoContent();
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user WHERE id_user = ?", Integer.class, user.getIdUser()))
        .isZero();
    assertThat(deviceCount(user)).isZero();
  }

  @Test
  @DisplayName("A key that cannot be decrypted pauses push and keeps everything; rotation replaces key and devices")
  void keyHandling() {
    User user = newUser("push-key", Role.ROLE_USER);
    User admin = newUser("push-admin", Role.ROLE_ADMIN);
    // The row as a start with a wrong JASYPT_ENCRYPTOR_PASSWORD finds it: encrypted with another password
    KeyPair pair = P256.generate();
    String publicKey = P256.base64Url(P256.encodePoint((ECPublicKey) pair.getPublic()));
    String scalar = P256.base64Url(P256.encodeScalar((ECPrivateKey) pair.getPrivate()));
    keyService.rotate();
    jdbc.update("""
        INSERT INTO web_push_vapid_key (id_web_push_vapid_key, public_key, private_key, created_at)
        VALUES (1, ?, ?, UTC_TIMESTAMP())""", publicKey, new ForeignEncryptor("not-the-password").encrypt(scalar));
    activate(user, Device.create(), "Phone").expectStatus().isOk();

    own(user).get().uri(WEBPUSH + "/config").exchange().expectStatus().isOk().expectBody(String.class)
        .value(body -> assertThat(body).contains("\"reason\":\"KEY_UNAVAILABLE\""));
    assertThat(jdbc.queryForObject("SELECT public_key FROM web_push_vapid_key", String.class)).isEqualTo(publicKey);
    assertThat(deviceCount(user)).isOne();

    // The password corrected: the stored value is readable again and the same public key is served
    jdbc.update("UPDATE web_push_vapid_key SET private_key = ? WHERE id_web_push_vapid_key = 1",
        WebPushVapidKey.encryptPrivateKey(scalar));
    assertThat(publicKey(user)).isEqualTo(publicKey);
    assertThat(deviceCount(user)).isOne();

    own(user).delete().uri(WEBPUSH + "/admin/vapidkey").exchange().expectStatus().isForbidden();
    own(admin).delete().uri(WEBPUSH + "/admin/vapidkey").exchange().expectStatus().isNoContent();
    assertThat(deviceCount(user)).isZero();
    assertThat(publicKey(user)).isNotEqualTo(publicKey);
  }

  // ---------------------------------------------------------------------------------------------------------------

  /** A browser subscription with a real P-256 client key, as PushSubscription.toJSON() yields it. */
  private record Device(String endpoint, String p256dh, String auth) {
    static Device create() {
      return new Device("https://fcm.googleapis.com/fcm/send/" + UUID.randomUUID(), clientKey(), authSecret());
    }

    Device withNewKeys() {
      return new Device(endpoint, clientKey(), authSecret());
    }

    String hash() {
      return WebPushSubscriptionService.endpointHash(endpoint);
    }

    private static String clientKey() {
      return P256.base64Url(P256.encodePoint((ECPublicKey) P256.generate().getPublic()));
    }

    private static String authSecret() {
      byte[] secret = new byte[16];
      RANDOM.nextBytes(secret);
      return P256.base64Url(secret);
    }
  }

  /** The Jasypt configuration of {@code ConnectorApiKey.stringEncryptor()} with another password. */
  private static final class ForeignEncryptor {
    private final PooledPBEStringEncryptor encryptor = new PooledPBEStringEncryptor();

    ForeignEncryptor(String password) {
      SimpleStringPBEConfig config = new SimpleStringPBEConfig();
      config.setPassword(password);
      config.setAlgorithm("PBEWITHHMACSHA512ANDAES_256");
      config.setKeyObtentionIterations("1000");
      config.setPoolSize("1");
      config.setProviderName("SunJCE");
      config.setSaltGeneratorClassName("org.jasypt.salt.RandomSaltGenerator");
      config.setIvGeneratorClassName("org.jasypt.iv.RandomIvGenerator");
      config.setStringOutputType("base64");
      encryptor.setConfig(config);
    }

    String encrypt(String value) {
      return encryptor.encrypt(value);
    }
  }

  private RestTestClient.ResponseSpec activate(User user, Device device, String deviceName) {
    return own(user).post().uri(WEBPUSH + "/subscription").contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("endpoint", device.endpoint(), "keys", Map.of("p256dh", device.p256dh(), "auth", device.auth()),
            "deviceName", deviceName))
        .exchange();
  }

  private static Integer id(RestTestClient.ResponseSpec spec) {
    return spec.expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody().get("id").intValue();
  }

  private String confirm(User user, String hash) {
    String body = own(user).post().uri(WEBPUSH + "/subscription/confirm").body(Map.of("endpointHash", hash))
        .exchange().expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();
    return JSON.readTree(body).get("state").stringValue();
  }

  private String publicKey(User user) {
    String body = own(user).get().uri(WEBPUSH + "/config").exchange().expectStatus().isOk().expectBody(String.class)
        .returnResult().getResponseBody();
    JsonNode config = JSON.readTree(body);
    assertThat(config.get("available").booleanValue()).as(body).isTrue();
    return config.get("publicKey").stringValue();
  }

  private int deviceCount(User user) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM web_push_subscription WHERE id_user = ?", Integer.class,
        user.getIdUser());
  }

  /** Operations of today counted against the daily budget of the devices. */
  private int budget(User user) {
    Integer sum = jdbc.queryForObject("""
        SELECT COALESCE(SUM(count_insert + count_update + count_delete), 0) FROM user_entity_change_count
        WHERE id_user = ? AND entity_name = ? AND date = ?""", Integer.class, user.getIdUser(), ENTITY_NAME,
        LocalDate.now(ZoneOffset.UTC));
    return sum == null ? 0 : sum;
  }

  private RecordingWebPushTransport recorder() {
    return (RecordingWebPushTransport) transport;
  }

  private RestTestClient own(User user) {
    User fresh = users.findById(user.getIdUser()).orElseThrow();
    return client.mutate().defaultHeader("x-auth-token", jwtTokenHandler.createTokenForUser(fresh, 60)).build();
  }

  private User newUser(String prefix, String rolename) {
    String suffix = UUID.randomUUID().toString().substring(0, 12);
    User user = new User(prefix + "-" + suffix + "@test.local", new BCryptPasswordEncoder().encode(PASSWORD),
        prefix + "-" + suffix, "en", 0);
    user.setEnabled(true);
    user.setRoles(rolename.equals(Role.ROLE_USER) ? List.of(roles.findByRolename(Role.ROLE_USER))
        : List.of(roles.findByRolename(Role.ROLE_USER), roles.findByRolename(rolename)));
    user = users.saveAndFlush(user);
    created.add(user);
    return user;
  }

  private List<Integer> parallel(Callable<Integer> first, Callable<Integer> second) throws Exception {
    CountDownLatch ready = new CountDownLatch(2);
    CountDownLatch start = new CountDownLatch(1);
    try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
      var jobs = List.of(first, second).stream().map(job -> executor.submit(() -> {
        ready.countDown();
        assertThat(start.await(10, TimeUnit.SECONDS)).isTrue();
        return job.call();
      })).toList();
      assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
      start.countDown();
      return List.of(jobs.get(0).get(30, TimeUnit.SECONDS), jobs.get(1).get(30, TimeUnit.SECONDS));
    }
  }

  private static int status(RestTestClient.ResponseSpec spec) {
    return spec.expectBody().returnResult().getStatus().value();
  }

  private void setPublicBaseUrl(String value) {
    jdbc.update("UPDATE globalparameters SET property_string = ? WHERE property_name = 'g.public.base.url'", value);
    emf.getCache().evict(Globalparameters.class);
  }
}
