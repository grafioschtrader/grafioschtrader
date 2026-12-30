package grafioschtrader.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

import grafiosch.entities.Role;
import grafiosch.limit.EntityLimitCache;
import grafiosch.types.AccessTokenScope;
import grafioschtrader.entities.ImportTransactionPlatform;
import grafioschtrader.repository.ImportTransactionPlatformJpaRepository;
import tools.jackson.databind.JsonNode;

/** Saving import templates over HTTP in a group that exists only for this class. */
@TestInstance(Lifecycle.PER_CLASS)
class McpImportTemplateSaveTest extends McpToolTestBase {

  private static final String GROUP = "MCP template save test";
  private static final String ENTITY = "ImportTransactionTemplate";
  private static final String GET = "get_import_template";
  private static final String CREATE = "create_import_template";
  private static final String UPDATE = "update_import_template";

  private static final String TEMPLATE = """
      Datum {datetime|P|N}
      Art {transType|P|N}
      ISIN {isin|P|N}
      Total {cac|P|SL} {ta|SL|N}
      [END]
      transType=ACCUMULATE|Kauf
      dateFormat=dd.MM.yyyy
      overRuleSeparators=All<'|.>
      templatePurpose=Kauf
      """;

  @Autowired
  private ImportTransactionPlatformJpaRepository platforms;
  @Autowired
  private EntityLimitCache entityLimitCache;

  private McpTestSwitch.State previousState;
  private String token;
  private Integer idGroup;

  McpImportTemplateSaveTest() {
    super("mcp-import-template-save@test.local");
  }

  @BeforeAll
  void setUp() {
    removeGroup();
    removeUser();
    user = createUser();
    token = personalToken(AccessTokenScope.WRITE_EXTERNAL);
    previousState = McpTestSwitch.current(jdbcTemplate);
    McpTestSwitch.open(jdbcTemplate, entityManagerFactory, "https://host.example/gt");
    var group = new ImportTransactionPlatform();
    group.setName(GROUP);
    idGroup = platforms.saveAndFlush(group).getId();
  }

  @AfterAll
  void tearDown() {
    McpTestSwitch.restore(jdbcTemplate, entityManagerFactory, previousState);
    removeRequests();
    removeGroup();
    removeUser();
  }

  @BeforeEach
  void emptyGroup() {
    removeRequests();
    jdbcTemplate.update("DELETE FROM imp_trans_template WHERE id_trans_imp_platform = ?", idGroup);
    jdbcTemplate.update("DELETE FROM user_entity_change_count WHERE id_user = ?", user.getIdUser());
    setLimit("DAY", null);
    setLimit("MAX", null);
    setOwner(0);
    changeRole(Role.ROLE_USER);
  }

  @Test
  @DisplayName("The owner of a group saves directly, repeats without effect and changes also the date alone")
  void ownerSaves() {
    setOwner(user.getIdUser());
    JsonNode created = create(TEMPLATE);
    assertThat(created.get("outcome").asString()).isEqualTo("CREATED");
    int id = created.get("idImportTemplate").asInt();
    assertThat(jdbcTemplate.queryForMap("""
        SELECT template_purpose, created_by, valid_since FROM imp_trans_template WHERE id_trans_imp_template = ?""",
        id)).containsEntry("template_purpose", "Kauf").containsEntry("created_by", user.getIdUser());

    // Line breaks and the place of the purpose differ after reading, which is no change
    JsonNode stored = tool(token, GET, Map.of("idImportTemplate", id));
    Map<?, ?> unchanged = JSON.convertValue(stored.get("draft"), Map.class);
    assertThat(update(id, stored.get("version").asInt(), unchanged).get("outcome").asString())
        .isEqualTo("UNCHANGED_STORED");
    assertThat(create(TEMPLATE).get("outcome").asString()).isEqualTo("UNCHANGED_STORED");
    assertThat(changes()).isEqualTo(1);

    JsonNode updated = update(id, created.get("version").asInt(), draft("2021-05-01", TEMPLATE));
    assertThat(updated.get("outcome").asString()).isEqualTo("UPDATED");
    assertThat(updated.get("version").asInt()).isGreaterThan(created.get("version").asInt());
    assertThat(validSince(id)).isEqualTo(LocalDate.of(2021, 5, 1));
    assertThat(changes()).isEqualTo(2);

    // The first version is out of date now
    JsonNode error = error(token, UPDATE,
        updateArguments(id, created.get("version").asInt(), draft("2022-01-01", TEMPLATE)));
    assertThat(error.get("message").asString()).contains("changed meanwhile");
    assertThat(validSince(id)).isEqualTo(LocalDate.of(2021, 5, 1));
  }

