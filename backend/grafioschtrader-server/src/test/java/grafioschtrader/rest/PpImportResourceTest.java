package grafioschtrader.rest;

import static grafioschtrader.rest.RequestGTMappings.*;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationContext;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import grafiosch.entities.UserEntityChangeCount.UserEntityChangeCountId;
import grafiosch.exceptions.LimitEntityTransactionException;
import grafiosch.repository.UserEntityChangeCountJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.dto.PpAnalysisResult;
import grafioschtrader.dto.PpImportMapping;
import grafioschtrader.dto.PpImportMapping.DepotChoice;
import grafioschtrader.dto.PpImportMapping.Group;
import grafioschtrader.dto.PpImportMapping.Selection;
import grafioschtrader.dto.PpImportReport;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.ppimport.PpPriceFixture;
import grafioschtrader.ppimport.PpRequestBudget;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.TaskTypeExtended;
import jakarta.persistence.EntityManager;

/** Runs after calendar setup. Only the portfolios returned by this test's imports are removed. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@DisplayName("PP import resource")
class PpImportResourceTest extends BaseIntegrationTest {
  private static final String CASH = "00000000-0000-0000-0000-000000000001";
  private static final String DEPOT = "00000000-0000-0000-0000-000000000002";
  private static final String USER = RestTestHelper.ALLEDIT;

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Account(int idSecuritycashAccount) {
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Portfolio(int idPortfolio, String name, List<Account> cashaccountList, List<Account> securityaccountList) {
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Booking(int idTransaction, double cashaccountAmount) {
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Plan(String key) {
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Options(List<Plan> plans) {
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Finding(boolean error, String code, String source) {
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Candidate(int idSecuritycurrency, boolean proposed) {
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Instrument(String uuid, String name, String isin, String ticker, List<Candidate> candidates) {
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Analysis(Options options, List<Finding> findings, List<Instrument> securities) {
  }

  @JsonIgnoreProperties(ignoreUnknown = true)
  record Capacity(int actual) {
  }

  @Autowired
  private UserJpaRepository users;
  @Autowired
  private UserEntityChangeCountJpaRepository counters;

  private static final List<LocalDate> WEEKENDS = List.of(LocalDate.of(2020, 1, 25), LocalDate.of(2020, 11, 21),
      LocalDate.of(2022, 10, 1));

  @Autowired
  private ApplicationContext context;
  @Autowired
  private JdbcTemplate jdbc;
  @Value("${spring.datasource.username}")
  private String databaseUser;
  @Value("${spring.datasource.password}")
  private String databasePassword;

  @Test
  @Transactional
  @DisplayName("The default daily budget admits five requests and rejects the sixth without incrementing")
  void defaultDailyBudget(@Autowired PpRequestBudget budget, @Autowired EntityManager em) {
    var user = users.findByNickname(RestTestHelper.USER).orElseThrow();
    var key = new UserEntityChangeCountId(user.getIdUser(), LocalDate.now(ZoneOffset.UTC),
        LimitKeyConfig.ENTITY_NAME_PP_IMPORT_REQUEST);
    for (int i = 0; i < 5; i++) {
      budget.reserve(user);
    }
    org.junit.jupiter.api.Assertions.assertThrows(LimitEntityTransactionException.class, () -> budget.reserve(user));
    em.clear();
    assertThat(counters.findById(key).orElseThrow().getCountInsert()).isEqualTo(5);
  }

  @Test
  @Transactional
  @DisplayName("Two missing manual closes consume one security edit and preserve the existing quote")
  void manualPrices(@Autowired HistoryquoteJpaRepository quotes, @Autowired EntityManager em) throws Exception {
    var user = users.findByNickname(USER).orElseThrow();
    try (var market = new PpReferenceMarket(context, resource("reference/reference.portfolio"))) {
      var security = market.manualStock(user.getIdTenant());
      var id = security.getId();
      var day = LocalDate.of(2024, 1, 8);

      quotes.saveAndFlush(new Historyquote(id, HistoryquoteCreateType.MANUAL_IMPORTED, day.plusDays(2), 99d));
      var before = counters.getCudTransactionCount(user.getIdUser(), "Security");
      PpPriceFixture.importPrices(context, user, security, day);
      em.flush();
      em.clear();
      assertThat(quotes.findByIdSecuritycurrencyAndDateBetweenOrderByDate(id, day, day.plusDays(2)))
          .extracting(Historyquote::getClose).containsExactly(100d, 110d, 99d);
      assertThat(counters.getCudTransactionCount(user.getIdUser(), "Security")).isEqualTo(before + 1);
    }
  }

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

  private Analysis analyze(MultipartBodyBuilder parts) {
    return authenticatedClient(USER).post().uri(PPIMPORT_MAP + "/analyze").contentType(MediaType.MULTIPART_FORM_DATA)
        .body(parts.build()).exchange().expectStatus().isOk().expectBody(Analysis.class).returnResult()
        .getResponseBody();
  }

  @Test
  @DisplayName("Rejects invalid booking dates before creating portfolios")
  void rejectsInvalidBookingDatesBeforeCreatingPortfolios() {
    var initial = portfolios();
    assertThat(analyze(file("reference/invalid-early")).findings()).filteredOn(Finding::error).extracting(Finding::code)
        .contains("early");
    assertThat(analyze(file("reference/invalid-holiday")).findings()).filteredOn(Finding::error)
        .extracting(Finding::code).contains("trading");
    assertThat(portfolios()).containsExactlyInAnyOrderElementsOf(initial);
  }

  @Test
  @DisplayName("Sample requires explicit bitcoin mapping and reports weekend bookings")
  void sampleRequiresExplicitBitcoinMappingAndReportsWeekendBookings() {
    var initial = portfolios();
    var result = analyze(file("pp/kommer.binary"));
    var bitcoin = result.securities().stream().filter(s -> s.name().equals("Bitcoin")).findFirst().orElseThrow();
    assertThat(bitcoin.isin()).isNullOrEmpty();
    assertThat(bitcoin.ticker()).isEqualTo("BTC");
    assertThat(bitcoin.candidates()).noneMatch(Candidate::proposed);
    var formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
        .withLocale(users.findByNickname(USER).orElseThrow().createAndGetJavaLocale());
    var dates = result.findings().stream().filter(f -> f.error() && "trading".equals(f.code())).map(Finding::source)
        .toList();
    for (var day : WEEKENDS) {
      assertThat(dates.stream().filter(s -> s.startsWith(formatter.format(day) + " ")))
          .as("Rejected bookings on %s", day).hasSize(day.equals(WEEKENDS.getFirst()) ? 2 : 1);
    }
    assertThat(portfolios()).containsExactlyInAnyOrderElementsOf(initial);
  }

  @Test
  @DisplayName("Rollback and repeated import")
  void rollbackAndRepeatedImport() {
    var initial = portfolios();
    int before = requests();
    var preview = analyze(file());
    int plan = Integer.parseInt(preview.options().plans().getFirst().key());
    var selections = preview.securities().stream().flatMap(s -> s.candidates().stream().filter(Candidate::proposed)
        .map(c -> new Selection(s.uuid(), c.idSecuritycurrency(), null, null))).toList();
    assertThat(selections).hasSize(2);
    var group = new Group(List.of(CASH, DEPOT), "PP resource test", "CHF", null, null);
    var mapping = new PpImportMapping(List.of(group), List.of(new DepotChoice(DEPOT, plan, CASH, List.of())),
        selections);
    var dry = submit(mapping, null);
    assertThat(dry.portfolioIds()).isEmpty();
    assertThat(dry.watchlistIds()).isEmpty();
    assertThat(portfolios()).containsExactlyInAnyOrderElementsOf(initial);
    var ids = new java.util.ArrayList<Integer>();
    var watchlists = new java.util.ArrayList<Integer>();
    try {
      for (int i = 0; i < 2; i++) {
        var proof = i == 0 ? dry : submit(mapping, null);
        assertThat(proof.verification()).isNotBlank();
        var result = submit(mapping, proof.verification());
        ids.addAll(result.portfolioIds());
        watchlists.addAll(result.watchlistIds());
        assertThat(result.watchlistIds()).hasSize(1);
        assertThat(result.portfolioIds()).hasSize(1);
        var capacities = authenticatedClient(USER).get()
            .uri(WATCHLIST_MAP + "/" + watchlists.getLast() + "/limitsecuritiescurrencies").exchange().expectStatus()
            .isOk().expectBody(Capacity[].class).returnResult().getResponseBody();
        assertThat(capacities[0].actual()).isOne();
        assertThat(requests()).isEqualTo(before + 2 + i);
        assertThat(bookings(ids.getLast())).extracting(Booking::cashaccountAmount).containsExactlyInAnyOrder(100d, -5d,
            2.5d, -1d, -1.25d);
      }
      assertThat(portfolios().stream().filter(p -> ids.contains(p.idPortfolio())).map(Portfolio::name)).hasSize(2)
          .doesNotHaveDuplicates();
      assertThat(watchlists).hasSize(2).doesNotHaveDuplicates();
    } finally {
      clean(ids, watchlists);
    }
  }

  @Test
  @DisplayName("The unmodified Kommer demo imports twice with only its three exceptional weekends enabled")
  void kommer() throws Exception {
    replay("pp/kommer.binary", "pp/expected-kommer.json", WEEKENDS, 9);
  }

  @Test
  @DisplayName("The reference portfolio preserves currency amounts, transfers, bond units and both split bases")
  void reference() throws Exception {
    replay("reference/reference", "reference/expected.json", List.of(), 1);
  }

  private void replay(String source, String statement, List<LocalDate> weekends, int priceCount) throws Exception {
    var user = users.findByNickname(USER).orElseThrow();
    var original = portfolios();
    try (var market = new PpReferenceMarket(context, resource(source + ".portfolio"))) {
      market.prepare(user.getIdTenant(), weekends);
      var parts = file(source);
      parts.part("selections", market.selections()).contentType(MediaType.APPLICATION_JSON);
      var result = authenticatedClient(USER).post().uri(PPIMPORT_MAP + "/analyze")
          .contentType(MediaType.MULTIPART_FORM_DATA).body(parts.build()).exchange().expectStatus().isOk()
          .expectBody(PpAnalysisResult.class).returnResult().getResponseBody();
      var mapping = market.mapping(result);
      var checks = new PpReferenceChecks(jdbc, market, user.getIdTenant(), resource(statement));
      var ids = new ArrayList<Integer>();
      var watches = new ArrayList<Integer>();
      try {
        for (int i = 0; i < 2; i++) {
          var before = checks.snapshot();
          int edits = counters.getCudTransactionCount(user.getIdUser(), "Security");
          var dry = submit(source, mapping, null);
          assertThat(dry.verification()).isNotBlank();
          assertThat(dry.portfolioIds()).isEmpty();
          assertThat(dry.watchlistIds()).isEmpty();
          assertThat(checks.snapshot()).isEqualTo(before);
          assertThat(counters.getCudTransactionCount(user.getIdUser(), "Security")).isEqualTo(edits);
          var saved = submit(source, mapping, dry.verification());
          ids.addAll(saved.portfolioIds());
          watches.addAll(saved.watchlistIds());
          assertThat(saved.rows()).isEqualTo(dry.rows());
          assertThat(saved.priceCount()).isEqualTo(dry.priceCount()).isEqualTo(i == 0 ? priceCount : 0);
          assertThat(counters.getCudTransactionCount(user.getIdUser(), "Security"))
              .isEqualTo(edits + saved.priceCount());
          checks.verify(saved);
        }
        assertDistinct(ids, watches);
        checks.verifyHoldTables(databaseUser, databasePassword);
      } finally {
        clean(ids, watches);
      }
    }
    assertThat(portfolios()).containsExactlyInAnyOrderElementsOf(original);
  }

  private void assertDistinct(List<Integer> ids, List<Integer> watches) {
    assertThat(ids).doesNotHaveDuplicates();
    assertThat(watches).doesNotHaveDuplicates();
    assertThat(portfolios().stream().filter(p -> ids.contains(p.idPortfolio())).map(Portfolio::name))
        .hasSize(ids.size()).doesNotHaveDuplicates();
    assertThat(watches.stream()
        .map(id -> jdbc.queryForObject("select name from watchlist where id_watchlist=?", String.class, id)))
            .doesNotHaveDuplicates();
  }

  private void clean(List<Integer> ids, List<Integer> watches) {
    var created = portfolios().stream().filter(p -> ids.contains(p.idPortfolio())).toList();
    created.stream().flatMap(p -> bookings(p.idPortfolio()).stream()).map(Booking::idTransaction)
        .sorted(Comparator.reverseOrder()).forEach(id -> remove(TRANSACTION_MAP, id));
    for (var portfolio : created) {
      portfolio.cashaccountList().forEach(a -> remove(CASHACCOUNT_MAP, a.idSecuritycashAccount()));
      portfolio.securityaccountList().forEach(a -> remove(SECURITYACCOUNT_MAP, a.idSecuritycashAccount()));
      remove(PORTFOLIO_MAP, portfolio.idPortfolio());
      jdbc.update("""
          DELETE FROM task_data_change WHERE entity='Portfolio' AND id_entity=?
          AND id_task=? AND exec_start_time IS NULL""", portfolio.idPortfolio(),
          TaskTypeExtended.CURRENCY_CHANGED_ON_TENANT_OR_PORTFOLIO.getValue());
    }
    watches.reversed().forEach(id -> remove(WATCHLIST_MAP, id));
  }

  private int requests() {
    return counters.findById(requestKey).map(c -> c.getCountInsert()).orElse(0);
  }

  private MultipartBodyBuilder file() {
    return file("cash-watch");
  }

  private ClassPathResource resource(String name) {
    return new ClassPathResource("testdata/portfolioperformance/" + name);
  }

  private MultipartBodyBuilder file(String name) {
    var parts = new MultipartBodyBuilder();
    parts.part("file", resource(name + ".portfolio"));
    return parts;
  }

  private PpImportReport submit(PpImportMapping mapping, String verification) {
    return submit("cash-watch", mapping, verification);
  }

  private PpImportReport submit(String source, PpImportMapping mapping, String verification) {
    var parts = file(source);
    String action = verification == null ? "/dryrun" : "/import";
    if (verification != null) {
      parts.part("verification", verification);
    }
    parts.part("mapping", mapping).contentType(MediaType.APPLICATION_JSON);
    var result = authenticatedClient(USER).post().uri(PPIMPORT_MAP + action).contentType(MediaType.MULTIPART_FORM_DATA)
        .body(parts.build()).exchange().expectStatus().isOk().expectBody(PpImportReport.class).returnResult()
        .getResponseBody();
    assertThat(result.success())
        .as("%s %s: %s %s", source, action, result.findings().stream().filter(PpAnalysisResult.Finding::error).toList(),
            result.rows().stream().filter(row -> row.message() != null).limit(3).toList())
        .isTrue();
    return result;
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
