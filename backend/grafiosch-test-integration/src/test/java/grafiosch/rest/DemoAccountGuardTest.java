package grafiosch.rest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.client.RestTestClient;

import grafiosch.GlobalParamKeyBaseDefault;
import grafiosch.dto.PasswordRegexProperties;
import grafiosch.entities.Globalparameters;
import grafiosch.entities.Role;
import grafiosch.entities.TenantAccess;
import grafiosch.entities.User;
import grafiosch.integration.entities.Tenant;
import grafiosch.integration.repository.TenantJpaRepository;
import grafiosch.integration.rest.RequestIntegrationMappings;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafiosch.repository.RoleJpaRepository;
import grafiosch.repository.TenantAccessJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafiosch.types.TenantAccessLevel;
import jakarta.persistence.EntityManagerFactory;
import tools.jackson.databind.ObjectMapper;

/**
 * A demo account is shared by every visitor through its published password. These tests prove against the real HTTP
 * security chain and the test database that a visitor can neither take the account away from the next one nor reach
 * beyond it, and that the lockout counters never lock it. Every test creates its own users and tenants.
 *
 * <p>
 * The demo pattern is the one of {@link PasswordResetResourceTest}, so both classes share one application context.
 * </p>
 */
@TestPropertySource(properties = "g.demo.account.pattern.en=" + DemoAccountGuardTest.DEMO_PATTERN)
class DemoAccountGuardTest extends BaseIntegrationTest {

  static final String DEMO_PATTERN = "^(reset-demo|guard-demo-[0-9a-f]+)@test[.]local$";
  private static final String PASSWORD = "A123abcd";
  private static final String TENANT = RequestIntegrationMappings.TENANT_MAP;
  private static final ObjectMapper JSON = new ObjectMapper();

  @Autowired
  private UserJpaRepository users;
  @Autowired
  private RoleJpaRepository roles;
  @Autowired
  private TenantJpaRepository tenants;
  @Autowired
  private TenantAccessJpaRepository grants;
  @Autowired
  private GlobalparametersJpaRepository globalparameters;
  @Autowired
  private JdbcTemplate jdbc;
  @Autowired
  private EntityManagerFactory emf;
  @Autowired
  private MessageSource messages;

  private final List<User> createdUsers = new ArrayList<>();
  private final List<Integer> createdTenants = new ArrayList<>();

  @BeforeEach
  void purgeMail() throws Exception {
    greenMail.purgeEmailFromAllMailboxes();
  }

  @AfterEach
  void removeFixture() {
    for (User user : createdUsers) {
      jdbc.update("DELETE FROM tenant_access WHERE id_user = ?", user.getIdUser());
      jdbc.update("DELETE FROM user_access_token WHERE id_user = ?", user.getIdUser());
      jdbc.update("UPDATE user SET id_tenant = NULL WHERE id_user = ?", user.getIdUser());
    }
    for (Integer idTenant : createdTenants) {
      jdbc.update("DELETE FROM tenant_access WHERE id_tenant = ?", idTenant);
    }
    emf.getCache().evict(User.class);
    createdUsers.forEach(user -> users.deleteById(user.getIdUser()));
    createdTenants.forEach(tenants::deleteById);
    createdUsers.clear();
    createdTenants.clear();
  }

  @Test
  @DisplayName("Client creation, sharing, token creation and a nickname change are refused for a demo account without "
      + "any side effect")
  void guardsRefuseWithoutSideEffects() {
    User demo = createUser("guard-demo-" + hex(), true);
    User owner = createUser("guard-" + hex(), true);
    RestTestClient demoSession = session(demo, login(demo));
    String newAddress = "guard-new-" + hex() + "@test.local";
    long usersBefore = count("SELECT COUNT(*) FROM user");
    long tenantsBefore = count("SELECT COUNT(*) FROM tenant");

    refused(demoSession.post().uri(TENANT + "/createclient").body(Map.of("email", newAddress, "password", PASSWORD))
        .exchange(), "g.demo.func.not.available");
    refused(
        demoSession.post().uri(TENANT + "/share").body(Map.of("email", newAddress, "password", PASSWORD)).exchange(),
        "g.demo.func.not.available");
    refused(
        demoSession.post().uri("/api/useraccesstoken")
            .body(Map.of("tokenName", "guard", "scope", "READ", "expiresInDays", 30)).exchange(),
        "g.demo.func.not.available");
    refused(demoSession.put().uri("/api/user/nicknamelocale")
        .body(Map.of("nickname", "guard-renamed-" + hex(), "localeStr", "en", "uiShowMyProperty", false)).exchange(),
        "g.demo.func.not.available");
    refused(session(owner, login(owner)).post().uri(TENANT + "/share")
        .body(Map.of("email", demo.getUsername(), "password", PASSWORD)).exchange(), "g.share.demo.recipient");

    assertThat(count("SELECT COUNT(*) FROM user")).isEqualTo(usersBefore);
    assertThat(count("SELECT COUNT(*) FROM tenant")).isEqualTo(tenantsBefore);
    assertThat(count("SELECT COUNT(*) FROM tenant_access WHERE id_user IN (?, ?)", demo.getIdUser(), owner.getIdUser()))
        .isZero();
    assertThat(count("SELECT COUNT(*) FROM user_access_token WHERE id_user = ?", demo.getIdUser())).isZero();
    assertThat(users.findById(demo.getIdUser()).orElseThrow().getNickname()).isEqualTo(demo.getNickname());
    // Mails of earlier tests may still arrive, so only mails to the invited address count
    assertThat(greenMail.getReceivedMessagesForDomain(newAddress)).isEmpty();
    // Language and own-property marker remain the visitor's own choice
    demoSession.put().uri("/api/user/nicknamelocale")
        .body(Map.of("nickname", demo.getNickname(), "localeStr", "de", "uiShowMyProperty", true)).exchange()
        .expectStatus().isOk();
    assertThat(users.findById(demo.getIdUser()).orElseThrow().getLocaleStr()).isEqualTo("de");
  }

