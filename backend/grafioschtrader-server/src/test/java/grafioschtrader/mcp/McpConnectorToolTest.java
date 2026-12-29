package grafioschtrader.mcp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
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
import grafiosch.service.EntityLimitService;
import grafiosch.types.AccessTokenScope;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.connector.instrument.generic.ProviderServer;
import grafioschtrader.entities.Tenant;
import grafioschtrader.repository.GenericConnectorDefJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.rest.BaseIntegrationTest;
import grafioschtrader.types.TenantKindType;
import jakarta.persistence.EntityManagerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The connector tools over the real HTTP path: who may call the check, what the client learns about the draft from the
 * tool list, and how refusals look. The class works with a user and tenant of its own, which it removes at the start
 * and at the end. What the check finds in the answers of a provider is the subject of
 * {@code ConnectorDraftCheckerTest}; here the installation keeps its rule that only public addresses are called.
 */
@TestInstance(Lifecycle.PER_CLASS)
class McpConnectorToolTest extends BaseIntegrationTest {

  private static final String EMAIL = "mcp-connector-tool@test.local";
  private static final String CHECK = "check_generic_connector";
  private static final String CREATE = "create_generic_connector_draft";
  private static final String GET = "get_generic_connector_draft";
  private static final String UPDATE = "update_generic_connector_draft";
  private static final Map<String, Object> TEST_CASE = Map.of("security", Map.of("historyExtension", "ABC"));
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired
  private McpConnectorToolService service;
  @Autowired
  private UserJpaRepository users;
  @Autowired
  private RoleJpaRepository roles;
  @Autowired
  private TenantJpaRepository tenants;
  @Autowired
  private UserAccessTokenJpaRepository tokens;
  @Autowired
  private GenericConnectorDefJpaRepository connectorDefs;
  @Autowired
  private EntityLimitService entityLimitService;
  @Autowired
  private JdbcTemplate jdbcTemplate;
  @Autowired
  private EntityManagerFactory entityManagerFactory;
  @Autowired
  private PlatformTransactionManager transactionManager;

  private final ProviderServer provider = new ProviderServer();
  private McpTestSwitch.State previousState;
  private User user;
  private String externalToken;
  private int requestId;

  @BeforeAll
  void setUp() {
    provider.answerJson("[]");
    removeUser();
    user = createUser();
    externalToken = personalToken(AccessTokenScope.WRITE_EXTERNAL);
    previousState = McpTestSwitch.current(jdbcTemplate);
    McpTestSwitch.open(jdbcTemplate, entityManagerFactory, "https://host.example/gt");
  }

  @AfterAll
  void tearDown() {
    provider.close();
    SecurityContextHolder.clearContext();
    McpTestSwitch.restore(jdbcTemplate, entityManagerFactory, previousState);
    removeUser();
  }

  @Test
  @DisplayName("Tokens for reading and for writing get HTTP 403 with the missing scope, and nothing is requested")
  void lowerScopesAreRefused() {
    for (AccessTokenScope scope : List.of(AccessTokenScope.READ, AccessTokenScope.WRITE)) {
      String token = personalToken(scope);
      for (String name : List.of(CHECK, CREATE, GET, UPDATE)) {
        String header = mcpRequest(token, "tools/call", Map.of("name", name, "arguments", Map.of("draft", draft())))
            .exchange().expectStatus().isForbidden().returnResult(String.class).getResponseHeaders()
            .getFirst(HttpHeaders.WWW_AUTHENTICATE);
        assertThat(header).contains("error=\"insufficient_scope\"").contains("mcp.external");
      }
    }
    assertThat(provider.requested()).isEmpty();
  }

  @Test
  @DisplayName("A draft too large for the filter is refused by the tool with the same reason")
  void largeDraftIsRefusedByTheTool() {
    Map<String, Object> draft = Map.of("readableName", "n".repeat(70_000), "shortId", "large", "domainUrl",
        provider.baseUrl(), "endpoints", List.of());

    JsonNode error = error(personalToken(AccessTokenScope.WRITE), Map.of("draft", draft));

    assertThat(error.get("code").asString()).isEqualTo("INSUFFICIENT_SCOPE");
    assertThat(error.get("message").asString()).contains("Write and external access");
  }

