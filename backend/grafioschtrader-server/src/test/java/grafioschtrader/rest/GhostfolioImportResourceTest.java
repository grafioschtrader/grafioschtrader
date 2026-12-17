package grafioschtrader.rest;

import static grafioschtrader.rest.RequestGTMappings.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.jdbc.core.JdbcTemplate;

import grafiosch.BaseConstants;
import grafiosch.entities.UserEntityChangeCount.UserEntityChangeCountId;
import grafiosch.repository.UserEntityChangeCountJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.dto.PpAnalysisResult;
import grafioschtrader.dto.PpImportMapping;
import grafioschtrader.dto.PpImportMapping.DepotChoice;
import grafioschtrader.dto.PpImportMapping.Group;
import grafioschtrader.dto.PpImportMapping.Selection;
import grafioschtrader.dto.PpImportReport;
import grafioschtrader.rest.PpImportResourceTest.Booking;
import grafioschtrader.rest.PpImportResourceTest.Portfolio;
import grafioschtrader.types.PpRowStatus;
import grafioschtrader.types.TransactionType;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/** Requires the shared user, calendar and listings installed by the ordered resource suite. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("Ghostfolio portfolio import")
class GhostfolioImportResourceTest extends BaseIntegrationTest {
  private static final String USER = RestTestHelper.ALLEDIT;
  private static final String ZONE = "Europe/Zurich";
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
    initialRequests = requests();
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

  private int requests() {
    return counters.findById(requestKey).map(c -> c.getCountInsert()).orElse(0);
  }

  private MultipartBodyBuilder parts(byte[] bytes, PpImportMapping mapping, String verification) {
    var parts = new MultipartBodyBuilder();
    parts.part("file", bytes).filename("activities.json").contentType(MediaType.APPLICATION_JSON);
    if (mapping != null)
      parts.part("mapping", mapping).contentType(MediaType.APPLICATION_JSON);
    if (verification != null)
      parts.part("verification", verification);
    return parts;
  }

  private PpImportReport submit(byte[] bytes, PpImportMapping mapping, String proof) {
    var response = authenticatedClient(USER).post().uri(PPIMPORT_MAP + (proof == null ? "/dryrun" : "/import"))
        .header(BaseConstants.TIME_ZONE_HEADER, ZONE).contentType(MediaType.MULTIPART_FORM_DATA)
        .body(parts(bytes, mapping, proof).build()).exchange().expectStatus().isOk().expectBody(PpImportReport.class)
        .returnResult().getResponseBody();
    assertThat(response.success()).as("%s", response.findings()).isTrue();
    return response;
  }

  @Test
  @DisplayName("An exclusion is not allowed for a PP file")
  void ppExclusion() {
    var parts = new MultipartBodyBuilder();
    parts.part("file", new ClassPathResource("testdata/portfolioperformance/security-test.portfolio"));
    parts
        .part("mapping", new PpImportMapping(List.of(), List.of(), List.of(new Selection("s", null, null, null, true))))
        .contentType(MediaType.APPLICATION_JSON);
    authenticatedClient(USER).post().uri(PPIMPORT_MAP + "/analyze").contentType(MediaType.MULTIPART_FORM_DATA)
        .body(parts.build()).exchange().expectStatus().isBadRequest();
  }

  @Test
  @DisplayName("Reconcile balances, bind the zone, omit excluded trades and verify committed positions")
  void reconcile() throws Exception {
    var source = json
        .readTree(new ClassPathResource("testdata/ghostfolio/ghostfolio-basic.json").getContentAsByteArray());
    var rows = (ArrayNode) source.path("activities");
    assertThat(rows.get(rows.size() - 1).path("id").asString()).isEqualTo("holiday");
    rows.remove(rows.size() - 1);
    var bytes = json.writeValueAsBytes(source);
    var before = portfolios();
    var result = authenticatedClient(USER).post().uri(PPIMPORT_MAP + "/analyze")
        .header(BaseConstants.TIME_ZONE_HEADER, ZONE).contentType(MediaType.MULTIPART_FORM_DATA)
        .body(parts(bytes, null, null).build()).exchange().expectStatus().isOk().expectBody(PpAnalysisResult.class)
        .returnResult().getResponseBody();
    assertThat(result.findings()).filteredOn(PpAnalysisResult.Finding::error).isEmpty();
    var groups = result.portfolios().stream()
        .map(p -> new Group(p.accounts().stream().map(PpAnalysisResult.AccountRow::uuid).sorted().toList(),
            "GF " + p.accounts().getFirst().uuid(), p.currency(), null, null))
        .toList();
    var plan = Integer.valueOf(result.options().plans().getFirst().key);
    var depots = result.portfolios().stream().flatMap(p -> p.accounts().stream())
        .filter(PpAnalysisResult.AccountRow::depot).map(a -> new DepotChoice(a.uuid(), plan, a.reference(), List.of()))
        .toList();
    var choices = result.securities().stream()
        .map(i -> new Selection(i.uuid(), i.candidates().stream().filter(PpAnalysisResult.Candidate::proposed)
            .findFirst().orElseThrow().idSecuritycurrency(), i.split().proposal(), null))
        .toList();
    var mapping = new PpImportMapping(groups, depots, choices);
    var excluded = new PpImportMapping(groups, depots, choices.stream()
        .map(c -> c.uuid().equals("YAHOO:CAN.L") ? new Selection(c.uuid(), null, null, null, true) : c).toList());
    var reduced = submit(bytes, excluded, null);
    assertThat(reduced.rows()).filteredOn(row -> row.status() == PpRowStatus.EXCLUDED)
        .extracting(PpImportReport.Row::uuid).containsExactly("pence");
    assertThat(reduced.accounts()).filteredOn(a -> a.uuid().equals("u")).singleElement()
        .satisfies(a -> assertThat(a.completion().fundingSum()).isEqualTo(41));
    var dry = submit(bytes, mapping, null);
    assertThat(dry.portfolioIds()).isEmpty();
    authenticatedClient(USER).post().uri(PPIMPORT_MAP + "/import")
        .header(BaseConstants.TIME_ZONE_HEADER, "America/New_York").contentType(MediaType.MULTIPART_FORM_DATA)
        .body(parts(bytes, mapping, dry.verification()).build()).exchange().expectStatus().isBadRequest();
    assertThat(portfolios()).containsExactlyInAnyOrderElementsOf(before);
    var saved = submit(bytes, mapping, submit(bytes, mapping, null).verification());
    try {
      var created = portfolios().stream().filter(p -> saved.portfolioIds().contains(p.idPortfolio())).toList();
      assertThat(created).hasSize(3);
      for (var portfolio : created)
        check(portfolio);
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

  private void check(Portfolio p) throws Exception {
    var expected = json
        .readTree(new ClassPathResource("testdata/ghostfolio/expected-basic.json").getContentAsByteArray())
        .path(p.name().substring(3));
    assertThat(bookings(p.idPortfolio()).stream().mapToDouble(Booking::cashaccountAmount).sum())
        .isCloseTo(expected.path("balance").doubleValue(), org.assertj.core.api.Assertions.within(1e-7));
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
    units.forEach((isin, qty) -> assertThat(qty).isEqualTo(expected.path("units").path(isin).doubleValue()));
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
