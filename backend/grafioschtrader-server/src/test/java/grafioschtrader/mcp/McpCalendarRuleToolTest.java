package grafioschtrader.mcp;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.springframework.beans.factory.annotation.Autowired;

import grafiosch.entities.Role;
import grafiosch.limit.EntityLimitCache;
import grafiosch.types.AccessTokenScope;
import grafioschtrader.entities.TradingCalendarRuleSet;
import tools.jackson.databind.JsonNode;

/** Reading, checking and saving trading calendar rule sets over HTTP. */
@TestInstance(Lifecycle.PER_CLASS)
class McpCalendarRuleToolTest extends McpToolTestBase {

  private static final String LIST = "list_trading_calendar_rule_sets";
  private static final String GET = "get_trading_calendar_rule_set";
  private static final String CHECK = "check_trading_calendar_rule_set";
  private static final String CREATE = "create_trading_calendar_rule_set";
  private static final String UPDATE = "update_trading_calendar_rule_set";
  private static final String ID = "idTradingCalendarRuleSet";
  private static final String ENTITY = TradingCalendarRuleSet.class.getSimpleName();
  /** Every rule set of this class has a name that starts like this. */
  private static final String NAME = "MCP calendar test ";

  /** Closes 17 March 2027, a Wednesday. */
  private static final String SPRING = "rules:\n  - {name: Spring, type: FIXED, month: 3, day: 17}\n";
  /** Closes 9 June 2027 as well, also a Wednesday. */
  private static final String SPRING_AND_SUMMER = SPRING + "  - {name: Summer, type: FIXED, month: 6, day: 9}\n";
  private static final List<String> SPRING_DAY = List.of("2027-03-17");
  private static final List<String> BOTH_DAYS = List.of("2027-03-17", "2027-06-09");

  @Autowired
  private EntityLimitCache entityLimitCache;

  private McpTestSwitch.State previousState;
  private String token;

  McpCalendarRuleToolTest() {
    super("mcp-calendar-rule@test.local");
  }

  @BeforeAll
  void setUp() {
    removeRuleSets();
    removeUser();
    user = createUser();
    token = personalToken(AccessTokenScope.WRITE_EXTERNAL);
    previousState = McpTestSwitch.current(jdbcTemplate);
    McpTestSwitch.open(jdbcTemplate, entityManagerFactory, "https://host.example/gt");
  }

  @AfterAll
  void tearDown() {
    McpTestSwitch.restore(jdbcTemplate, entityManagerFactory, previousState);
    removeRuleSets();
    removeUser();
  }

  @BeforeEach
  void withoutRuleSets() {
    removeRuleSets();
    changeRole(Role.ROLE_USER);
  }

  @Test
  @DisplayName("The list finds a set and its exchange by the MIC and shows which years lack announced holidays")
  void listAndGet() {
    JsonNode shenzhen = tool(token, LIST, Map.of("mic", " xshe "));
    assertThat(shenzhen.get("ruleSets")).hasSize(1);
    assertThat(shenzhen.at("/ruleSets/0/savesDirectly").asBoolean()).isFalse();
    assertThat(shenzhen.at("/ruleSets/0/coveredThrough").asInt()).isEqualTo(2027);
    assertThat(shenzhen.at("/knownMic/countryCode").asString()).isEqualTo("CN");
    assertThat(shenzhen.at("/stockexchange/calendarSource").asString()).isEqualTo("RULE_SET");

    JsonNode stored = tool(token, GET, Map.of(ID, shenzhen.at("/ruleSets/0/" + ID).asInt()));
    assertThat(stored.at("/draft/mic").asString()).isEqualTo("XSHE");
    assertThat(stored.get("parents")).hasSize(1);
    assertThat(stored.at("/parents/0/ruleYaml").asString()).contains("SseSchedule2027");

    JsonNode indonesia = tool(token, LIST, Map.of("mic", "XIDX")).at("/ruleSets/0/enumeratedClosures");
    assertThat(indonesia.get("2027").asInt()).isEqualTo(16);
    assertThat(indonesia.get("2028").asInt()).isEqualTo(4);

    JsonNode all = tool(token, LIST, Map.of());
    assertThat(all.get("ruleSets")).hasSizeGreaterThan(70);
    assertThat(all.has("knownMic")).isFalse();
    assertThat(tool(token, LIST, Map.of("mic", "????")).get("ruleSets")).isEmpty();
    assertThat(tool(token, "get_trading_calendar_rule_guide", Map.of()).get("guide").asString())
        .contains("EASTER_RELATIVE");
  }