  @Test
  @DisplayName("The tool list describes the fields and names of the draft")
  void schemaOfTheDraft() {
    JsonNode result = call(externalToken, "tools/list", Map.of());
    JsonNode check = null;
    for (JsonNode tool : result.get("tools")) {
      check = CHECK.equals(tool.get("name").asString()) ? tool : check;
    }

    JsonNode properties = check.get("inputSchema").get("properties");
    JsonNode draft = properties.get("draft");
    assertThat(check.toString()).as("a reference would point to a definition that is not there").doesNotContain("$ref");
    assertThat(names(draft.get("required"))).containsExactlyInAnyOrder("shortId", "domainUrl", "endpoints");
    JsonNode endpoint = draft.get("properties").get("endpoints").get("items");
    assertThat(names(endpoint.get("required"))).containsExactlyInAnyOrder("feedSupport", "instrumentType",
        "urlTemplate", "responseFormat");
    assertThat(names(endpoint.at("/properties/jsonDataStructure/enum"))).contains("ARRAY_OF_OBJECTS",
        "PARALLEL_ARRAYS");
    assertThat(names(endpoint.at("/properties/fieldMappings/items/required"))).containsExactly("targetField");
    assertThat(properties.get("testCase").at("/properties/security/properties").has("idSecuritycurrency")).isTrue();
    assertThat(names(check.get("inputSchema").get("required"))).containsExactly("draft");
  }

  @Test
  @DisplayName("The address of this computer is refused with a finding")
  void localAddress() {
    JsonNode result = tool(externalToken, CHECK, Map.of("draft", draft(), "testCase", TEST_CASE));

    assertThat(result.get("verdict").asString()).isEqualTo("NOT_USABLE");
    assertThat(result.at("/endpoints/0/findings/0/code").asString()).isEqualTo("ADDRESS_REFUSED");
    assertThat(provider.requested()).isEmpty();
  }

  @Test
  @DisplayName("A field the contract does not know is refused with its path")
  void unknownField() {
    Map<String, Object> draft = new HashMap<>(draft());
    draft.put("activated", true);

    JsonNode error = error(externalToken, Map.of("draft", draft));

    assertThat(error.get("code").asString()).isEqualTo("INVALID_ARGUMENT");
    assertThat(error.get("parameter").asString()).isEqualTo("activated");
    assertThat(error.get("message").asString()).contains("shortId");
  }

  @Test
  @DisplayName("A security the tenant may not see cannot be compared with")
  void invisibleSecurity() {
    McpToolException refusal = refused(draft(),
        Map.of("security", Map.of("historyExtension", "ABC", "idSecuritycurrency", Integer.MAX_VALUE)));

    assertThat(refusal.getCode()).isEqualTo(McpErrorCode.NOT_OWNED);
    assertThat(refusal.getExtras()).containsEntry("parameter", "testCase.security.idSecuritycurrency");
  }

  @Test
  @DisplayName("A user whose tenant became read-only is refused although the token still has the scope")
  void readOnlyTenant() {
    user.setHomeTenantReadOnly(true);
    try {
      McpToolException refusal = refused(draft(), TEST_CASE);
      assertThat(refusal.getCode()).isEqualTo(McpErrorCode.DOMAIN_ERROR);
      assertThat(refusal.getMessageKey()).isEqualTo("gt.mcp.tenant.read.only");
    } finally {
      user.setHomeTenantReadOnly(false);
    }
  }