  @Test
  @DisplayName("Security breaches never lock a demo account, while a regular user is locked by the same sequence")
  void breachesNeverLockDemoAccount() {
    User demo = createUser("guard-demo-" + hex(), true);
    RestTestClient sessionA = session(demo, login(demo));
    RestTestClient sessionB = session(demo, login(demo));
    breachSevenTimes(sessionA);
    assertThat(breachCount(demo)).isZero();
    sessionB.get().uri("/api/user/own").exchange().expectStatus().isOk();
    assertThat(login(demo)).isNotBlank();

    User regular = createUser("guard-" + hex(), true);
    RestTestClient regularSession = session(regular, login(regular));
    breachSevenTimes(regularSession);
    assertThat(breachCount(regular)).isGreaterThan(5);
    regularSession.get().uri("/api/user/own").exchange().expectStatus().is4xxClientError();
  }

  @Test
  @DisplayName("A demo account with a high breach count still logs in, a disabled one does not")
  void storedCounterDoesNotLockButDisabledDoes() {
    User demo = createUser("guard-demo-" + hex(), true);
    jdbc.update("UPDATE user SET security_breach_count = 99, limit_request_exceed_count = 99 WHERE id_user = ?",
        demo.getIdUser());
    emf.getCache().evict(User.class);
    session(demo, login(demo)).get().uri("/api/user/own").exchange().expectStatus().isOk();

    User disabled = createUser("guard-demo-" + hex(), false);
    client(disabled).post().uri("/api/login").body(loginBody(disabled)).exchange().expectStatus().isUnauthorized();
  }

  @Test
  @DisplayName("A profile update from a switched tenant keeps home tenant, roles, password and auth version")
  void profileUpdateFromSwitchedTenantKeepsHome() {
    User user = createUser("guard-" + hex(), true);
    Integer home = user.getIdTenant();
    Integer other = createTenant("Guard other", user.getIdUser());
    grants.save(new TenantAccess(user.getIdUser(), other, TenantAccessLevel.READ));
    User before = users.findById(user.getIdUser()).orElseThrow();
    String switched = jwtTokenHandler.createTokenForUser(before, 60, other);

    session(user, switched).put().uri("/api/user/nicknamelocale")
        .body(Map.of("nickname", user.getNickname(), "localeStr", "de-CH", "uiShowMyProperty", true)).exchange()
        .expectStatus().isOk();

    emf.getCache().evict(User.class);
    User after = users.findById(user.getIdUser()).orElseThrow();
    assertThat(after.getIdTenant()).isEqualTo(home);
    assertThat(after.getLocaleStr()).isEqualTo("de-CH");
    assertThat(after.getPassword()).isEqualTo(before.getPassword());
    assertThat(after.getAuthVersion()).isEqualTo(before.getAuthVersion());
    assertThat(after.getRoles()).extracting(Role::getRolename).containsExactly(Role.ROLE_USER);
    User parsed = (User) jwtTokenHandler.parseUserFromToken(login(user)).orElseThrow();
    assertThat(parsed.getIdTenant()).isEqualTo(home);
  }

  @Test
  @DisplayName("A share granted to the demo address before the change gives the demo session no access")
  void preexistingShareGivesNoAccess() {
    User owner = createUser("guard-" + hex(), true);
    User demo = createUser("guard-demo-" + hex(), true);
    grants.save(new TenantAccess(demo.getIdUser(), owner.getIdTenant(), TenantAccessLevel.READ));
    RestTestClient demoSession = session(demo, login(demo));

    demoSession.post().uri(TENANT + "/switchto/" + owner.getIdTenant()).exchange().expectStatus().isForbidden();
    User stored = users.findById(demo.getIdUser()).orElseThrow();
    session(demo, jwtTokenHandler.createTokenForUser(stored, 60, owner.getIdTenant())).get()
        .uri(TENANT + "/deletion-eligibility").exchange().expectStatus().isForbidden();

    session(owner, login(owner)).get().uri(TENANT + "/shares").exchange().expectStatus().isOk();
    assertThat(tenants.findById(owner.getIdTenant())).isPresent();
  }