  @Test
  @DisplayName("A checked draft is created once, a MIC can be added later but not changed")
  void createAndUpdate() {
    Map<String, Object> draft = draft("A", null, SPRING);
    JsonNode check = check(draft, null, SPRING_DAY);
    assertThat(check.get("savable").asBoolean()).as(check.toString()).isTrue();
    JsonNode created = create(draft, SPRING_DAY, check);
    assertThat(created.get("outcome").asString()).isEqualTo("CREATED");
    int id = created.get(ID).asInt();
    assertThat(jdbcTemplate.queryForObject(
        "SELECT created_by FROM trading_calendar_rule_set WHERE id_trading_calendar_rule_set = ?", Integer.class, id))
            .isEqualTo(user.getIdUser());
    assertThat(create(draft, SPRING_DAY, check).get("outcome").asString()).isEqualTo("UNCHANGED_STORED");
    assertThat(changes()).isEqualTo(1);

    Map<String, Object> changed = draft("A", null, SPRING_AND_SUMMER);
    changed.put("mic", "zzz1");
    check = check(changed, id, BOTH_DAYS);
    assertThat(check.at("/changes/0/added").toString()).contains("2027-06-09", "2028-06-09");
    assertThat(check.get("findings").valueStream().map(finding -> finding.get("code").asString()))
        .contains("MIC_UNKNOWN", "CHANGED_WITHOUT_SOURCE");
    JsonNode updated = update(id, changed, BOTH_DAYS, check);
    assertThat(updated.get("outcome").asString()).isEqualTo("UPDATED");
    assertThat(updated.at("/nextSteps/0").asString()).contains("rebuilt");
    assertThat(tasks(id)).isEqualTo(1);
    assertThat(tool(token, GET, Map.of(ID, id)).at("/draft/mic").asString()).isEqualTo("ZZZ1");

    for (String mic : new String[] { "ZZZ2", null }) {
      changed.put("mic", mic);
      JsonNode error = error(token, CHECK, checkArguments(changed, id, BOTH_DAYS));
      assertThat(error.get("code").asString()).isEqualTo("INVALID_ARGUMENT");
      assertThat(error.get("parameter").asString()).isEqualTo("mic");
    }
  }

  @Test
  @DisplayName("A draft with a difference or without a published year is refused with the findings")
  void notSavable() {
    Map<String, Object> draft = draft("A", null, SPRING);
    JsonNode check = check(draft, null, SPRING_DAY);
    for (List<String> days : List.of(BOTH_DAYS, List.<String>of())) {
      JsonNode error = error(token, CREATE, saveArguments(draft, days, check));
      assertThat(error.get("code").asString()).isEqualTo("INVALID_ARGUMENT");
      assertThat(error.at("/findings").toString()).contains("PUBLISHED_DIFFERENCE");
    }
    Map<String, Object> without = saveArguments(draft, SPRING_DAY, check);
    without.put("publishedYears", List.of());
    assertThat(error(token, CREATE, without).at("/findings").toString()).contains("NO_YEAR_COMPARED",
        "can enter it in GT");
    assertThat(ruleSets()).isZero();
  }

  @Test
  @DisplayName("A parent changed after the check makes the agreement outdated")
  void outdatedCheck() {
    int idParent = create("P", null, SPRING, SPRING_DAY);
    Map<String, Object> child = draft("C", idParent, null);
    JsonNode check = check(child, null, SPRING_DAY);
    // The change concerns years that are not published, so the draft still agrees with its source
    Map<String, Object> changedParent = draft("P", null,
        SPRING + "  - {name: Later, type: FIXED, month: 6, day: 9, validFrom: 2028}\n");
    update(idParent, changedParent, SPRING_DAY, check(changedParent, idParent, SPRING_DAY));

    JsonNode error = error(token, CREATE, saveArguments(child, SPRING_DAY, check));
    assertThat(error.get("code").asString()).isEqualTo("DOMAIN_ERROR");
    assertThat(error.get("message").asString()).contains("changed since the check");
    assertThat(create(child, SPRING_DAY, check(child, null, SPRING_DAY)).get("outcome").asString())
        .isEqualTo("CREATED");
  }