  @Test
  @DisplayName("Used up checks of the day are reported as such")
  void usedUpBudget() {
    jdbcTemplate.update("""
        INSERT INTO entity_limit (limit_type, entity_name, id_user, limit_value, created_by, last_modified_by,
          last_modified_time, version) VALUES (2, ?, ?, 0, 0, 0, CURRENT_TIMESTAMP, 0)""",
        LimitKeyConfig.ENTITY_NAME_CONNECTOR_DRAFT_CHECK, user.getIdUser());
    entityLimitService.evictUser(user.getIdUser());
    try {
      JsonNode error = error(externalToken, Map.of("draft", draft(), "testCase", TEST_CASE));
      assertThat(error.get("code").asString()).isEqualTo("DOMAIN_ERROR");
      assertThat(error.get("message").asString()).contains("connector checks of today are used up");
    } finally {
      jdbcTemplate.update("DELETE FROM entity_limit WHERE id_user = ?", user.getIdUser());
      entityLimitService.evictUser(user.getIdUser());
    }
  }

  @Test
  @DisplayName("A saved draft is returned with the next steps, and its short id is taken from then on")
  void createDraft() {
    Map<String, Object> draft = new HashMap<>(draft());
    draft.put("needsApiKey", true);
    draft.put("readableName", "Saved by an assistant");
    draft.put("description", Map.of("de", "Kurse", "en", "Prices"));
    try {
      JsonNode saved = tool(externalToken, CREATE, Map.of("draft", draft));

      assertThat(saved.get("idGenericConnector").asInt()).isPositive();
      assertThat(saved.get("shortId").asString()).isEqualTo("mcpcheck");
      assertThat(saved.get("activated").asBoolean()).isFalse();
      assertThat(saved.get("nextSteps")).hasSize(4);
      assertThat(jdbcTemplate.queryForObject("SELECT created_by FROM generic_connector_def WHERE short_id = 'mcpcheck'",
          Integer.class)).isEqualTo(user.getIdUser());

      JsonNode error = error(externalToken, CREATE, Map.of("draft", draft));
      assertThat(error.get("code").asString()).isEqualTo("INVALID_ARGUMENT");
      assertThat(error.get("parameter").asString()).isEqualTo("shortId");
    } finally {
      connectorDefs.findByShortId("mcpcheck").ifPresent(connectorDefs::delete);
    }
  }

  @Test
  @DisplayName("A saved draft is listed as changeable, read back and replaced by what was read and changed")
  void changeDraft() {
    Map<String, Object> draft = new HashMap<>(draft());
    draft.put("readableName", "Saved by an assistant");
    draft.put("description", Map.of("de", "Kurse", "en", "Prices"));
    try {
      tool(externalToken, CREATE, Map.of("draft", draft));
      JsonNode listed = null;
      for (JsonNode connector : tool(externalToken, "list_generic_connectors", Map.of()).get("genericConnectors")) {
        listed = "mcpcheck".equals(connector.get("shortId").asString()) ? connector : listed;
      }
      assertThat(listed.get("changeable").asBoolean()).isTrue();

      ObjectNode read = (ObjectNode) tool(externalToken, GET, Map.of("shortId", "mcpcheck"));
      read.put("readableName", "Improved by an assistant");
      JsonNode saved = tool(externalToken, UPDATE, Map.of("draft", JSON.convertValue(read, Map.class)));

      assertThat(saved.get("name").asString()).isEqualTo("Improved by an assistant");
      assertThat(saved.get("activated").asBoolean()).isFalse();
      assertThat(tool(externalToken, GET, Map.of("shortId", "mcpcheck"))).isEqualTo(read);

      JsonNode error = error(externalToken, GET, Map.of("shortId", "finnhub-unknown"));
      assertThat(error.get("code").asString()).isEqualTo("INVALID_ARGUMENT");
      assertThat(error.get("parameter").asString()).isEqualTo("shortId");
    } finally {
      connectorDefs.findByShortId("mcpcheck").ifPresent(connectorDefs::delete);
    }
  }

  @Test
  @DisplayName("The tools that save declare name and description as mandatory")
  void schemaOfTheSavedDraft() {
    List<String> described = new ArrayList<>();
    for (JsonNode tool : call(externalToken, "tools/list", Map.of()).get("tools")) {
      if (List.of(CREATE, UPDATE).contains(tool.get("name").asString())) {
        assertThat(names(tool.at("/inputSchema/properties/draft/required"))).containsExactlyInAnyOrder("shortId",
            "domainUrl", "endpoints", "readableName", "description");
        described.add(tool.get("name").asString());
      }
    }
    assertThat(described).containsExactlyInAnyOrder(CREATE, UPDATE);
  }

