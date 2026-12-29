package grafioschtrader.rest;

import static grafioschtrader.rest.RequestGTMappings.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer.OrderAnnotation;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.jdbc.core.JdbcTemplate;

import grafiosch.types.Language;
import grafioschtrader.entities.ImportTransactionPlatform;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.types.TradingPlatformFeePlan;
import grafioschtrader.types.TransactionType;
import tools.jackson.databind.JsonNode;

/**
 * Imports the invented account statement {@code testdata/degiro/account_import_de.csv} and books it. The balances
 * printed in the file are the independent check of the result. Requires the shared users, platforms, securities,
 * exchange rates and calendars installed by the ordered resource suite. Removes everything it creates.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(OrderAnnotation.class)
@DisplayName("DEGIRO account statement import")
class DegiroAccountImportResourceTest extends BaseIntegrationTest {

  private static final String USER = RestTestHelper.ALLEDIT;
  private static final String NAME = "DEGIRO Resource";
  private static final String TEMPLATE = "csv_base-CSV-20170101-de.tmpl";
  private static final String APPLE = "US0378331005";
  private static final String CISCO = "US17275R1023";
  private static final String HEADER = """
      Datum,Uhrze,Valutadatum,Produkt,ISIN,Beschreibung,FX,Änderung,,Saldo,,Order-ID
      """;
  private static final String EXCHANGE = """
      12-01-2021,07:18,12-01-2021,,,Währungswechsel (Einbuchung),1.1000,USD,11.00,USD,11.00,
      12-01-2021,07:18,12-01-2021,,,Währungswechsel (Ausbuchung),,CHF,-10.00,CHF,-10.00,
      """;
  /** imp_trans_pos.quotation has eight decimal places. */
  private static final double QUOTATION_PRECISION = 1e-8;
  private static final int LIMIT_PER_HEAD = 2000;
  private static final int MAX_LINES = 20_000;

  @Autowired
  private JdbcTemplate jdbc;

  private final Map<String, Integer> cashaccounts = new HashMap<>();
  private int idPortfolio;
  private int idSecurityaccount;
  private int idPlan;
  private int idTemplate;
  /** Whether the template is new; a template that existed before is kept. */
  private boolean templateCreated;

  /** Row of an import position. */
  private record Position(int id, Byte type, String isin, Double units, Double quotation, Integer idTransaction,
      Integer idTransactionMaybe, String error, boolean ready) {
  }

  @BeforeAll
  void createAccounts() throws IOException {
    RestTestHelper.inizializeUserTokens(restTestClient, jwtTokenHandler);
    removeLeftovers();
    ImportTransactionPlatform platform = List
        .of(authenticatedClient(USER).get().uri(IMPORTTRANSACTION_PLATFORM_MAP).exchange().expectStatus().isOk()
            .expectBody(ImportTransactionPlatform[].class).returnResult().getResponseBody())
        .stream().filter(p -> "DEGIRO".equals(p.getName())).findFirst().orElseThrow();
    var plan = new TradingPlatformPlan();
    plan.setTransactionFeePlan(TradingPlatformFeePlan.getTradingPlatformFeePlan((byte) 0));
    plan.setImportTransactionPlatform(platform);
    plan.setPlatformPlanNameByLanguage(NAME, Language.GERMAN);
    plan.setPlatformPlanNameByLanguage(NAME, Language.ENGLISH);
    TradingPlatformPlan createdPlan = authenticatedClient(USER).post().uri(TRADINGPLATFORMPLAND_MAP).body(plan)
        .exchange().expectStatus().isOk().expectBody(TradingPlatformPlan.class).returnResult().getResponseBody();
    idPlan = createdPlan.getIdTradingPlatformPlan();

    idPortfolio = create(PORTFOLIO_MAP, Map.of("name", NAME, "currency", "CHF")).path("idPortfolio").intValue();
    var portfolio = Map.of("idPortfolio", idPortfolio, "name", NAME, "currency", "CHF");
    idSecurityaccount = create(SECURITYACCOUNT_MAP,
        Map.of("name", NAME, "portfolio", portfolio, "tradingPlatformPlan", createdPlan, "tradingPeriods", List.of()))
        .path("idSecuritycashAccount").intValue();
    for (String currency : List.of("CHF", "USD", "GBP")) {
      cashaccounts.put(currency,
          create(CASHACCOUNT_MAP, Map.of("name", "DG " + currency, "currency", currency, "portfolio", portfolio))
              .path("idSecuritycashAccount").intValue());
    }

    JsonNode uploaded = authenticatedClient(USER).post()
        .uri(IMPORTTRANSACTIONTEMPLATE_MAP + "/uploadtemplatefiles/" + platform.getIdTransactionImportPlatform())
        .contentType(MediaType.MULTIPART_FORM_DATA).body(file(TEMPLATE, resource(TEMPLATE)).build()).exchange()
        .expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
    templateCreated = uploaded.path("successNew").intValue() == 1;
    assertThat(templateCreated || uploaded.path("successUpdated").intValue() == 1).as("%s", uploaded).isTrue();
    idTemplate = jdbc.queryForObject(
        "SELECT MAX(id_trans_imp_template) FROM imp_trans_template WHERE id_trans_imp_platform = ?", Integer.class,
        platform.getIdTransactionImportPlatform());
  }

  @AfterAll
  void removeEverything() {
    removeLeftovers();
    if (templateCreated) {
      remove(IMPORTTRANSACTIONTEMPLATE_MAP, idTemplate);
    }
  }

  /** Removes what this test created, also after an aborted run. */
  private void removeLeftovers() {
    for (Integer id : jdbc.queryForList("SELECT id_portfolio FROM portfolio WHERE name = ?", Integer.class, NAME)) {
      jdbc.queryForList("""
          SELECT t.id_transaction FROM transaction t JOIN securitycashaccount a
          ON a.id_securitycash_account = t.id_cash_account WHERE a.id_portfolio = ?
          ORDER BY t.transaction_time DESC, t.id_transaction DESC""", Integer.class, id).forEach(idTransaction -> {
        // The other side of a transfer is removed together with the first one
        if (count("SELECT COUNT(*) FROM transaction WHERE id_transaction = ?", idTransaction) > 0) {
          remove(TRANSACTION_MAP, idTransaction);
        }
      });
      jdbc.queryForList("""
          SELECT h.id_trans_head FROM imp_trans_head h JOIN securitycashaccount a USING (id_securitycash_account)
          WHERE a.id_portfolio = ?""", Integer.class, id).forEach(this::removeImport);
      jdbc.queryForList("""
          SELECT c.id_securitycash_account FROM cashaccount c JOIN securitycashaccount a USING (id_securitycash_account)
          WHERE a.id_portfolio = ?""", Integer.class, id).forEach(account -> remove(CASHACCOUNT_MAP, account));
      jdbc.queryForList("SELECT id_securitycash_account FROM securitycashaccount WHERE id_portfolio = ?", Integer.class,
          id).forEach(account -> remove(SECURITYACCOUNT_MAP, account));
      remove(PORTFOLIO_MAP, id);
    }
    jdbc.queryForList("""
        SELECT p.id_trading_platform_plan FROM trading_platform_plan p
        JOIN multilinguestrings m ON m.id_string = p.platform_plan_name_nls WHERE m.text = ? AND m.language = 'en'""",
        Integer.class, NAME).forEach(id -> remove(TRADINGPLATFORMPLAND_MAP, id));
  }

  private void removeImport(int head) {
    List<Integer> positions = jdbc.queryForList("SELECT id_trans_pos FROM imp_trans_pos WHERE id_trans_head = ?",
        Integer.class, head);
    if (!positions.isEmpty()) {
      authenticatedClient(USER).post().uri(IMPORTTRANSACTIONPOS_MAP + "/deletes").body(positions).exchange()
          .expectStatus().is2xxSuccessful();
    }
    remove(IMPORTTRANSACTIONHEAD_MAP, head);
  }

  @Test
  @Order(1)
  @DisplayName("Booked in several steps, every account ends with the balance printed in the file")
  void importAndBook() throws IOException {
    int head = createHead("Account 1");
    upload(head, resource("account_import_de.csv"), 204);
    List<Position> all = load(head);
    assertThat(all).hasSize(15);
    assertThat(of(all, TransactionType.DIVIDEND)).hasSize(2)
        .allSatisfy(p -> assertThat(p.ready()).as("Purchases are still open").isFalse());

    // The purchase of 5 Apple shares stays open, so the entitlement to the dividend is unknown
    Position second = of(all, TransactionType.ACCUMULATE).stream()
        .filter(p -> APPLE.equals(p.isin()) && p.units() == 5.0).findFirst().orElseThrow();
    Position sale = of(all, TransactionType.REDUCE).getFirst();
    book(all.stream().filter(p -> p.ready() && p.id() != second.id() && p.id() != sale.id()).toList());

    all = load(head);
    // The dividend that covers this exchange is not booked yet. The other bookings must not suffer from it.
    List<Position> refused = all.stream().filter(p -> p.error() != null).toList();
    assertThat(refused).extracting(p -> TransactionType.getTransactionTypeByValue(p.type()))
        .containsExactlyInAnyOrder(TransactionType.WITHDRAWAL, TransactionType.DEPOSIT);
    assertThat(refused).allSatisfy(p -> assertThat(p.idTransaction()).isNull());
    assertThat(all.stream().filter(p -> p.idTransaction() != null)).as("%s", all).hasSize(9);

    Position cisco = dividend(all, CISCO);
    assertThat(cisco.ready()).isTrue();
    assertThat(cisco.units()).isEqualTo(20.0);
    assertThat(cisco.quotation()).isCloseTo(9.20 / 20, within(QUOTATION_PRECISION));
    assertThat(dividend(all, APPLE).ready()).isFalse();

    book(List.of(second));
    all = load(head);
    assertThat(dividend(all, APPLE).units()).isEqualTo(15.0);
    assertThat(dividend(all, APPLE).quotation()).isCloseTo(3.08 / 15, within(QUOTATION_PRECISION));

    book(all.stream().filter(p -> p.idTransaction() == null).toList());
    all = load(head);
    assertThat(all).as("%s", all).allSatisfy(p -> {
      assertThat(p.idTransaction()).isNotNull();
      assertThat(p.error()).isNull();
    });
    assertBalances();
    assertThat(jdbc.queryForObject("SELECT cashaccount_amount FROM transaction WHERE id_transaction = ?", Double.class,
        dividend(all, CISCO).idTransaction())).as("Credited in GBP for a security traded in USD").isEqualTo(7.82);
  }

  /** The balance of each currency in its topmost line, compared with GT's own running balance. */
  private void assertBalances() throws IOException {
    Map<String, Double> printed = new HashMap<>();
    resource("account_import_de.csv").lines().skip(1).map(line -> line.split(",", -1))
        .forEach(f -> printed.putIfAbsent(f[9], Double.valueOf(f[10].replace("'", ""))));
    assertThat(printed.keySet()).isEqualTo(cashaccounts.keySet());
    printed.forEach((currency, balance) -> {
      assertThat(jdbc.queryForObject("SELECT SUM(cashaccount_amount) FROM transaction WHERE id_cash_account = ?",
          Double.class, cashaccounts.get(currency))).as(currency).isCloseTo(balance, within(1e-7));
      assertThat(jdbc.queryForObject("""
          SELECT balance FROM hold_cashaccount_balance WHERE id_securitycash_account = ? AND to_hold_date IS NULL""",
          Double.class, cashaccounts.get(currency))).as("running " + currency).isCloseTo(balance, within(1e-7));
    });
  }

  @Test
  @Order(2)
  @DisplayName("A second upload marks everything as possible duplicate on the first load")
  void secondUploadReportsDuplicates() throws IOException {
    int head = createHead("Account 2");
    upload(head, resource("account_import_de.csv"), 204);
    assertThat(load(head)).hasSize(15)
        .allSatisfy(p -> assertThat(p.idTransactionMaybe()).as("%s", p).isNotNull().isPositive());
  }

  @Test
  @Order(3)
  @DisplayName("A dividend whose transactions were deleted waits for its purchase again and gets its original tax back")
  void deletedTransactionsResetTheDividend() {
    int head = jdbc.queryForObject("SELECT id_trans_head FROM imp_trans_head WHERE name = 'Account 1'", Integer.class);
    List<Position> all = load(head);
    Position purchase = of(all, TransactionType.ACCUMULATE).stream().filter(p -> CISCO.equals(p.isin())).findFirst()
        .orElseThrow();
    assertThat(taxOf(dividend(all, CISCO))).as("Booked in the currency of the security").isGreaterThan(1.38);
    remove(TRANSACTION_MAP, dividend(all, CISCO).idTransaction());
    remove(TRANSACTION_MAP, purchase.idTransaction());

    Position reset = dividend(load(head), CISCO);
    assertThat(reset.idTransaction()).isNull();
    assertThat(reset.units()).isNull();
    assertThat(reset.quotation()).isNull();
    assertThat(reset.ready()).isFalse();
    assertThat(taxOf(reset)).isEqualTo(1.38);
  }

  private double taxOf(Position position) {
    return jdbc.queryForObject("SELECT tax_cost FROM imp_trans_pos WHERE id_trans_pos = ?", Double.class,
        position.id());
  }

  @Test
  @Order(4)
  @DisplayName("Too many lines or positions are an ordinary error, nothing is stored")
  void limits() {
    int breaches = breaches();
    int head = createHead("Limits");
    upload(head, HEADER + "\n".repeat(MAX_LINES), 400);
    upload(head, HEADER + deposits(LIMIT_PER_HEAD + 1), 400);
    assertThat(positions(head)).isZero();

    upload(head, HEADER + EXCHANGE, 204);
    assertThat(positions(head)).isEqualTo(2);
    assertThat(count("""
        SELECT COUNT(*) FROM imp_trans_pos a JOIN imp_trans_pos b ON b.id_trans_pos = a.con_id_trans_pos
        WHERE a.id_trans_head = ? AND b.con_id_trans_pos = a.id_trans_pos""", head)).isEqualTo(2);
    fillUpTo(head, LIMIT_PER_HEAD - 2);
    int counted = countedToday();
    upload(head, HEADER + EXCHANGE, 204);
    assertThat(positions(head)).isEqualTo(LIMIT_PER_HEAD);
    assertThat(countedToday()).isEqualTo(counted + 2);

    jdbc.update("DELETE FROM imp_trans_pos WHERE id_trans_head = ? AND con_id_trans_pos IS NULL LIMIT 1", head);
    upload(head, HEADER + EXCHANGE, 400);
    assertThat(positions(head)).isEqualTo(LIMIT_PER_HEAD - 1);
    assertThat(countedToday()).isEqualTo(counted + 2);
    assertThat(breaches()).isEqualTo(breaches);
  }

  private static String deposits(int number) {
    var text = new StringBuilder();
    for (int i = number; i > 0; i--) {
      text.append("04-01-2021,08:00,04-01-2021,,,Einzahlung,,CHF,1.00,CHF,").append(i).append(".00,\n");
    }
    return text.toString();
  }

  /** Copies a position without its counterpart until the import has the wanted size. */
  private void fillUpTo(int head, int size) {
    jdbc.update("""
        INSERT INTO imp_trans_pos (id_tenant, id_trans_head, file_name_original, transaction_type, transaction_time)
        SELECT p.id_tenant, p.id_trans_head, p.file_name_original, p.transaction_type, p.transaction_time
        FROM (SELECT * FROM imp_trans_pos WHERE id_trans_head = ? LIMIT 1) p JOIN seq_1_to_2000 s ON s.seq <= ?""",
        head, size - positions(head));
    assertThat(positions(head)).isEqualTo(size);
  }

  private int breaches() {
    return count("SELECT security_breach_count FROM user WHERE nickname = ?", USER);
  }

  private int countedToday() {
    return count("""
        SELECT COALESCE(SUM(c.count_insert), 0) FROM user_entity_change_count c JOIN user u USING (id_user)
        WHERE u.nickname = ? AND c.entity_name = 'ImportTransactionPos'""", USER);
  }

  private int positions(int head) {
    return count("SELECT COUNT(*) FROM imp_trans_pos WHERE id_trans_head = ?", head);
  }

  private int count(String sql, Object argument) {
    return jdbc.queryForObject(sql, Integer.class, argument);
  }

  private static List<Position> of(List<Position> positions, TransactionType type) {
    return positions.stream().filter(p -> p.type() != null && p.type() == type.getValue()).toList();
  }

  private static Position dividend(List<Position> positions, String isin) {
    return of(positions, TransactionType.DIVIDEND).stream().filter(p -> isin.equals(p.isin())).findFirst()
        .orElseThrow();
  }

  private int createHead(String name) {
    return create(IMPORTTRANSACTIONHEAD_MAP,
        Map.of("name", name, "securityaccount", Map.of("idSecuritycashAccount", idSecurityaccount, "name", NAME)))
        .path("idTransactionHead").intValue();
  }

  private void upload(int head, String text, int status) {
    MultipartBodyBuilder parts = file("Account.csv", text);
    parts.part("idTransactionImportTemplate", String.valueOf(idTemplate));
    authenticatedClient(USER).post().uri(IMPORTTRANSACTIONHEAD_MAP + "/" + head + "/uploadtransaction")
        .contentType(MediaType.MULTIPART_FORM_DATA).body(parts.build()).exchange().expectStatus().isEqualTo(status);
  }

  /** Loads the import the way the table does, which also determines the units of the dividends. */
  private List<Position> load(int head) {
    authenticatedClient(USER).get().uri(IMPORTTRANSACTIONPOS_MAP + "/importtransactionhead/" + head).exchange()
        .expectStatus().isOk();
    return jdbc.query("SELECT * FROM imp_trans_pos WHERE id_trans_head = ? ORDER BY id_trans_pos",
        (rs, _) -> new Position(rs.getInt("id_trans_pos"), rs.getObject("transaction_type", Byte.class),
            rs.getString("isin"), rs.getObject("units", Double.class), rs.getObject("quotation", Double.class),
            rs.getObject("id_transaction", Integer.class), rs.getObject("id_transaction_maybe", Integer.class),
            rs.getString("transaction_error"), rs.getBoolean("ready_for_transaction")),
        head);
  }

  private void book(List<Position> positions) {
    authenticatedClient(USER).post().uri(IMPORTTRANSACTIONPOS_MAP + "/createtransaction")
        .body(positions.stream().map(Position::id).toList()).exchange().expectStatus().isOk();
  }

  private JsonNode create(String resource, Map<String, ?> body) {
    return authenticatedClient(USER).post().uri(resource).body(body).exchange().expectStatus().isOk()
        .expectBody(JsonNode.class).returnResult().getResponseBody();
  }

  private void remove(String resource, int id) {
    authenticatedClient(USER).delete().uri(resource + "/" + id).exchange().expectStatus().is2xxSuccessful();
  }

  private static MultipartBodyBuilder file(String name, String text) {
    var parts = new MultipartBodyBuilder();
    parts.part("file", text.getBytes(StandardCharsets.UTF_8)).filename(name).contentType(MediaType.TEXT_PLAIN);
    return parts;
  }

  private static String resource(String name) throws IOException {
    return new ClassPathResource("testdata/degiro/" + name).getContentAsString(StandardCharsets.UTF_8);
  }
}
