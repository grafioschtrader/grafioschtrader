package grafioschtrader.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import grafiosch.types.AccessTokenScope;
import grafioschtrader.entities.ImportTransactionPlatform;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.repository.ImportTransactionPlatformJpaRepository;
import grafioschtrader.repository.ImportTransactionTemplateJpaRepository;
import grafioschtrader.types.TemplateCategory;
import grafioschtrader.types.TemplateFormatType;
import tools.jackson.databind.JsonNode;

/** Reading and checking import templates over HTTP with a group that exists only for this class. */
@TestInstance(Lifecycle.PER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class McpImportTemplateToolTest extends McpToolTestBase {

  private static final String GROUP = "MCP template test";
  private static final String LIST = "list_import_templates";
  private static final String GET = "get_import_template";
  private static final String CHECK = "check_import_template";

  private static final String TEMPLATE = """
      Datum {datetime|P|N}
      Art {transType|P|N}

      ISIN {isin|P|N}
      Anzahl Preis
      {units|PL|R} {quotation} {cin}
      Gebühr CHF {tc1|SL|N|O}
      Total {cac|P|SL} {ta|SL|N}
      [END]
      transType=ACCUMULATE|Kauf
      dateFormat=dd.MM.yyyy
      overRuleSeparators=All<'|.>
      templatePurpose=Kauf
      """;

  private static final String DOCUMENT = """
      [1|beleg.pdf]
      Datum 15.03.2024
      Art Kauf
      ISIN CH9999999996
      Anzahl Preis
      10 5.00 CHF
      Gebühr CHF 1.00
      Total CHF 51.02
      """;

  @Autowired
  private ImportTransactionPlatformJpaRepository platforms;
  @Autowired
  private ImportTransactionTemplateJpaRepository templates;

  private McpTestSwitch.State previousState;
  private String token;
  private Integer idGroup;
  private Integer idTemplate;

  McpImportTemplateToolTest() {
    super("mcp-import-template-tool@test.local");
  }

  @BeforeAll
  void setUp() {
    removeGroup();
    removeUser();
    user = createUser();
    token = personalToken(AccessTokenScope.READ);
    previousState = McpTestSwitch.current(jdbcTemplate);
    McpTestSwitch.open(jdbcTemplate, entityManagerFactory, "https://host.example/gt");
    var group = new ImportTransactionPlatform();
    group.setName(GROUP);
    idGroup = platforms.saveAndFlush(group).getId();
    // The user is not the owner, so changes would become requests
    jdbcTemplate.update("UPDATE imp_trans_platform SET created_by = 0 WHERE id_trans_imp_platform = ?", idGroup);
    entityManagerFactory.getCache().evict(ImportTransactionPlatform.class, idGroup);
    idTemplate = store(TemplateCategory.BUY_INSTRUMENT, LocalDate.of(2020, 1, 1), TEMPLATE);
  }

  @AfterAll
  void tearDown() {
    McpTestSwitch.restore(jdbcTemplate, entityManagerFactory, previousState);
    removeGroup();
    removeUser();
  }

  @Test
  @DisplayName("The group, its template and the text with the purpose are returned, and nobody saves directly here")
  void readTemplates() {
    JsonNode list = tool(token, LIST, Map.of("idTemplateGroup", idGroup));
    assertThat(list.at("/templateGroups/0/savesDirectly").asBoolean()).isFalse();
    assertThat(list.at("/templateGroups/0/templates/PDF").asInt()).isEqualTo(1);
    assertThat(list.at("/importTemplates/0/purpose").asString()).isEqualTo("Kauf");
    assertThat(list.toString()).doesNotContain("createdBy").doesNotContain("{isin");
    assertThat(tool(token, LIST, Map.of()).get("templateGroups").size()).isGreaterThan(1);

    JsonNode stored = tool(token, GET, Map.of("idImportTemplate", idTemplate));
    assertThat(stored.get("idTemplateGroup").asInt()).isEqualTo(idGroup);
    assertThat(stored.at("/draft/validSince").asString()).isEqualTo("2020-01-01");
    assertThat(stored.at("/draft/templateText").asString()).contains("templatePurpose=Kauf").contains("{isin|P|N}");
    // What was read can be checked as it is
    JsonNode check = check(
        Map.of("draft", JSON.convertValue(stored.get("draft"), Map.class), "idImportTemplate", idTemplate));
    assertThat(check.at("/documents/0/recognizedBy").asString()).isEqualTo("DRAFT");
    assertThat(check.at("/documents/0/draftResult").isNull()).isTrue();
  }

  @Test
  @DisplayName("There is a guide for PDF and one for CSV")
  void guide() {
    assertThat(tool(token, "get_import_template_guide", Map.of("documentType", "PDF")).get("guide").asString())
        .contains("check_import_template").contains("### 5.9 `calcRounding`");
    assertThat(tool(token, "get_import_template_guide", Map.of("documentType", "CSV")).get("guide").asString())
        .contains("check_import_template").contains("### 4.2 `delimiterField`");
    assertThat(error(token, "get_import_template_guide", Map.of("documentType", "XLS")).get("code").asString())
        .isEqualTo("INVALID_ARGUMENT");
  }

  @Test
  @DisplayName("Without a draft the stored template reads the values, with the difference to the printed amount")
  void storedTemplates() {
    JsonNode document = check(Map.of()).at("/documents/0");
    assertThat(document.get("recognizedBy").asString()).isEqualTo("STORED");
    assertThat(document.at("/candidates/0/idImportTemplate").asInt()).isEqualTo(idTemplate);
    JsonNode result = document.get("result");
    assertThat(result.get("transactionType").asString()).isEqualTo("ACCUMULATE");
    assertThat(result.at("/rows/0/units").asDouble()).isEqualTo(10);
    assertThat(result.at("/rows/0/ta").asDouble()).isEqualTo(51.02);
    assertThat(result.get("calculatedAmount").asDouble()).isEqualTo(-51.0);
    assertThat(result.get("difference").asDouble()).isEqualTo(0.02);
    assertThat(codes(document.get("findings"))).containsExactly("AMOUNT_DIFFERENCE", "SECURITY_NOT_FOUND");
  }

  @Test
  @DisplayName("A draft with a wrong anchor names the field and the line, and the stored template is still used")
  void draftThatDoesNotMatch() {
    JsonNode document = check(Map.of("draft", draft("2024-01-01", TEMPLATE.replace("ISIN {", "ISIN: {"))))
        .at("/documents/0");
    assertThat(document.get("recognizedBy").asString()).isEqualTo("STORED");
    assertThat(document.at("/stoppedAt/lastField").asString()).isEqualTo("transType");
    assertThat(document.at("/stoppedAt/nextField").asString()).isEqualTo("isin");
    assertThat(document.at("/stoppedAt/nextLine").asInt()).isEqualTo(4);
    assertThat(codes(document.get("findings"))).contains("NOT_RECOGNIZED");
  }

  @Test
  @DisplayName("The date decides between draft and stored template, and the loser shows its own values")
  void draftAgainstStoredTemplate() {
    String withoutFee = TEMPLATE.replace("{tc1|SL|N|O}", "1.00");
    JsonNode newer = check(Map.of("draft", draft("2024-01-01", withoutFee))).at("/documents/0");
    assertThat(newer.get("recognizedBy").asString()).isEqualTo("DRAFT");
    assertThat(newer.at("/result/difference").asDouble()).isEqualTo(1.02);
    assertThat(codes(newer.get("findings"))).contains("REPLACES_OTHER_TEMPLATE");

    JsonNode older = check(Map.of("draft", draft("2019-01-01", withoutFee))).at("/documents/0");
    assertThat(older.get("recognizedBy").asString()).isEqualTo("STORED");
    assertThat(older.at("/result/difference").asDouble()).isEqualTo(0.02);
    assertThat(older.at("/draftResult/difference").asDouble()).isEqualTo(1.02);
    assertThat(codes(older.get("findings"))).contains("OTHER_TEMPLATE_WINS");
  }

  @Test
  @DisplayName("A draft with errors is not matched, a used key is one of them")
  void draftWithErrors() {
    JsonNode check = check(Map.of("draft", draft("2020-01-01", TEMPLATE.replace("{ta|", "{total|"))));
    assertThat(codes(check.get("findings"))).containsExactlyInAnyOrder("UNKNOWN_FIELD", "REQUIRED_FIELD_MISSING",
        "KEY_NOT_UNIQUE");
    assertThat(check.at("/findings/0/line").asInt()).isEqualTo(8);
    assertThat(check.get("documents")).isEmpty();
  }

  @Test
  @DisplayName("A stored template that cannot be used is named and does not stop the others")
  void brokenStoredTemplate() {
    Integer broken = store(TemplateCategory.BUY_SELL_INSTRUMENT, LocalDate.of(2023, 1, 1),
        "Beleg\n[END]\ntransType=ACCUMULATE|Kauf\ndateFormat=dd.MM.yyyy\n");
    try {
      JsonNode document = check(Map.of()).at("/documents/0");
      assertThat(document.get("recognizedBy").asString()).isEqualTo("STORED");
      assertThat(codes(document.get("findings"))).contains("STORED_TEMPLATE_BROKEN");
    } finally {
      templates.deleteById(broken);
    }
  }

  @Test
  @DisplayName("Wrong arguments are refused with their name")
  void wrongArguments() {
    Map<String, Object> draft = new HashMap<>(draft("2024-01-01", TEMPLATE));
    draft.put("purpose", "x");
    assertRefused(Map.of("draft", draft), "purpose");
    draft.remove("purpose");
    draft.put("language", " ");
    assertRefused(Map.of("draft", draft), "language");
    draft.put("language", "de");
    draft.put("validSince", "15.03.2024");
    assertRefused(Map.of("draft", draft), "validSince");
    assertRefused(Map.of("idImportTemplate", idTemplate), "idImportTemplate");
    assertRefused(Map.of("idTemplateGroup", Integer.MAX_VALUE), "idTemplateGroup");
    assertRefused(Map.of("documents", List.of(DOCUMENT + DOCUMENT)), "documents[0]");
    assertRefused(Map.of("documents", List.of("x".repeat(20_001))), "documents[0]");
    assertRefused(Map.of("documents", List.of()), "documents");
    Integer foreign = jdbcTemplate.queryForObject(
        "SELECT MIN(id_trans_imp_template) FROM imp_trans_template WHERE id_trans_imp_platform <> ?", Integer.class,
        idGroup);
    assertRefused(Map.of("draft", draft("2024-01-01", TEMPLATE), "idImportTemplate", foreign), "idImportTemplate");
  }

  @Test
  @DisplayName("Five long documents fit into one call")
  void largestCall() {
    String longDocument = DOCUMENT + "x\n".repeat((20_000 - DOCUMENT.length()) / 2);
    JsonNode check = check(Map.of("documents", java.util.Collections.nCopies(5, longDocument)));
    assertThat(check.get("documents")).hasSize(5)
        .allSatisfy(document -> assertThat(document.get("recognizedBy").asString()).isEqualTo("STORED"));
  }

  @Test
  @DisplayName("The tool list describes the fields of the draft, all of them mandatory")
  void schemaOfTheDraft() {
    for (JsonNode tool : call(token, "tools/list", Map.of()).get("tools")) {
      if (CHECK.equals(tool.get("name").asString())) {
        assertThat(names(tool.at("/inputSchema/properties/draft/required"))).containsExactlyInAnyOrder("category",
            "documentType", "language", "validSince", "templateText");
        assertThat(names(tool.at("/inputSchema/required"))).containsExactlyInAnyOrder("idTemplateGroup", "documents");
        return;
      }
    }
    throw new AssertionError(CHECK + " is not offered");
  }

  @Test
  @DisplayName("Checks change no data and leave no text of a document or draft in the log")
  void nothingIsLeftBehind(CapturedOutput output) {
    List<Map<String, Object>> before = state();
    String marked = DOCUMENT + "Kunde GEHEIMMARKE\n";
    check(Map.of("documents", List.of(marked)));
    check(Map.of("documents", List.of(marked.replace("5.00 CHF", "5.00 GEHEIMMARKE"))));
    check(Map.of("documents", List.of(marked), "draft", draft("2024-01-01", TEMPLATE + "GEHEIMMARKE=x\n")));
    check(Map.of("documents", List.of(marked), "draft",
        draft("2024-01-01", TEMPLATE.replace("ISIN {isin|P", "(?:GEHEIMMARKE|ISIN) {isin|P"))));
    assertThat(state()).isEqualTo(before);
    assertThat(output.getAll()).doesNotContain("GEHEIMMARKE");
  }

  private List<Map<String, Object>> state() {
    return jdbcTemplate.queryForList("""
        SELECT (SELECT CONCAT(COUNT(*), '-', SUM(version), '-', MAX(last_modified_time)) FROM imp_trans_template) t,
          (SELECT COUNT(*) FROM propose_request) p, (SELECT COUNT(*) FROM imp_trans_pos) i""");
  }

  private void assertRefused(Map<String, Object> arguments, String parameter) {
    JsonNode error = error(token, CHECK, arguments(arguments));
    assertThat(error.get("code").asString()).isEqualTo("INVALID_ARGUMENT");
    assertThat(error.get("parameter").asString()).isEqualTo(parameter);
  }

  private JsonNode check(Map<String, Object> arguments) {
    return tool(token, CHECK, arguments(arguments));
  }

  private Map<String, Object> arguments(Map<String, Object> changed) {
    Map<String, Object> arguments = new HashMap<>(Map.of("idTemplateGroup", idGroup, "documents", List.of(DOCUMENT)));
    arguments.putAll(changed);
    return arguments;
  }

  private static Map<String, Object> draft(String validSince, String text) {
    return Map.of("category", "BUY_INSTRUMENT", "documentType", "PDF", "language", "de", "validSince", validSince,
        "templateText", text);
  }

  private static List<String> codes(JsonNode findings) {
    return findings.valueStream().map(finding -> finding.get("code").asString()).toList();
  }

  private Integer store(TemplateCategory category, LocalDate validSince, String text) {
    var template = new ImportTransactionTemplate(category, TemplateFormatType.PDF, "de");
    template.setIdTransactionImportPlatform(idGroup);
    template.setValidSince(validSince);
    template.setTemplateAsTxt(text);
    template.setTemplatePurpose("Kauf");
    return templates.saveAndFlush(template).getId();
  }

  private void removeGroup() {
    jdbcTemplate.update("""
        DELETE t FROM imp_trans_template t JOIN imp_trans_platform p
          ON t.id_trans_imp_platform = p.id_trans_imp_platform WHERE p.name = ?""", GROUP);
    jdbcTemplate.update("DELETE FROM imp_trans_platform WHERE name = ?", GROUP);
  }
}