  @Test
  @DisplayName("The list names generic and built-in connectors without headers")
  void listConnectors() {
    Map<String, Object> draft = new HashMap<>(draft());
    draft.put("readableName", "Saved by an assistant");
    draft.put("description", Map.of("de", "Kurse", "en", "Prices"));
    try {
      tool(externalToken, CREATE, Map.of("draft", draft));
      JsonNode result = tool(personalToken(AccessTokenScope.READ), "list_generic_connectors", Map.of());

      assertThat(result.get("genericConnectors")).isNotEmpty();
      assertThat(result.get("genericConnectors").get(0).propertyNames()).containsExactlyInAnyOrder("shortId", "name",
          "domainUrl", "activated", "changeable", "needsApiKey", "supportedCategories", "geoRestrictions", "endpoints");
      List<String> builtIn = new ArrayList<>();
      result.get("builtInConnectors").forEach(connector -> builtIn.add(connector.get("shortId").asString()));
      assertThat(builtIn).contains("yahoo", "finnhub");
    } finally {
      connectorDefs.findByShortId("mcpcheck").ifPresent(connectorDefs::delete);
    }
  }

  // ------------------------------------------------ Helpers ----------------------------------------------

  private Map<String, Object> draft() {
    return Map.of("shortId", "mcpcheck", "domainUrl", provider.baseUrl(), "endpoints",
        List.of(Map.of("feedSupport", "FS_HISTORY", "instrumentType", "SECURITY", "urlTemplate", "h/{ticker}",
            "responseFormat", "JSON", "jsonDataStructure", "ARRAY_OF_OBJECTS", "fieldMappings",
            List.of(Map.of("targetField", "date", "source", "d"), Map.of("targetField", "close", "source", "c")))));
  }

  private McpToolException refused(Map<String, Object> draft, Map<String, Object> testCase) {
    UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(user.getUsername(),
        null, user.getAuthorities());
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
    McpToolException refusal = catchThrowableOfType(McpToolException.class,
        () -> service.checkGenericConnector(draft, testCase));
    assertThat(refusal).isNotNull();
    return refusal;
  }

  private static List<String> names(JsonNode array) {
    List<String> names = new ArrayList<>();
    array.forEach(name -> names.add(name.asString()));
    return names;
  }

  private JsonNode tool(String token, String name, Map<String, Object> arguments) {
    JsonNode result = call(token, "tools/call", Map.of("name", name, "arguments", arguments));
    assertThat(result.get("isError").asBoolean()).as(result.toString()).isFalse();
    return JSON.readTree(result.at("/content/0/text").asString());
  }

  private JsonNode error(String token, Map<String, Object> arguments) {
    return error(token, CHECK, arguments);
  }

  private JsonNode error(String token, String name, Map<String, Object> arguments) {
    JsonNode result = call(token, "tools/call", Map.of("name", name, "arguments", arguments));
    assertThat(result.get("isError").asBoolean()).as(result.toString()).isTrue();
    return JSON.readTree(result.at("/content/0/text").asString());
  }

  private JsonNode call(String token, String method, Map<String, Object> params) {
    return JSON.readTree(mcpRequest(token, method, params).exchange().expectStatus().isOk().expectBody(String.class)
        .returnResult().getResponseBody()).get("result");
  }

  private RequestHeadersSpec<?> mcpRequest(String token, String method, Map<String, Object> params) {
    return restTestClient.post().uri("/api/mcp").header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
        .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM).contentType(MediaType.APPLICATION_JSON)
        .body(JSON.writeValueAsString(Map.of("jsonrpc", "2.0", "id", ++requestId, "method", method, "params", params)));
  }

  private String personalToken(AccessTokenScope scope) {
    String plain = UserAccessToken.TOKEN_PREFIX + UUID.randomUUID().toString().replace("-", "");
    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
    tokens.save(new UserAccessToken(user.getIdUser(), "connector-" + requestId++, UserAccessToken.hashToken(plain),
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
}