  @Test
  @DisplayName("For a set of somebody else one request is saved, and the set stays as it is")
  void foreignRuleSet() {
    int id = create("A", null, SPRING, SPRING_DAY);
    setOwner(id, 0);
    int before = changes();
    Map<String, Object> changed = draft("A", null, SPRING_AND_SUMMER);
    JsonNode check = check(changed, id, BOTH_DAYS);
    assertThat(update(id, changed, BOTH_DAYS, check).get("outcome").asString()).isEqualTo("PROPOSED_CHANGE");
    assertThat(update(id, changed, BOTH_DAYS, check).get("outcome").asString()).isEqualTo("UNCHANGED_REQUESTED");
    assertThat(tool(token, GET, Map.of(ID, id)).at("/draft/ruleYaml").asString()).doesNotContain("Summer");
    assertThat(jdbcTemplate.queryForList("SELECT note_request FROM propose_request WHERE entity = ? AND created_by = ?",
        String.class, ENTITY, user.getIdUser())).containsExactly("Summer holiday is missing");
    assertThat(changes() - before).isEqualTo(1);
    assertThat(tasks(id)).isZero();

    changeRole(Role.ROLE_ADMIN);
    assertThat(update(id, changed, BOTH_DAYS, check).get("outcome").asString()).isEqualTo("UPDATED");
  }

  @Test
  @DisplayName("The limits are those of the dialog, and what changes nothing needs no budget")
  void limits() {
    Map<String, Object> first = draft("A", null, SPRING);
    JsonNode check = check(first, null, SPRING_DAY);
    create(first, SPRING_DAY, check);
    Map<String, Object> second = draft("B", null, SPRING);
    Map<String, Object> arguments = saveArguments(second, SPRING_DAY, check(second, null, SPRING_DAY));
    try {
      setLimit(0, 1);
      assertThat(error(token, CREATE, arguments).get("message").asString()).contains("as many trading calendar rule");
      setLimit(0, null);
      setLimit(1, 1);
      assertThat(error(token, CREATE, arguments).get("message").asString()).contains("daily limit");
      assertThat(create(first, SPRING_DAY, check).get("outcome").asString()).isEqualTo("UNCHANGED_STORED");
    } finally {
      setLimit(0, null);
      setLimit(1, null);
    }
    assertThat(ruleSets()).isEqualTo(1);
  }

  @Test
  @DisplayName("Weaker tokens and a read-only tenant can check but not save")
  void missingPermission() {
    Map<String, Object> draft = draft("A", null, SPRING);
    JsonNode check = tool(personalToken(AccessTokenScope.READ), CHECK, checkArguments(draft, null, SPRING_DAY));
    for (AccessTokenScope scope : List.of(AccessTokenScope.READ, AccessTokenScope.WRITE)) {
      mcpRequest(personalToken(scope), "tools/call",
          Map.of("name", CREATE, "arguments", saveArguments(draft, SPRING_DAY, check))).exchange().expectStatus()
              .isForbidden();
    }
    changeReadOnly(true);
    try {
      assertThat(error(token, CREATE, saveArguments(draft, SPRING_DAY, check)).get("message").asString())
          .contains("read-only");
    } finally {
      changeReadOnly(false);
    }
    assertThat(ruleSets()).isZero();
  }

