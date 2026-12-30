package grafioschtrader.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.client.RestTestClient.RequestHeadersSpec;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.entities.UserAccessToken;
import grafiosch.exportdelete.MySqlDeleteMyData;
import grafiosch.repository.RoleJpaRepository;
import grafiosch.repository.UserAccessTokenJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafiosch.types.AccessTokenScope;
import grafioschtrader.entities.Tenant;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.rest.BaseIntegrationTest;
import grafioschtrader.types.TenantKindType;
import jakarta.persistence.EntityManagerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Calls tools of the MCP server over HTTP as a user that exists only for the test class. */
abstract class McpToolTestBase extends BaseIntegrationTest {

  protected static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired
  protected JdbcTemplate jdbcTemplate;
  @Autowired
  protected EntityManagerFactory entityManagerFactory;
  @Autowired
  private UserJpaRepository users;
  @Autowired
  private RoleJpaRepository roles;
  @Autowired
  private TenantJpaRepository tenants;
  @Autowired
  private UserAccessTokenJpaRepository tokens;
  @Autowired
  private PlatformTransactionManager transactionManager;

  private final String email;
  protected User user;
  private int requestId;

  /** @param email address of the user the class creates and deletes */
  protected McpToolTestBase(String email) {
    this.email = email;
  }

  protected static List<String> names(JsonNode array) {
    List<String> names = new ArrayList<>();
    array.forEach(name -> names.add(name.asString()));
    return names;
  }

  protected JsonNode tool(String token, String name, Map<String, Object> arguments) {
    JsonNode result = call(token, "tools/call", Map.of("name", name, "arguments", arguments));
    assertThat(result.get("isError").asBoolean()).as(result.toString()).isFalse();
    return JSON.readTree(result.at("/content/0/text").asString());
  }

  protected JsonNode error(String token, String name, Map<String, Object> arguments) {
    JsonNode result = call(token, "tools/call", Map.of("name", name, "arguments", arguments));
    assertThat(result.get("isError").asBoolean()).as(result.toString()).isTrue();
    return JSON.readTree(result.at("/content/0/text").asString());
  }

  protected JsonNode call(String token, String method, Map<String, Object> params) {
    return JSON.readTree(mcpRequest(token, method, params).exchange().expectStatus().isOk().expectBody(String.class)
        .returnResult().getResponseBody()).get("result");
  }

  protected RequestHeadersSpec<?> mcpRequest(String token, String method, Map<String, Object> params) {
    return restTestClient.post().uri("/api/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM).contentType(MediaType.APPLICATION_JSON)
        .body(JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", ++requestId, "method", method, "params", params)));
  }

  protected String personalToken(AccessTokenScope scope) {
    String plain = UserAccessToken.TOKEN_PREFIX + UUID.randomUUID().toString().replace("-", "");
    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
    tokens.save(new UserAccessToken(user.getIdUser(), "tool-" + requestId++, UserAccessToken.hashToken(plain),
        plain.substring(0, UserAccessToken.DISPLAY_PREFIX_LENGTH), scope, now, now.plusDays(1)));
    return plain;
  }

  protected User createUser() {
    String nickname = email.substring(0, email.indexOf('@'));
    User created = new User(email, new BCryptPasswordEncoder().encode("A123abcd"), nickname, "en", 0);
    created.setEnabled(true);
    created.setRoles(List.of(roles.findByRolename(Role.ROLE_USER)));
    created = users.saveAndFlush(created);
    created.setIdTenant(tenants
        .saveAndFlush(new Tenant(nickname, "CHF", created.getIdUser(), TenantKindType.MAIN, false)).getIdTenant());
    return users.saveAndFlush(created);
  }

  /** Gives the user of this class another role; the next call of a tool already uses it. */
  protected void changeRole(String roleName) {
    // As in GT, an administrator or a privileged user keeps the role of a user
    user.setRoles(Stream.of(roleName, Role.ROLE_LIMIT_EDIT.equals(roleName) ? roleName : Role.ROLE_USER).distinct()
        .map(roles::findByRolename).collect(Collectors.toList()));
    user = users.saveAndFlush(user);
  }

  /** Makes the tenant of the user read-only or writable again. */
  protected void changeReadOnly(boolean readOnly) {
    user.setHomeTenantReadOnly(readOnly);
    user = users.saveAndFlush(user);
  }

  /** Deletes the account of this class, including one a failed earlier run left behind. */
  protected void removeUser() {
    new TransactionTemplate(transactionManager).executeWithoutResult(_ -> users.findByEmail(email).ifPresent(u -> {
      jdbcTemplate.update("DELETE FROM entity_limit WHERE id_user = ?", u.getIdUser());
      if (u.getIdTenant() == null) {
        jdbcTemplate.update("DELETE FROM user WHERE id_user = ?", u.getIdUser());
      } else {
        new MySqlDeleteMyData(jdbcTemplate, u).deleteMyData();
      }
    }));
  }
}
