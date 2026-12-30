package grafioschtrader.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.types.AccessTokenScope;
import grafiosch.types.Language;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.ImportTransactionHead;
import grafioschtrader.entities.ImportTransactionPlatform;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.platform.GenericTransactionImportCSV;
import grafioschtrader.repository.ImportTransactionPlatformJpaRepository;
import grafioschtrader.repository.ImportTransactionPosFailedJpaRepository;
import grafioschtrader.repository.ImportTransactionPosJpaRepository;
import grafioschtrader.repository.ImportTransactionTemplateJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.types.TemplateCategory;
import grafioschtrader.types.TemplateFormatType;
import grafioschtrader.types.TradingPlatformFeePlan;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import tools.jackson.databind.JsonNode;

/** Checking and saving templates for CSV over HTTP, compared with what the import makes of the same file. */
@TestInstance(Lifecycle.PER_CLASS)
@ExtendWith(OutputCaptureExtension.class)
class McpImportTemplateCsvTest extends McpToolTestBase {

  private static final String GROUP = "MCP template CSV test";
  private static final String CHECK = "check_import_template";
  private static final String CREATE = "create_import_template";

  private static final String TEMPLATE = """
      datetime=Datum
      order=Auftrag
      transType=Art
      isin=ISIN
      units=Anzahl
      quotation=Preis
      tc1=Kosten
      ta=Betrag
      cac=Währung
      [END]
      templateId=1
      delimiterField=;
      dateFormat=dd.MM.yyyy
      transType=ACCUMULATE|Kauf
      transType=DEPOSIT|Einzahlung
      transType=WITHDRAWAL|Auszahlung
      overRuleSeparators=All<'|.>
      ignoreLineByFieldValue=ta||-
      templatePurpose=Export
      """;

  /**
   * The same order number on two days, orders that are empty or of zeros, a transfer, a line to leave out, one with a
   * wrong number, one with an unknown kind of booking, one without date and amount, and an empty line.
   */
  private static final String FILE = """
      Datum;Auftrag;Art;ISIN;Anzahl;Preis;Kosten;Betrag;Währung;Saldo
      15.03.2024;77;Kauf;CH9999999996;10;5.00;1.00;-51.00;CHF;1
      15.03.2024;;Kauf;CH9999999996;1;5.00;;-5.00;CHF;1
      15.03.2024;77;Kauf;CH9999999996;5;8.00;;-40.00;CHF;1
      15.03.2024;;Kauf;CH9999999996;2;5.00;;-10.00;CHF;1
      15.03.2024;000;Kauf;CH9999999996;3;5.00;;-15.00;CHF;1
      15.03.2024;000;Kauf;CH9999999996;4;5.00;;-21.00;CHF;1
      16.03.2024;77;Kauf;CH9999999996;6;5.00;;-30.00;CHF;1
      16.03.2024;;Kauf;CH9999999996;6;5.00;;-;CHF;1
      16.03.2024;;Kauf;CH9999999996;x6;5.00;;-30.00;CHF;1
      16.03.2024;88;Auszahlung;;;;;-100.00;CHF;1
      16.03.2024;88;Einzahlung;;;;;110.00;USD;1

      16.03.2024;;Titeleingang;CH9999999996;6;5.00;;-30.00;CHF;1
      ;;;CH9999999996;;;;;;1
      """;

  @Autowired
  private ImportTransactionPlatformJpaRepository platforms;
  @Autowired
  private ImportTransactionTemplateJpaRepository templates;
  @Autowired
  private ImportTransactionPosJpaRepository positions;
  @Autowired
  private ImportTransactionPosFailedJpaRepository failedPositions;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private PlatformTransactionManager transactions;
  @PersistenceContext
  private EntityManager em;

  private McpTestSwitch.State previousState;
  private String token;
  private Integer idGroup;
  private Integer idTemplate;
  private Integer idOtherTemplate;
  private TradingPlatformPlan plan;

