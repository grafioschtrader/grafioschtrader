package grafioschtrader.mcp.oauth;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import grafiosch.entities.OAuthAuthorization;
import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.entities.UserAccessToken;
import grafiosch.exportdelete.MySqlDeleteMyData;
import grafiosch.repository.OAuthAuthorizationJpaRepository;
import grafiosch.repository.RoleJpaRepository;
import grafiosch.repository.UserAccessTokenJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafiosch.security.AccessTokenAuthenticationService;
import grafiosch.types.AccessTokenKind;
import grafiosch.types.AccessTokenScope;
import grafioschtrader.entities.Tenant;
import grafioschtrader.mcp.McpTestSwitch;
import grafioschtrader.mcp.oauth.OAuthRequestStore.CodeGrant;
import grafioschtrader.mcp.oauth.OAuthRequestStore.PendingRequest;
import grafioschtrader.mcp.oauth.OAuthTokenService.Failure;
import grafioschtrader.mcp.oauth.OAuthTokenService.Issued;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.rest.BaseIntegrationTest;
import grafioschtrader.types.TenantKindType;
import jakarta.persistence.EntityManagerFactory;

/**
 * A demo account cannot hand an MCP client a bearer access: the consent is answered as a refusal, a code or a refresh
 * token of a demo account issues nothing, and a token that existed before demo accounts were refused authenticates no
 * request. A regular user with the same token proves that the refusal comes from the demo rule.
 *
 * <p>
 * The validated authorization request is put into the request store directly, because the validation fetches a client
 * metadata document from a public HTTPS address, which a test cannot serve.
 * </p>
 */
class DemoAccountOAuthTest extends BaseIntegrationTest {

  private static final String DEMO = "gt5@grafioschtrader.info";
  private static final String REGULAR = "demo-oauth-user@test.local";
  private static final String ISSUER = "https://host.example/gt";
  private static final String CLIENT_ID = "https://client.example/oauth/metadata.json";
  private static final String REDIRECT_URI = "https://client.example/cb";

  @Autowired
  private OAuthRequestStore requestStore;
  @Autowired
  private OAuthTokenService tokenService;
  @Autowired
  private AccessTokenAuthenticationService accessTokenAuthenticationService;
  @Autowired
  private UserAccessTokenJpaRepository tokens;
  @Autowired
  private OAuthAuthorizationJpaRepository authorizations;
  @Autowired
  private UserJpaRepository users;
  @Autowired
  private RoleJpaRepository roles;
  @Autowired
  private TenantJpaRepository tenants;
  @Autowired
  private JdbcTemplate jdbcTemplate;
  @Autowired
  private EntityManagerFactory entityManagerFactory;
  @Autowired
  private PlatformTransactionManager transactionManager;

  private User demo;
  private User regular;

  @BeforeEach
  void setUp() {
    removeUsers();
    demo = createUser(DEMO);
    regular = createUser(REGULAR);
    McpTestSwitch.open(jdbcTemplate, entityManagerFactory, ISSUER);
  }

  @AfterEach
  void tearDown() {
    McpTestSwitch.close(jdbcTemplate, entityManagerFactory);
    removeUsers();
  }

  @Test
  @DisplayName("The consent of a demo account redirects with access_denied and writes no authorization")
  void consentIsDenied() {
    String id = requestStore.putRequest(new PendingRequest(CLIENT_ID, "Spike Assistant", "client.example", REDIRECT_URI,
        "s1", "challenge", AccessTokenScope.READ, ISSUER + "/api/mcp", System.nanoTime()));
    String redirect = restTestClient.mutate()
        .defaultHeader("x-auth-token", jwtTokenHandler.createTokenForUser(demo, 60)).build().post()
        .uri("/api/oauth/consent").contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("authorizationRequestId", id, "approve", true)).exchange().expectStatus().isOk()
        .expectBody(Map.class).returnResult().getResponseBody().get("redirect").toString();