  @Test
  @DisplayName("An enforced password rule never sends a demo account to the password dialog")
  void passwordRuleDoesNotForceDemoAccount() throws Exception {
    User demo = createUser("guard-demo-" + hex(), true);
    User regular = createUser("guard-" + hex(), true);
    String hashBefore = users.findById(demo.getIdUser()).orElseThrow().getPassword();
    // Creates the row with its defaults when the database has none yet
    globalparameters.getPasswordRegexProperties();
    Globalparameters rule = globalparameters.findById(GlobalParamKeyBaseDefault.GLOB_KEY_PASSWORT_REGEX).orElseThrow();
    byte[] original = rule.getPropertyBlob();
    try {
      rule.transformClassIntoBlobPropertis(new PasswordRegexProperties("^(?=.*[^A-Za-z0-9]).{12,}$",
          Map.of("en", "At least 12 characters with a special character"), true));
      globalparameters.saveAndFlush(rule);
      emf.getCache().evict(Globalparameters.class);

      assertThat(loginResponse(demo)).containsEntry("passwordRegexOk", true);
      assertThat(loginResponse(regular)).containsEntry("passwordRegexOk", false);
      assertThat(loginResponse(demo)).containsEntry("passwordRegexOk", true);
      assertThat(users.findById(demo.getIdUser()).orElseThrow().getPassword()).isEqualTo(hashBefore);
    } finally {
      Globalparameters restored = globalparameters.findById(GlobalParamKeyBaseDefault.GLOB_KEY_PASSWORT_REGEX)
          .orElseThrow();
      restored.setPropertyBlob(original);
      globalparameters.saveAndFlush(restored);
      emf.getCache().evict(Globalparameters.class);
    }
  }

  /** Seven requests that each raise a SecurityException: hiding a mail that does not exist. */
  private void breachSevenTimes(RestTestClient session) {
    for (int i = 0; i < 7; i++) {
      session.delete().uri("/api/mailsendrecv/-1").exchange().expectStatus().is4xxClientError();
    }
  }

  private void refused(RestTestClient.ResponseSpec response, String messageKey) {
    String text = messages.getMessage(messageKey, null, Locale.ENGLISH);
    assertThat(response.expectStatus().isBadRequest().expectBody(String.class).returnResult().getResponseBody())
        .contains(text);
  }

  private User createUser(String localPart, boolean enabled) {
    User user = new User(localPart + "@test.local", new BCryptPasswordEncoder().encode(PASSWORD), localPart, "en", 0);
    user.setEnabled(enabled);
    user.setRoles(List.of(roles.findByRolename(Role.ROLE_USER)));
    user = users.saveAndFlush(user);
    createdUsers.add(user);
    user.setIdTenant(createTenant(localPart, user.getIdUser()));
    return users.saveAndFlush(user);
  }

  private Integer createTenant(String name, Integer createIdUser) {
    Tenant tenant = new Tenant();
    tenant.setTenantName(name);
    tenant.setCreateIdUser(createIdUser);
    Integer idTenant = tenants.saveAndFlush(tenant).getIdTenant();
    createdTenants.add(idTenant);
    return idTenant;
  }

  /** Every user gets its own client address, so the login attempts of one test never block another. */
  private RestTestClient client(User user) {
    return restTestClient.mutate()
        .defaultHeader("X-Forwarded-For", "198.51.101." + (Math.floorMod(user.getIdUser(), 250) + 1)).build();
  }

  private RestTestClient session(User user, String jwt) {
    return client(user).mutate().defaultHeader("x-auth-token", jwt).build();
  }

  private Map<String, Object> loginBody(User user) {
    return Map.of("email", user.getUsername(), "password", PASSWORD, "timezoneOffset", 60);
  }

  private String login(User user) {
    return client(user).post().uri("/api/login").body(loginBody(user)).exchange().expectStatus().isOk().expectBody()
        .returnResult().getResponseHeaders().getFirst("x-auth-token");
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> loginResponse(User user) {
    String body = client(user).post().uri("/api/login").body(loginBody(user)).exchange().expectStatus().isOk()
        .expectBody(String.class).returnResult().getResponseBody();
    return JSON.readValue(body, Map.class);
  }

  private int breachCount(User user) {
    return jdbc.queryForObject("SELECT security_breach_count FROM user WHERE id_user = ?", Integer.class,
        user.getIdUser());
  }

  private long count(String sql, Object... args) {
    return jdbc.queryForObject(sql, Long.class, args);
  }

  private static String hex() {
    return UUID.randomUUID().toString().replace("-", "").substring(0, 10);
  }
}