  @Test
  @DisplayName("A wrong value is refused with its position")
  void wrongArguments() {
    Map<String, Object> draft = draft("A", null, SPRING);
    assertRefused(draft, "publishedYears[0].closures[0]",
        Map.of("year", 2027, "sourceUrl", "https://e.example", "closures", List.of("2027-02-30")));
    assertRefused(draft, "publishedYears[0].closures",
        Map.of("year", 2027, "sourceUrl", "https://e.example", "closures", List.of("2026-03-17")));
    assertRefused(draft, "publishedYears[0].sourceUrl",
        Map.of("year", 2027, "sourceUrl", "ftp://e.example", "closures", SPRING_DAY));
    assertRefused(draft, "publishedYears[0].holidays",
        Map.of("year", 2027, "sourceUrl", "https://e.example", "closures", SPRING_DAY, "holidays", SPRING_DAY));
    assertThat(error(token, CHECK, Map.of()).get("parameter").asString()).isEqualTo("draft");
    assertThat(error(token, GET, Map.of(ID, -1)).get("parameter").asString()).isEqualTo(ID);
  }

  @Test
  @DisplayName("Two sets that are made to extend each other at the same time do not become a cycle")
  void simultaneousParents() throws Exception {
    int idA = create("A", null, SPRING, SPRING_DAY);
    int idB = create("B", null, SPRING, SPRING_DAY);
    Map<String, Object> changedA = draft("A", idB, SPRING);
    Map<String, Object> changedB = draft("B", idA, SPRING);
    JsonNode checkA = check(changedA, idA, SPRING_DAY);
    JsonNode checkB = check(changedB, idB, SPRING_DAY);
    List<JsonNode> results = atTheSameTime(updateArguments(idA, changedA, SPRING_DAY, checkA),
        updateArguments(idB, changedB, SPRING_DAY, checkB), UPDATE);
    assertThat(results.stream().filter(result -> !result.get("isError").asBoolean())).as(results.toString()).hasSize(1);
    assertThat(results.toString()).contains("INHERITANCE_CYCLE");
    assertThat(jdbcTemplate.queryForObject("""
        SELECT COUNT(*) FROM trading_calendar_rule_set WHERE name LIKE ? AND id_extends_rule_set IS NOT NULL""",
        Integer.class, NAME + "%")).isEqualTo(1);
  }

  @Test
  @DisplayName("Two different sets with the same name at the same time leave one and explain the other")
  void simultaneousNames() throws Exception {
    Map<String, Object> first = draft("A", null, SPRING);
    Map<String, Object> second = draft("A", null, SPRING_AND_SUMMER);
    List<JsonNode> results = atTheSameTime(saveArguments(first, SPRING_DAY, check(first, null, SPRING_DAY)),
        saveArguments(second, BOTH_DAYS, check(second, null, BOTH_DAYS)), CREATE);
    assertThat(results.stream().filter(result -> !result.get("isError").asBoolean())).as(results.toString()).hasSize(1);
    assertThat(results.toString()).contains("already exists").doesNotContain("INTERNAL");
    assertThat(ruleSets()).isEqualTo(1);
    assertThat(changes()).isEqualTo(1);
  }

  private List<JsonNode> atTheSameTime(Map<String, Object> first, Map<String, Object> second, String tool)
      throws Exception {
    var start = new CyclicBarrier(2);
    try (var executor = Executors.newFixedThreadPool(2)) {
      List<Future<JsonNode>> calls = List.of(first, second).stream().map(arguments -> executor.submit(() -> {
        start.await();
        return call(token, "tools/call", Map.of("name", tool, "arguments", arguments));
      })).toList();
      return List.of(calls.get(0).get(), calls.get(1).get());
    }
  }

  private void assertRefused(Map<String, Object> draft, String parameter, Map<String, Object> publishedYear) {
    JsonNode error = error(token, CHECK, Map.of("draft", draft, "publishedYears", List.of(publishedYear)));
    assertThat(error.get("code").asString()).isEqualTo("INVALID_ARGUMENT");
    assertThat(error.get("parameter").asString()).isEqualTo(parameter);
  }

  private int create(String name, Integer idExtends, String ruleYaml, List<String> days) {
    Map<String, Object> draft = draft(name, idExtends, ruleYaml);
    return create(draft, days, check(draft, null, days)).get(ID).asInt();
  }

  private JsonNode create(Map<String, Object> draft, List<String> days, JsonNode check) {
    return tool(token, CREATE, saveArguments(draft, days, check));
  }