  @ParameterizedTest
  @ValueSource(strings = { Role.ROLE_ADMIN, Role.ROLE_ALL_EDIT })
  @DisplayName("Administrators and privileged users save directly in every group")
  void privilegedUsers(String role) {
    changeRole(role);
    assertThat(create(TEMPLATE).get("outcome").asString()).isEqualTo("CREATED");
    assertThat(templates()).isEqualTo(1);
    assertThat(requests()).isZero();
  }

  @ParameterizedTest
  @ValueSource(strings = { Role.ROLE_USER, Role.ROLE_LIMIT_EDIT })
  @DisplayName("In a foreign group other users only submit requests, each of them once")
  void foreignGroup(String role) {
    changeRole(role);
    JsonNode proposed = create(TEMPLATE);
    assertThat(proposed.get("outcome").asString()).isEqualTo("PROPOSED_NEW");
    assertThat(proposed.get("idImportTemplate").isNull()).isTrue();
    assertThat(create(TEMPLATE).get("outcome").asString()).isEqualTo("UNCHANGED_REQUESTED");
    assertThat(templates()).isZero();
    assertThat(
        jdbcTemplate.queryForObject("SELECT note_request FROM propose_request WHERE entity = ? AND created_by = ?",
            String.class, ENTITY, user.getIdUser())).isEqualTo("Beleg wird nicht erkannt");

    int id = store();
    int version = tool(token, GET, Map.of("idImportTemplate", id)).get("version").asInt();
    Map<String, Object> changed = draft("2020-01-01", TEMPLATE.replace("Total ", "Betrag "));
    assertThat(update(id, version, changed).get("outcome").asString()).isEqualTo("PROPOSED_CHANGE");
    assertThat(update(id, version, changed).get("outcome").asString()).isEqualTo("UNCHANGED_REQUESTED");
    assertThat(text(id)).contains("Total ").doesNotContain("Betrag ");
    assertThat(requests()).isEqualTo(2);
    assertThat(changes()).isEqualTo(2);
  }

  @Test
  @DisplayName("A used key replaces nothing, neither by a new template nor by a change")
  void usedKey() {
    setOwner(user.getIdUser());
    int id = create(TEMPLATE).get("idImportTemplate").asInt();
    JsonNode error = error(token, CREATE, createArguments(draft("2020-01-01", TEMPLATE.replace("Total ", "Summe "))));
    assertThat(error.get("code").asString()).isEqualTo("DOMAIN_ERROR");
    assertThat(text(id)).contains("Total ");

    JsonNode second = tool(token, CREATE, createArguments(draft("2023-01-01", TEMPLATE)));
    error(token, UPDATE, updateArguments(second.get("idImportTemplate").asInt(), second.get("version").asInt(),
        draft("2020-01-01", TEMPLATE)));
    assertThat(validSince(second.get("idImportTemplate").asInt())).isEqualTo(LocalDate.of(2023, 1, 1));
    assertThat(changes()).isEqualTo(2);
  }