  McpImportTemplateCsvTest() {
    super("mcp-import-template-csv@test.local");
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
    jdbcTemplate.update("UPDATE imp_trans_platform SET created_by = ? WHERE id_trans_imp_platform = ?",
        user.getIdUser(), idGroup);
    entityManagerFactory.getCache().evict(ImportTransactionPlatform.class, idGroup);
    idTemplate = store(LocalDate.of(2020, 1, 1), TEMPLATE);
    idOtherTemplate = store(LocalDate.of(2021, 1, 1),
        TEMPLATE.replace("templateId=1", "templateId=2").replace("delimiterField=;", "delimiterField=,"));
    // The id is recognized in the last line as well
    store(LocalDate.of(2021, 6, 1), TEMPLATE.replace("templateId=1\n", "") + "templateId=7");
    // A faulty template of the group must not stop an import with another one
    store(LocalDate.of(2022, 1, 1), "nothing");
  }

  @AfterAll
  void tearDown() {
    McpTestSwitch.restore(jdbcTemplate, entityManagerFactory, previousState);
    removeGroup();
    removeUser();
    if (plan != null) {
      new TransactionTemplate(transactions)
          .executeWithoutResult(_ -> em.remove(em.find(TradingPlatformPlan.class, plan.getIdTradingPlatformPlan())));
    }
  }

  @Test
  @DisplayName("The check lists the positions the import creates from the same file")
  void sameAsImport() throws Exception {
    JsonNode check = check(FILE, Map.of("idImportTemplate", idTemplate));
    assertThat(check.at("/columns/1/field").asString()).isEqualTo("order");
    assertThat(check.at("/columns/9/header").asString()).isEqualTo("Saldo");
    assertThat(check.at("/columns/9/field").isNull()).isTrue();
    assertThat(check.get("missingColumns")).isEmpty();
    assertThat(check.get("ignoredLines").toString()).isEqualTo("[9]");
    assertThat(check.get("positions").valueStream().map(position -> position.get("lines").toString()).toList())
        .containsExactly("[2,4]", "[3]", "[5]", "[6]", "[7]", "[8]", "[10]", "[11]", "[12]", "[14]", "[15]");

    JsonNode joined = check.at("/positions/0/result");
    assertThat(joined.get("rows")).hasSize(2);
    assertThat(joined.get("calculatedAmount").asDouble()).isEqualTo(-91);
    assertThat(joined.get("amountStatus").asString()).isEqualTo("MATCHES");
    assertThat(codes(check.at("/positions/4/findings"))).containsExactly("AMOUNT_DIFFERENCE", "SECURITY_NOT_FOUND");
    assertThat(codes(check.at("/positions/6/findings"))).containsExactly("VALUE_NOT_READABLE");
    assertThat(check.at("/positions/6/findings/0/message").asString()).contains("units").contains("x6");
    assertThat(codes(check.at("/positions/9/findings"))).containsExactly("VALUE_NOT_READABLE");
    assertThat(codes(check.at("/positions/10/findings"))).containsExactly("LINE_INCOMPLETE");

    List<Map<String, Object>> imported = importFile();
    assertThat(imported).hasSize(check.get("positions").size());
    for (int i = 0; i < imported.size(); i++) {
      JsonNode position = check.get("positions").get(i);
      Map<String, Object> row = imported.get(i);
      assertThat(row.get("id_file_part")).isEqualTo(position.at("/lines/0").asInt());
      boolean failed = position.get("result").isNull();
      assertThat(row.get("transaction_type") == null).as("line %s", row.get("id_file_part")).isEqualTo(failed);
      if (!failed) {
        assertThat((Double) row.get("cashaccount_amount")).isEqualTo(
            position.at("/result/rows").valueStream().mapToDouble(values -> values.get("ta").asDouble()).sum());
      }
    }
    // The two sides of the transfer point to each other
    assertThat(imported.get(7).get("con_id_trans_pos")).isNotNull().isEqualTo(imported.get(8).get("id_trans_pos"));
    assertThat(imported.get(8).get("con_id_trans_pos")).isEqualTo(imported.get(7).get("id_trans_pos"));
  }