  private JsonNode update(int id, Map<String, Object> draft, List<String> days, JsonNode check) {
    return tool(token, UPDATE, updateArguments(id, draft, days, check));
  }

  private JsonNode check(Map<String, Object> draft, Integer id, List<String> days) {
    return tool(token, CHECK, checkArguments(draft, id, days));
  }

  private static Map<String, Object> checkArguments(Map<String, Object> draft, Integer id, List<String> days) {
    Map<String, Object> arguments = new HashMap<>(Map.of("draft", draft, "publishedYears",
        List.of(Map.of("year", 2027, "sourceUrl", "https://www.exchange.example/holidays", "closures", days))));
    if (id != null) {
      arguments.put(ID, id);
    }
    return arguments;
  }

  private static Map<String, Object> saveArguments(Map<String, Object> draft, List<String> days, JsonNode check) {
    Map<String, Object> arguments = checkArguments(draft, null, days);
    arguments.put("checkHash", check.get("checkHash").asString());
    return arguments;
  }

  private static Map<String, Object> updateArguments(int id, Map<String, Object> draft, List<String> days,
      JsonNode check) {
    Map<String, Object> arguments = saveArguments(draft, days, check);
    arguments.put(ID, id);
    arguments.put("reason", "Summer holiday is missing");
    return arguments;
  }

  private static Map<String, Object> draft(String name, Integer idExtends, String ruleYaml) {
    Map<String, Object> draft = new HashMap<>();
    draft.put("name", NAME + name);
    draft.put("idExtendsRuleSet", idExtends);
    draft.put("ruleYaml", ruleYaml);
    return draft;
  }

  /**
   * @param limitType 0 for the number of rule sets, 1 for the changes of a day
   * @param value     the limit of the user of this class, null to remove it
   */
  private void setLimit(int limitType, Integer value) {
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

  private void setOwner(int id, int idUser) {
    jdbcTemplate.update("UPDATE trading_calendar_rule_set SET created_by = ? WHERE id_trading_calendar_rule_set = ?",
        idUser, id);
    entityManagerFactory.getCache().evict(TradingCalendarRuleSet.class, id);
  }

  private int ruleSets() {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM trading_calendar_rule_set WHERE name LIKE ?",
        Integer.class, NAME + "%");
  }

  /** Tasks for the rule set, whatever became of them: the worker may already have taken one. */
  private int tasks(int id) {
    return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM task_data_change WHERE entity = ? AND id_entity = ?",
        Integer.class, ENTITY, id);
  }

  /** What counts for the daily limit. */
  private int changes() {
    return jdbcTemplate.queryForObject("""
        SELECT COALESCE(SUM(count_insert + count_update + count_delete), 0) FROM user_entity_change_count
        WHERE entity_name = ? AND id_user = ?""", Integer.class, ENTITY, user.getIdUser());
  }

  /** Removes what this class or a failed earlier run created. */
  private void removeRuleSets() {
    List<Integer> ids = jdbcTemplate.queryForList(
        "SELECT id_trading_calendar_rule_set FROM trading_calendar_rule_set WHERE name LIKE ?", Integer.class,
        NAME + "%");
    for (Integer id : ids) {
      jdbcTemplate.update("DELETE FROM task_data_change WHERE entity = ? AND id_entity = ?", ENTITY, id);
      jdbcTemplate.update("""
          UPDATE trading_calendar_rule_set SET id_extends_rule_set = NULL WHERE id_trading_calendar_rule_set = ?""",
          id);
    }
    for (Integer id : ids) {
      // The entity and the fields of a request are deleted with it
      jdbcTemplate.update("""
          DELETE r FROM propose_request r JOIN propose_change_entity e ON e.id_propose_request = r.id_propose_request
          WHERE r.entity = ? AND e.id_entity = ?""", ENTITY, id);
      jdbcTemplate.update("DELETE FROM trading_calendar_rule_set WHERE id_trading_calendar_rule_set = ?", id);
      entityManagerFactory.getCache().evict(TradingCalendarRuleSet.class, id);
    }
    if (user != null) {
      jdbcTemplate.update("DELETE FROM user_entity_change_count WHERE id_user = ?", user.getIdUser());
    }
  }
}