  @Test
  @DisplayName("A draft with errors is refused with all findings")
  void faultyDraft() {
    setOwner(user.getIdUser());
    JsonNode error = error(token, CREATE, createArguments(
        draft("2020-01-01", TEMPLATE.replace("{ta|SL|N}", "51.02").replace("{isin|P|N}", "{isinn|P|N}"))));
    assertThat(error.get("code").asString()).isEqualTo("INVALID_ARGUMENT");
    assertThat(error.get("findings").valueStream().map(finding -> finding.get("code").asString()))
        .containsExactlyInAnyOrder("REQUIRED_FIELD_MISSING", "UNKNOWN_FIELD");
    assertThat(
        error(token, CREATE, createArguments(draft("2020-01-01", TEMPLATE.replace("templatePurpose=Kauf\n", ""))))
            .at("/findings/0/code").asString()).isEqualTo("PURPOSE_INVALID");
    Map<String, Object> withoutReason = new HashMap<>(createArguments(draft("2020-01-01", TEMPLATE)));
    withoutReason.put("reason", " ");
    assertThat(error(token, CREATE, withoutReason).get("parameter").asString()).isEqualTo("reason");
    assertThat(templates()).isZero();
  }

  @Test
  @DisplayName("Weaker tokens and a read-only tenant cannot save")
  void missingPermission() {
    setOwner(user.getIdUser());
    for (AccessTokenScope scope : List.of(AccessTokenScope.READ, AccessTokenScope.WRITE)) {
      mcpRequest(personalToken(scope), "tools/call",
          Map.of("name", CREATE, "arguments", createArguments(draft("2020-01-01", TEMPLATE)))).exchange().expectStatus()
              .isForbidden();
    }
    changeReadOnly(true);
    try {
      assertThat(error(token, CREATE, createArguments(draft("2020-01-01", TEMPLATE))).get("message").asString())
          .contains("read-only");
    } finally {
      changeReadOnly(false);
    }
    assertThat(templates()).isZero();
  }

  @Test
  @DisplayName("The same request sent twice at the same time is stored and counted once")
  void simultaneousRequests() throws Exception {
    var start = new CyclicBarrier(2);
    try (var executor = Executors.newFixedThreadPool(2)) {
      List<Future<JsonNode>> calls = List.of(1, 2).stream().map(_ -> executor.submit(() -> {
        start.await();
        return create(TEMPLATE);
      })).toList();
      assertThat(List.of(calls.get(0).get().get("outcome").asString(), calls.get(1).get().get("outcome").asString()))
          .containsExactlyInAnyOrder("PROPOSED_NEW", "UNCHANGED_REQUESTED");
    }
    assertThat(requests()).isEqualTo(1);
    assertThat(changes()).isEqualTo(1);
  }

  @Test
  @DisplayName("The limits are those of the dialog and are explained")
  void limits() {
    setOwner(user.getIdUser());
    setLimit("MAX", 1);
    create(TEMPLATE);
    JsonNode error = error(token, CREATE, createArguments(draft("2023-01-01", TEMPLATE)));
    assertThat(error.get("code").asString()).isEqualTo("DOMAIN_ERROR");
    assertThat(error.get("message").asString()).contains("as many import templates");
    setLimit("MAX", null);
    setLimit("DAY", 1);
    assertThat(error(token, CREATE, createArguments(draft("2023-01-01", TEMPLATE))).get("message").asString())
        .contains("daily limit");
    // What changes nothing needs no budget
    assertThat(create(TEMPLATE).get("outcome").asString()).isEqualTo("UNCHANGED_STORED");
    assertThat(templates()).isEqualTo(1);
    assertThat(changes()).isEqualTo(1);
  }

  private JsonNode create(String text) {
    return tool(token, CREATE, createArguments(draft("2020-01-01", text)));
  }

  private JsonNode update(int idTemplate, int version, Map<?, ?> draft) {
    return tool(token, UPDATE, updateArguments(idTemplate, version, draft));
  }

  private Map<String, Object> createArguments(Map<String, Object> draft) {
    return Map.of("idTemplateGroup", idGroup, "draft", draft, "reason", "Beleg wird nicht erkannt");
  }

  private static Map<String, Object> updateArguments(int idTemplate, int version, Map<?, ?> draft) {
    return Map.of("idImportTemplate", idTemplate, "version", version, "draft", draft, "reason", "Neuer Anker");
  }