  @Test
  @DisplayName("The template with the other delimiter finds no column, a draft with a wrong header names it")
  void columnsThatDoNotFit() {
    JsonNode other = check(FILE, Map.of("idImportTemplate", idOtherTemplate));
    assertThat(other.get("columns")).hasSize(1);
    assertThat(names(other.get("missingColumns"))).contains("Datum", "Betrag");
    assertThat(other.get("positions")).isEmpty();

    JsonNode draft = check(FILE, Map.of("idImportTemplate", idTemplate, "draft",
        draft("2020-01-01", TEMPLATE.replace("tc1=Kosten", "tc1=Gebühr"))));
    assertThat(names(draft.get("missingColumns"))).containsExactly("Gebühr");
    assertThat(codes(draft.get("findings"))).containsExactly("COLUMN_MISSING");

    JsonNode twice = check(FILE.replace("Saldo", "Betrag"), Map.of("idImportTemplate", idTemplate));
    assertThat(codes(twice.get("findings"))).containsExactly("COLUMN_AMBIGUOUS");
  }

  @Test
  @DisplayName("Without a draft only a CSV template of the group with one text of at most 50 data lines is accepted")
  void wrongArguments() {
    assertRefused(Map.of("idImportTemplate", idTemplate, "documents", List.of(FILE, FILE)), "documents");
    String line = "\n15.03.2024;;Kauf;CH9999999996;1;5.00;;-5.00;CHF;1";
    String header = FILE.lines().findFirst().orElseThrow();
    assertRefused(Map.of("idImportTemplate", idTemplate, "documents", List.of(header + line.repeat(51))), "documents");
    assertThat(check(header + line.repeat(50) + "\n", Map.of("idImportTemplate", idTemplate)).get("positions"))
        .hasSize(50);
    Integer foreign = jdbcTemplate.queryForObject("""
        SELECT MIN(id_trans_imp_template) FROM imp_trans_template
        WHERE id_trans_imp_platform <> ?""", Integer.class, idGroup);
    assertRefused(Map.of("idImportTemplate", foreign), "idImportTemplate");
  }

  @Test
  @DisplayName("A template of a platform with a reader of its own is neither checked nor saved")
  void ownReader() {
    setImplementation("gt.platform.import.degiro");
    try {
      assertThat(codes(check(FILE, Map.of("idImportTemplate", idTemplate)).get("findings")))
          .containsExactly("OWN_CSV_IMPORT");
      assertThat(codes(createRefused("2024-01-01", TEMPLATE.replace("templateId=1", "templateId=9"))))
          .containsExactly("OWN_CSV_IMPORT");
      setImplementation("gt.platform.import.swissquote");
      assertThat(check(FILE, Map.of("idImportTemplate", idTemplate)).get("positions")).isNotEmpty();
    } finally {
      setImplementation(null);
    }
  }

  @Test
  @DisplayName("A draft is saved when its templateId is free, and what was saved can be checked")
  void saveDraft() {
    for (String used : List.of("templateId=1", "templateId=2", "templateId=7")) {
      assertThat(codes(createRefused("2024-01-01", TEMPLATE.replace("templateId=1", used)))).as(used)
          .containsExactly("CSV_ID_NOT_UNIQUE");
    }
    JsonNode created = tool(token, CREATE, Map.of("idTemplateGroup", idGroup, "reason", "test", "draft",
        draft("2024-01-01", TEMPLATE.replace("templateId=1", "templateId=3"))));
    assertThat(created.get("outcome").asString()).isEqualTo("CREATED");
    assertThat(check(FILE, Map.of("idImportTemplate", created.get("idImportTemplate").asInt())).get("positions"))
        .hasSize(11);
  }

  @Test
  @DisplayName("A value of the file does not get into the log")
  void nothingInTheLog(CapturedOutput output) {
    check(FILE.replace("x6", "GEHEIMMARKE").replace("Titeleingang", "GEHEIMMARKE"),
        Map.of("idImportTemplate", idTemplate));
    assertThat(output.getAll()).doesNotContain("GEHEIMMARKE");
  }

