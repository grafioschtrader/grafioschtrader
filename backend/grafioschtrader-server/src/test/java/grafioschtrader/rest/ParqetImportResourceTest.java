package grafioschtrader.rest;

import static grafioschtrader.rest.RequestGTMappings.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.jdbc.core.JdbcTemplate;

import grafiosch.BaseConstants;
import grafiosch.entities.UserEntityChangeCount.UserEntityChangeCountId;
import grafiosch.repository.UserEntityChangeCountJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.dto.PpAnalysisResult;
import grafioschtrader.dto.PpImportJobStatus;
import grafioschtrader.dto.PpImportMapping;
import grafioschtrader.dto.PpImportMapping.DepotChoice;
import grafioschtrader.dto.PpImportMapping.Group;
import grafioschtrader.dto.PpImportMapping.Selection;
import grafioschtrader.dto.PpImportReport;
import grafioschtrader.rest.PpImportResourceTest.Booking;
import grafioschtrader.rest.PpImportResourceTest.Portfolio;
import grafioschtrader.types.PpFindingCode;
import grafioschtrader.types.PpImportJobState;
import grafioschtrader.types.TransactionType;
import tools.jackson.databind.json.JsonMapper;

/**
 * Imports {@code testdata/parqet/parqet-import.csv}, which is written for the securities and closes of the test
 * database. Requires the shared user, calendar and listings installed by the ordered resource suite. The close that
 * values the Canal+ delivery is added by the test when the database has none, because Canal+ prices come only from a
 * connector download.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Parqet portfolio import")
class ParqetImportResourceTest extends BaseIntegrationTest {
  private static final String USER = RestTestHelper.ALLEDIT;
  /** Listing delivered without value in the fixture, created by SecurityResourceTest. */
  private static final String DELIVERED_ISIN = "FR001400T0D6";
  private static final LocalDate DELIVERY_DAY = LocalDate.of(2025, 1, 9);
  /** Look-back of PpAnalysisService for the close that values a delivery. */
  private static final int DELIVERY_CLOSE_DAYS = 10;
  private static final String ZONE = "Europe/Zurich";
  private static final String NAME = "PQ Resource";
  private final JsonMapper json = JsonMapper.builder().build();
  @Autowired
  private UserJpaRepository users;
  @Autowired
  private UserEntityChangeCountJpaRepository counters;
  @Autowired
  private JdbcTemplate jdbc;
  @Value("${spring.datasource.username}")
  private String databaseUser;
  @Value("${spring.datasource.password}")
  private String databasePassword;

  private UserEntityChangeCountId requestKey;
  private int initialRequests;

  @BeforeAll
  void login() {
    RestTestHelper.inizializeUserTokens(restTestClient, jwtTokenHandler);
    requestKey = new UserEntityChangeCountId(users.findByNickname(USER).orElseThrow().getIdUser(),
        LocalDate.now(ZoneOffset.UTC), LimitKeyConfig.ENTITY_NAME_PP_IMPORT_REQUEST);
    initialRequests = counters.findById(requestKey).map(c -> c.getCountInsert()).orElse(0);
  }

  @AfterAll
  void restoreRequestAllowance() {
    // The browser tests use the same fixture account later in the ordered roundtrip.
    if (requestKey != null) {
      counters.findById(requestKey).ifPresent(row -> {
        row.setCountInsert(initialRequests);
        counters.save(row);
      });
    }
  }

  private MultipartBodyBuilder parts(byte[] bytes, PpImportMapping mapping, String verification) {
    var parts = new MultipartBodyBuilder();
    parts.part("file", bytes).filename("parqet-activities.csv").contentType(MediaType.TEXT_PLAIN);
    if (mapping != null)
      parts.part("mapping", mapping).contentType(MediaType.APPLICATION_JSON);
    if (verification != null)
      parts.part("verification", verification);
    return parts;
  }

  private PpAnalysisResult analyze(byte[] bytes) {
    return authenticatedClient(USER).post().uri(PPIMPORT_MAP + "/analyze").header(BaseConstants.TIME_ZONE_HEADER, ZONE)
        .contentType(MediaType.MULTIPART_FORM_DATA).body(parts(bytes, null, null).build()).exchange().expectStatus()
        .isOk().expectBody(PpAnalysisResult.class).returnResult().getResponseBody();
  }

  /**
   * Check or import through the background job endpoints, as the browser does: submit, submit again with the same
   * request id, which must return the same job and therefore cannot import twice, then poll until the job ends.
   */
  private PpImportReport submit(byte[] bytes, PpImportMapping mapping, String proof) throws InterruptedException {
    String requestId = UUID.randomUUID().toString();
    var accepted = post(bytes, mapping, proof, requestId);
    assertThat(accepted.dryRun()).isEqualTo(proof == null);
    assertThat(post(bytes, mapping, proof, requestId).id()).isEqualTo(accepted.id());
    authenticatedClient(RestTestHelper.LIMIT1).get().uri(PPIMPORT_MAP + "/jobs/" + accepted.id()).exchange()
        .expectStatus().isNotFound();
    PpImportJobStatus status = accepted;
    for (int i = 0; i < 600 && status.state() != PpImportJobState.DONE
        && status.state() != PpImportJobState.FAILED; i++) {
      Thread.sleep(100);
      status = authenticatedClient(USER).get().uri(PPIMPORT_MAP + "/jobs/" + accepted.id()).exchange().expectStatus()
          .isOk().expectBody(PpImportJobStatus.class).returnResult().getResponseBody();
    }
    assertThat(status.state()).as("%s", status.message()).isEqualTo(PpImportJobState.DONE);
    assertThat(status.total()).isPositive().isEqualTo(status.completed());
    var response = status.report();
    assertThat(response.success()).as("%s", response.findings()).isTrue();
    return response;
  }

  private PpImportJobStatus post(byte[] bytes, PpImportMapping mapping, String proof, String requestId) {
    var parts = parts(bytes, mapping, proof);
    parts.part("dryRun", String.valueOf(proof == null));
    parts.part("requestId", requestId);
    return authenticatedClient(USER).post().uri(PPIMPORT_MAP + "/jobs").header(BaseConstants.TIME_ZONE_HEADER, ZONE)
        .contentType(MediaType.MULTIPART_FORM_DATA).body(parts.build()).exchange().expectStatus()
        .isEqualTo(HttpStatus.ACCEPTED).expectBody(PpImportJobStatus.class).returnResult().getResponseBody();
  }

  /** The file without its last row, the purchase on 1 January. */
  private static byte[] withoutHoliday(byte[] bytes) {
    String text = new String(bytes, StandardCharsets.UTF_8).stripTrailing();
    assertThat(text.substring(text.lastIndexOf('\n') + 1)).startsWith("2025-01-01;Buy");
    return (text.substring(0, text.lastIndexOf('\n') + 1)).getBytes(StandardCharsets.UTF_8);
  }

  @Test
  @DisplayName("Analyse, check, import and verify positions, balances, funding and hold tables")
  void importFile() throws Exception {
    Integer addedClose = ensureDeliveryClose();
    try {
      importAndVerify();
    } finally {
      if (addedClose != null)
        remove(HISTORYQUOTE_MAP, addedClose);
    }
  }

  /**
   * A delivery without value is valued with GT's close of the booking day or of the ten days before.
   * SecurityResourceTest creates Canal+ and loads its history from a connector, which a roundtrip without network
   * access, or with a refusing provider, leaves empty. Then add one close the way a user would, so the result does not
   * depend on the provider.
   *
   * @return the id of the added close, null when the database already had one
   */
  private Integer ensureDeliveryClose() {
    int id = jdbc.queryForObject("SELECT id_securitycurrency FROM security WHERE isin = ? AND currency = 'GBP'",
        Integer.class, DELIVERED_ISIN);
    int closes = jdbc.queryForObject(
        "SELECT COUNT(*) FROM historyquote WHERE id_securitycurrency = ? AND date BETWEEN ? AND ?", Integer.class, id,
        DELIVERY_DAY.minusDays(DELIVERY_CLOSE_DAYS), DELIVERY_DAY);
    if (closes > 0)
      return null;
    var created = authenticatedClient(USER).post().uri(HISTORYQUOTE_MAP).contentType(MediaType.APPLICATION_JSON)
        .body(Map.of("idSecuritycurrency", id, "date", DELIVERY_DAY.toString(), "close", 2.0)).exchange().expectStatus()
        .is2xxSuccessful().expectBody(tools.jackson.databind.JsonNode.class).returnResult().getResponseBody();
    return created.get("idHistoryQuote").intValue();
  }

  private void importAndVerify() throws Exception {
    var original = new ClassPathResource("testdata/parqet/parqet-import.csv").getContentAsByteArray();
    assertThat(analyze(original).findings()).filteredOn(PpAnalysisResult.Finding::error)
        .extracting(PpAnalysisResult.Finding::code).contains(PpFindingCode.TRADING);
    var bytes = withoutHoliday(original);
    var before = portfolios();
    var result = analyze(bytes);
    assertThat(result.format()).isEqualTo("Parqet CSV");
    assertThat(result.findings()).filteredOn(PpAnalysisResult.Finding::error).isEmpty();
    assertThat(result.findings()).extracting(PpAnalysisResult.Finding::code).contains(PpFindingCode.PQ_TAX_CREDIT,
        PpFindingCode.PQ_DELIVERY_VALUE, PpFindingCode.FUNDING);
    assertThat(result.portfolios()).hasSize(1);
    assertThat(result.securities()).filteredOn(PpAnalysisResult.InstrumentMatch::currencyOpen)
        .extracting(PpAnalysisResult.InstrumentMatch::isin).containsExactlyInAnyOrder("AT0000743059", "FR001400T0D6");
    var mapping = mapping(result);
    var dry = submit(bytes, mapping, null);
    assertThat(dry.portfolioIds()).isEmpty();
    assertThat(portfolios()).containsExactlyInAnyOrderElementsOf(before);
    var expected = json.readTree(new ClassPathResource("testdata/parqet/expected-import.json").getContentAsByteArray());
    assertThat(dry.accounts()).extracting(PpAnalysisResult.AccountRow::name).containsExactlyInAnyOrder("Verrechnung",
        "DKB GBP");
    for (var account : dry.accounts()) {
      var values = expected.path("accounts").path(account.name());
      assertThat(values.isMissingNode()).as(account.name()).isFalse();
      assertThat(account.balance()).as(account.name()).isCloseTo(values.path("balance").doubleValue(), within(1e-7));
      assertThat(account.completion().fundingSum()).as(account.name()).isCloseTo(values.path("funding").doubleValue(),
          within(1e-7));
    }
    var saved = submit(bytes, mapping, dry.verification());
    try {
      var created = portfolios().stream().filter(p -> saved.portfolioIds().contains(p.idPortfolio())).toList();
      assertThat(created).singleElement().satisfies(p -> assertThat(p.name()).isEqualTo(NAME));
      check(created.getFirst(), expected);
      PpReferenceChecks.verifyHoldTables(jdbc, users.findByNickname(USER).orElseThrow().getIdTenant(), databaseUser,
          databasePassword);
    } finally {
      for (var portfolio : portfolios()) {
        if (!saved.portfolioIds().contains(portfolio.idPortfolio()))
          continue;
        bookings(portfolio.idPortfolio()).forEach(b -> remove(TRANSACTION_MAP, b.idTransaction()));
        portfolio.cashaccountList().forEach(a -> remove(CASHACCOUNT_MAP, a.idSecuritycashAccount()));
        portfolio.securityaccountList().forEach(a -> remove(SECURITYACCOUNT_MAP, a.idSecuritycashAccount()));
        remove(PORTFOLIO_MAP, portfolio.idPortfolio());
      }
    }
  }

  /** One group under a fixed name, the first plan for every depot and the proposed listings. */
  private static PpImportMapping mapping(PpAnalysisResult result) {
    var proposal = result.portfolios().getFirst();
    var groups = List
        .of(new Group(proposal.accounts().stream().map(PpAnalysisResult.AccountRow::uuid).sorted().toList(), NAME,
            proposal.currency(), null, null));
    var plan = Integer.valueOf(result.options().plans().getFirst().key);
    var depots = proposal.accounts().stream().filter(PpAnalysisResult.AccountRow::depot)
        .map(a -> new DepotChoice(a.uuid(), plan, null, List.of())).toList();
    var choices = result.securities().stream()
        .map(i -> new Selection(i.uuid(), i.candidates().stream().filter(PpAnalysisResult.Candidate::proposed)
            .findFirst().orElseThrow().idSecuritycurrency(), i.split().proposal(), null))
        .toList();
    return new PpImportMapping(groups, depots, choices);
  }

  private void check(Portfolio p, tools.jackson.databind.JsonNode expected) {
    var all = bookings(p.idPortfolio());
    assertThat(all.stream().mapToDouble(Booking::cashaccountAmount).sum()).isCloseTo(681.32, within(1e-7));
    Map<String, Double> units = new HashMap<>();
    for (var depot : p.securityaccountList()) {
      jdbc.query("""
          SELECT s.isin,t.transaction_type,t.units FROM transaction t JOIN security s USING(id_securitycurrency)
          WHERE t.id_security_account=?
          """, rs -> {
        var type = TransactionType.getTransactionTypeByValue(rs.getByte(2));
        if (type == TransactionType.ACCUMULATE || type == TransactionType.REDUCE)
          units.merge(rs.getString(1), rs.getDouble(3) * (type == TransactionType.ACCUMULATE ? 1 : -1), Double::sum);
      }, depot.idSecuritycashAccount());
    }
    assertThat(units).hasSize(expected.path("units").size());
    units.forEach((isin, qty) -> assertThat(qty).as(isin).isEqualTo(expected.path("units").path(isin).doubleValue()));
    assertThat(p.cashaccountList()).hasSize(expected.path("accounts").size());
  }

  private List<Portfolio> portfolios() {
    return Arrays.asList(authenticatedClient(USER).get().uri(PORTFOLIO_MAP + "/tenant").exchange().expectStatus().isOk()
        .expectBody(Portfolio[].class).returnResult().getResponseBody());
  }

  private List<Booking> bookings(int id) {
    var rows = authenticatedClient(USER).get().uri(TRANSACTION_MAP + "/portfolio/" + id).exchange().expectStatus()
        .isOk().expectBody(Booking[].class).returnResult().getResponseBody();
    return Arrays.stream(rows).sorted(Comparator.comparingInt(Booking::idTransaction).reversed()).toList();
  }

  private void remove(String resource, int id) {
    authenticatedClient(USER).delete().uri(resource + "/" + id).exchange().expectStatus().is2xxSuccessful();
  }
}