  private static Map<String, Object> draft(String validSince, String text) {
    return Map.of("category", "BUY_INSTRUMENT", "documentType", "PDF", "language", "de", "validSince", validSince,
        "templateText", text);
  }

  /** Stores a template of somebody else. */
  private int store() {
    jdbcTemplate.update("""
        INSERT INTO imp_trans_template (id_trans_imp_platform, template_format_type, template_purpose,
          template_category, template_as_txt, valid_since, template_language, created_by, creation_time,
          last_modified_by, last_modified_time, version)
        VALUES (?, 0, 'Kauf', 3, ?, '2020-01-01', 'de', 0, NOW(), 0, NOW(), 0)""", idGroup, TEMPLATE);
    return jdbcTemplate.queryForObject(
        "SELECT MAX(id_trans_imp_template) FROM imp_trans_template WHERE id_trans_imp_platform = ?", Integer.class,
        idGroup);
  }

  private String text(int idTemplate) {
    return jdbcTemplate.queryForObject("SELECT template_as_txt FROM imp_trans_template WHERE id_trans_imp_template = ?",
        String.class, idTemplate);
  }

  private LocalDate validSince(int idTemplate) {
    return jdbcTemplate.queryForObject("SELECT valid_since FROM imp_trans_template WHERE id_trans_imp_template = ?",
        LocalDate.class, idTemplate);
  }

  private int templates() {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM imp_trans_template WHERE id_trans_imp_platform = ?",
        Integer.class, idGroup);
  }

  private int requests() {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM propose_request WHERE entity = ? AND created_by = ?",
        Integer.class, ENTITY, user.getIdUser());
  }

  /** What counts for the daily limit. */
  private int changes() {
    return jdbcTemplate.queryForObject("""
        SELECT COALESCE(SUM(count_insert + count_update + count_delete), 0) FROM user_entity_change_count
        WHERE entity_name = ? AND id_user = ?""", Integer.class, ENTITY, user.getIdUser());
  }

  private void setOwner(Integer idUser) {
    jdbcTemplate.update("UPDATE imp_trans_platform SET created_by = ? WHERE id_trans_imp_platform = ?", idUser,
        idGroup);
    entityManagerFactory.getCache().evict(ImportTransactionPlatform.class, idGroup);
  }

  /**
   * @param type  DAY for the changes of a day, MAX for the number of templates
   * @param value the limit of the user of this class, null to remove it
   */
  private void setLimit(String type, Integer value) {
    int limitType = "MAX".equals(type) ? 0 : 1;
    jdbcTemplate.update("DELETE FROM entity_limit WHERE limit_type = ? AND entity_name = ? AND id_user = ?", limitType,
        ENTITY, user.getIdUser());
    if (value != null) {
      // The scope of the owner belongs to the key of the limit for the number and is empty for the one of the day
      jdbcTemplate.update("""
          INSERT INTO entity_limit (limit_type, entity_name, owner_scope, id_user, limit_value, created_by,
            last_modified_by, version)
          VALUES (?, ?, (SELECT MAX(l.owner_scope) FROM entity_limit l WHERE l.limit_type = ? AND l.entity_name = ?),
            ?, ?, 0, 0, 0)""", limitType, ENTITY, limitType, ENTITY, user.getIdUser(), value);
    }
    entityLimitCache.evictUser(user.getIdUser());
  }

  private void removeRequests() {
    jdbcTemplate.update("DELETE FROM propose_request WHERE entity = ? AND created_by = ?", ENTITY, user.getIdUser());
  }

  private void removeGroup() {
    jdbcTemplate.update("""
        DELETE t FROM imp_trans_template t JOIN imp_trans_platform p
          ON t.id_trans_imp_platform = p.id_trans_imp_platform WHERE p.name = ?""", GROUP);
    jdbcTemplate.update("DELETE FROM imp_trans_platform WHERE name = ?", GROUP);
  }
}