  /** Imports the file into an account of the user and returns the positions in the order of the file. */
  private List<Map<String, Object>> importFile() throws Exception {
    ImportTransactionHead head = new TransactionTemplate(transactions).execute(_ -> {
      var portfolio = new Portfolio(user.getIdTenant(), "MCP CSV", "CHF");
      em.persist(portfolio);
      var cashaccount = new Cashaccount("MCP CSV CHF", 0.0, "CHF", portfolio);
      cashaccount.setIdTenant(user.getIdTenant());
      cashaccount.setBorrowingRate(0.0);
      em.persist(cashaccount);
      portfolio.setSecuritycashaccountList(List.of(cashaccount));
      plan = new TradingPlatformPlan();
      plan.setTransactionFeePlan(TradingPlatformFeePlan.FP_FLAT);
      plan.setPlatformPlanNameByLanguage("MCP CSV", Language.GERMAN);
      plan.setPlatformPlanNameByLanguage("MCP CSV", Language.ENGLISH);
      em.persist(plan);
      var securityaccount = new Securityaccount("MCP CSV securities", portfolio);
      securityaccount.setIdTenant(user.getIdTenant());
      securityaccount.setTradingPlatformPlan(plan);
      em.persist(securityaccount);
      var created = new ImportTransactionHead(user.getIdTenant(), securityaccount, "MCP CSV", null);
      em.persist(created);
      return created;
    });
    var upload = new MockMultipartFile("file", "export.csv", "text/csv", FILE.getBytes(StandardCharsets.UTF_8));
    new GenericTransactionImportCSV(head, upload,
        templates.findByIdTransactionImportPlatformOrderByTemplatePurpose(idGroup)).importCSV(positions, securities,
            failedPositions, Locale.ENGLISH, idTemplate);
    return jdbcTemplate.queryForList("""
        SELECT id_trans_pos, id_file_part, transaction_type, cashaccount_amount, con_id_trans_pos FROM imp_trans_pos
        WHERE id_trans_head = ? ORDER BY id_file_part""", head.getIdTransactionHead());
  }

  private void setImplementation(String idImplementation) {
    jdbcTemplate.update("UPDATE imp_trans_platform SET id_csv_imp_impl = ? WHERE id_trans_imp_platform = ?",
        idImplementation, idGroup);
    entityManagerFactory.getCache().evict(ImportTransactionPlatform.class, idGroup);
  }

  private JsonNode createRefused(String validSince, String text) {
    return error(token, CREATE, Map.of("idTemplateGroup", idGroup, "reason", "test", "draft", draft(validSince, text)))
        .get("findings");
  }

  private void assertRefused(Map<String, Object> arguments, String parameter) {
    Map<String, Object> all = new HashMap<>(Map.of("idTemplateGroup", idGroup, "documents", List.of(FILE)));
    all.putAll(arguments);
    assertThat(error(token, CHECK, all).get("parameter").asString()).isEqualTo(parameter);
  }

  private JsonNode check(String file, Map<String, Object> arguments) {
    Map<String, Object> all = new HashMap<>(Map.of("idTemplateGroup", idGroup, "documents", List.of(file)));
    all.putAll(arguments);
    return tool(token, CHECK, all);
  }

  private static Map<String, Object> draft(String validSince, String text) {
    return Map.of("category", "CSV_BASE", "documentType", "CSV", "language", "de", "validSince", validSince,
        "templateText", text);
  }

  private static List<String> codes(JsonNode findings) {
    return findings.valueStream().map(finding -> finding.get("code").asString()).toList();
  }

  private Integer store(LocalDate validSince, String text) {
    var template = new ImportTransactionTemplate(TemplateCategory.CSV_BASE, TemplateFormatType.CSV, "de");
    template.setIdTransactionImportPlatform(idGroup);
    template.setValidSince(validSince);
    template.setTemplateAsTxt(text);
    template.setTemplatePurpose("Export");
    return templates.saveAndFlush(template).getId();
  }

  private void removeGroup() {
    jdbcTemplate.update("""
        DELETE t FROM imp_trans_template t JOIN imp_trans_platform p
          ON t.id_trans_imp_platform = p.id_trans_imp_platform WHERE p.name = ?""", GROUP);
    jdbcTemplate.update("DELETE FROM imp_trans_platform WHERE name = ?", GROUP);
  }
}