    var query = UriComponentsBuilder.fromUri(URI.create(redirect)).build().getQueryParams();
    assertThat(query.getFirst("error")).isEqualTo("access_denied");
    assertThat(query.containsKey("code")).isFalse();
    assertThat(authorizations.findByIdUserOrderByCreatedAtDesc(demo.getIdUser())).isEmpty();
    assertThat(requestStore.peekRequest(id)).isNull();
  }

  @Test
  @DisplayName("A code or a refresh token of a demo account issues no token pair")
  void codeAndRefreshAreRefused() {
    var issued = tokenService.issueForCode(new CodeGrant(demo.getIdUser(), CLIENT_ID, "Spike Assistant", REDIRECT_URI,
        "challenge", AccessTokenScope.READ, ISSUER + "/api/mcp", System.nanoTime()));
    assertThat(issued).isInstanceOf(Failure.class);
    assertThat(((Failure) issued).error()).isEqualTo("invalid_grant");
    assertThat(authorizations.findByIdUserOrderByCreatedAtDesc(demo.getIdUser())).isEmpty();

    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
    OAuthAuthorization family = authorizations.save(new OAuthAuthorization(demo.getIdUser(), CLIENT_ID,
        "Spike Assistant", AccessTokenScope.READ, ISSUER + "/api/mcp", now.minusMinutes(5)));
    String refresh = UserAccessToken.TOKEN_PREFIX + UUID.randomUUID().toString().replace("-", "");
    tokens.save(UserAccessToken.forOAuth(family, AccessTokenKind.OAUTH_REFRESH, UserAccessToken.hashToken(refresh),
        refresh.substring(0, UserAccessToken.DISPLAY_PREFIX_LENGTH), now, now.plusDays(1)));
    var refreshed = tokenService.refresh(refresh, CLIENT_ID, null, null);
    assertThat(refreshed).isInstanceOf(Failure.class);
    assertThat(((Failure) refreshed).error()).isEqualTo("invalid_grant");
  }

  @Test
  @DisplayName("A token created before demo accounts were refused authenticates no request, a regular one does")
  void existingTokenIsRefused() {
    String demoToken = personalToken(demo);
    String regularToken = personalToken(regular);
    assertThat(accessTokenAuthenticationService.authenticate(demoToken, null)).isEmpty();
    assertThat(accessTokenAuthenticationService.authenticate(regularToken, null)).isPresent();
  }

  @Test
  @DisplayName("A token response names the granted scope, and a refresh never widens READ to WRITE")
  void grantedScopeInTokenResponse() {
    Issued read = (Issued) tokenService.issueForCode(grant(regular, AccessTokenScope.READ));
    assertThat(read.scope()).isEqualTo("mcp.read");
    Issued refreshed = (Issued) tokenService.refresh(read.refreshToken(), CLIENT_ID, null, "mcp.read mcp.write");
    assertThat(refreshed.scope()).isEqualTo("mcp.read");

    Issued write = (Issued) tokenService.issueForCode(grant(regular, AccessTokenScope.WRITE));
    assertThat(write.scope()).isEqualTo("mcp.read mcp.write");

    regular.setHomeTenantReadOnly(true);
    regular = users.saveAndFlush(regular);
    Issued readOnly = (Issued) tokenService.issueForCode(grant(regular, AccessTokenScope.WRITE));
    assertThat(readOnly.scope()).as("a read-only home tenant gets no writing token").isEqualTo("mcp.read");
  }

  private static CodeGrant grant(User user, AccessTokenScope scope) {
    return new CodeGrant(user.getIdUser(), CLIENT_ID, "Spike Assistant", REDIRECT_URI, "challenge", scope,
        ISSUER + "/api/mcp", System.nanoTime());
  }

  private String personalToken(User user) {
    String plain = UserAccessToken.TOKEN_PREFIX + UUID.randomUUID().toString().replace("-", "");
    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
    tokens.save(new UserAccessToken(user.getIdUser(), "demo-oauth-test", UserAccessToken.hashToken(plain),
        plain.substring(0, UserAccessToken.DISPLAY_PREFIX_LENGTH), AccessTokenScope.READ, now, now.plusDays(1)));
    return plain;
  }

  private User createUser(String email) {
    String nickname = email.substring(0, email.indexOf('@'));
    User user = new User(email, new BCryptPasswordEncoder().encode("A123abcd"), nickname, "en", 0);
    user.setEnabled(true);
    user.setRoles(List.of(roles.findByRolename(Role.ROLE_USER)));
    user = users.saveAndFlush(user);
    user.setIdTenant(
        tenants.saveAndFlush(new Tenant(nickname, "CHF", user.getIdUser(), TenantKindType.MAIN, false)).getIdTenant());
    return users.saveAndFlush(user);
  }

  /** Deletes the accounts of this class, including those a failed earlier run left behind. */
  private void removeUsers() {
    new TransactionTemplate(transactionManager).executeWithoutResult(_ -> {
      for (String email : List.of(DEMO, REGULAR)) {
        users.findByEmail(email).ifPresent(user -> {
          if (user.getIdTenant() == null) {
            jdbcTemplate.update("DELETE FROM user WHERE id_user = ?", user.getIdUser());
          } else {
            new MySqlDeleteMyData(jdbcTemplate, user).deleteMyData();
          }
        });
      }
    });
    entityManagerFactory.getCache().evictAll();
  }
}
