package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.IntStream;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import grafiosch.entities.GNet;
import grafiosch.gnet.dataset.GNetDatasetClient;
import grafiosch.gnet.dataset.GNetDatasetContract;
import grafiosch.gnet.dataset.GNetDatasetResult;
import grafiosch.gnet.dataset.GNetDatasetResult.Failure;
import grafiosch.gnet.dataset.GNetDatasetResult.Scope;
import grafiosch.gnet.dataset.GNetDatasetResult.Success;
import grafiosch.gnet.dataset.GNetDatasetSession;
import grafiosch.gnet.dataset.GNetDatasetSupplier;
import grafioschtrader.GlobalConstants;
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.gtnet.SecurityDividendDatasetProvider;
import grafioschtrader.gtnet.SecurityDividendPeerService;
import grafioschtrader.gtnet.SecurityDividendPeerService.LoadResult;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1.Listing;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1.Payment;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1.Query;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1.Series;
import grafioschtrader.repository.DividendJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.DistributionFrequency;
import tools.jackson.databind.ObjectMapper;

/** The dataset security-dividend on both sides; only the transport between the instances is replaced. */
@GTIntegrationTestContext
class SecurityDividendPeerIntegrationTest extends SecurityActionHintTestBase {

  private static final LocalDate TODAY = LocalDate.now(ZoneOffset.UTC);
  private static final LocalDate MARCH = LocalDate.of(2026, 3, 10);
  private static final LocalDate JUNE = LocalDate.of(2026, 6, 10);
  private static final String CONNECTOR = "gt.datafeed.yahoo";
  private static final CreateType OWN = CreateType.CONNECTOR_CREATED;
  private static final CreateType PEER = CreateType.PEER_CREATED;
  private static final CreateType USER = CreateType.ADD_MODIFIED_USER;

  @Autowired
  private SecurityDividendDatasetProvider provider;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private DividendJpaRepository dividends;
  @Autowired
  private SecuritysplitJpaRepository splits;
  @Autowired
  private GlobalparametersService globalparametersService;
  @Autowired
  private ObjectMapper objectMapper;

  @BeforeEach
  void distributes() {
    List.of(a, b, c, d).forEach(security -> change(security, s -> {
      s.setDistributionFrequency(DistributionFrequency.DF_QUARTERLY);
    }));
  }

  @AfterEach
  void deleteDividends() {
    for (Security security : List.of(a, b, c, d)) {
      jdbc.update("DELETE FROM bankrupt_security WHERE id_securitycurrency = ?", security.getId());
      jdbc.update("DELETE FROM dividend WHERE id_securitycurrency = ?", security.getId());
    }
  }

  // ---- supplier

  @Test
  @DisplayName("Only past dividends of the own connector with an amount are sent, two of one day both")
  void suppliesOwnPastDividends() {
    connect(a);
    store(a, MARCH, 1.0, 0.5, OWN);
    store(a, MARCH, 4.0, 2.0, OWN);
    store(a, JUNE, 0.0, 0.0, OWN);
    store(a, JUNE.plusDays(1), 1.0, 1.0, PEER);
    store(a, JUNE.plusDays(2), 1.0, 1.0, USER);
    store(a, TODAY.plusDays(3), 1.0, 1.0, OWN);
    connect(b);
    store(b, MARCH, 1.0, 1.0, PEER);

    var answer = provider.answer(query(a, b));

    assertThat(answer.body().series()).containsExactly(series(a, payment(MARCH, 1.0, 0.5), payment(MARCH, 4.0, 2.0)));
    assertThat(answer.found()).isEqualTo(1);
    assertThat(answer.transferred()).isEqualTo(2);
    assertThat(objectMapper.writeValueAsString(answer.body())).contains("\"exDate\":\"2026-03-10\"")
        .doesNotContain("null");
  }

  @Test
  @DisplayName("A private security, one without a working connector and one of another currency are all missing")
  void suppliesNothing() {
    Integer idTenant = jdbc.queryForObject("SELECT MIN(id_tenant) FROM tenant", Integer.class);
    List.of(a, b, c, d).forEach(security -> store(security, MARCH, 1.0, 1.0, OWN));
    List.of(a, b, d).forEach(this::connect);
    change(a, security -> security.setIdTenantPrivate(idTenant));
    change(b, security -> security.setRetryDividendLoad(globalparametersService.getMaxDividendRetry()));
    assertThat(provider.answer(query(a, b, c)).body().series()).isEmpty();
    assertThat(provider.answer(new Query(Arrays.asList(new Listing(d.getIsin(), "JPY"), null))).body().series())
        .isEmpty();
    assertThat(provider.answer(query(d)).body().series()).hasSize(1);
  }

  @Test
  @DisplayName("Many securities need as many statements as one")
  void constantNumberOfStatements() {
    List<Listing> many = jdbc.query("""
        SELECT DISTINCT s.isin, s.currency FROM security s JOIN dividend d USING (id_securitycurrency)
        WHERE s.isin IS NOT NULL AND s.id_tenant_private IS NULL AND s.id_connector_dividend IS NOT NULL
          AND s.retry_dividend_load = 0 AND d.ex_date <= UTC_DATE() AND d.amount > 0 ORDER BY s.isin LIMIT 100""",
        (row, _) -> new Listing(row.getString(1), row.getString(2)));
    assertThat(provider.answer(new Query(many)).body().series()).hasSizeGreaterThan(10);
    assertThat(statementsFor(many)).isLessThanOrEqualTo(statementsFor(many.subList(0, 1)) + 1);
  }

  /** The counter covers the whole application, so the least of several runs is the one no background task disturbed. */
  private long statementsFor(List<Listing> listings) {
    Statistics statistics = em.getEntityManagerFactory().unwrap(SessionFactory.class).getStatistics();
    boolean enabled = statistics.isStatisticsEnabled();
    statistics.setStatisticsEnabled(true);
    try {
      return IntStream.range(0, 8).mapToLong(_ -> {
        long before = statistics.getPrepareStatementCount();
        provider.answer(new Query(listings));
        return statistics.getPrepareStatementCount() - before;
      }).min().orElseThrow();
    } finally {
      statistics.setStatisticsEnabled(enabled);
    }
  }

  // ---- receiver

  @Test
  @DisplayName("Dividends are stored as dividends of a peer and adjusted to the own splits, the second run changes none")
  void storesAdjustedToSplits() {
    split(a, JUNE, 1, 2);
    Series series = series(a, payment(MARCH, 1.0, 0.5), payment(JUNE, 0.6, 0.6));
    assertThat(load(Map.of("one.example", answer(series)), a)).isEqualTo(new LoadResult(1, 1, 0, true));
    List<Row> expected = List.of(new Row(MARCH, 1.0, 0.5, PEER), new Row(JUNE, 0.6, 0.6, PEER));
    assertThat(rows(a)).isEqualTo(expected);

    load(Map.of("one.example", answer(series)), a);
    assertThat(rows(a)).isEqualTo(expected);
  }

  @Test
  @DisplayName("A peer with other splits is passed over, the next one is used")
  void otherSplits() {
    Map<String, Function<List<Listing>, List<Series>>> peers = new LinkedHashMap<>();
    peers.put("one.example", answer(series(a, payment(MARCH.minusYears(1), 1.0, 0.5), payment(MARCH, 1.0, 0.5))));
    assertThat(load(peers, a)).isEqualTo(new LoadResult(1, 0, 1, true));
    assertThat(rows(a)).isEmpty();

    peers.put("two.example", answer(series(a, payment(MARCH, 1.0, 1.0))));
    load(peers, a);
    assertThat(rows(a)).containsExactly(new Row(MARCH, 1.0, 1.0, PEER));
  }

  @Test
  @DisplayName("A dividend of the calendar keeps its row and does not hide the earlier ones")
  void completesTheHistoryBeforeAnOwnDividend() {
    connect(a);
    change(a, security -> security.setRetryDividendLoad(globalparametersService.getMaxDividendRetry()));
    store(a, JUNE, 1.0, 1.0, OWN);
    assertThat(due()).contains(a.getId());

    load(Map.of("one.example", answer(series(a, payment(MARCH.minusYears(4), 0.8, 0.8), payment(MARCH, 0.9, 0.9),
        payment(JUNE.plusDays(1), 1.01, 1.01)))), a);

    assertThat(rows(a)).containsExactly(new Row(MARCH.minusYears(4), 0.8, 0.8, PEER), new Row(MARCH, 0.9, 0.9, PEER),
        new Row(JUNE, 1.0, 1.0, OWN));
  }

  @Test
  @DisplayName("Own amounts that were calculated with older splits prevent a series with a jump")
  void contradictsOwnAmounts() {
    store(a, MARCH, 1.0, 1.0, OWN);
    split(a, JUNE, 1, 2);
    load(Map.of("one.example", answer(series(a, payment(MARCH, 1.0, 0.5), payment(JUNE, 0.5, 0.5)))), a);
    assertThat(rows(a)).containsExactly(new Row(MARCH, 1.0, 1.0, OWN));
  }

  @Test
  @DisplayName("Of two peers that are up to date the one with the longer history is used, dividends of both never mix")
  void longerSeries() {
    Map<String, Function<List<Listing>, List<Series>>> peers = new LinkedHashMap<>();
    peers.put("one.example", answer(series(a, payment(MARCH, 1.0, 1.0), payment(JUNE, 1.0, 1.0))));
    peers.put("two.example", answer(series(a, payment(MARCH.minusYears(5), 0.5, 0.5), payment(JUNE, 1.1, 1.1))));
    peers.put("ended.example", answer(series(a, payment(MARCH.minusYears(20), 0.1, 0.1))));
    load(peers, a);
    assertThat(rows(a)).containsExactly(new Row(MARCH.minusYears(5), 0.5, 0.5, PEER), new Row(JUNE, 1.1, 1.1, PEER));
  }

  @Test
  @DisplayName("A faulty series is dropped, the others of the same answer are used")
  void checksTheAnswer() {
    Payment good = payment(MARCH, 1.0, 1.0);
    load(
        Map.of("one.example",
            _ -> Arrays.asList(null, series(a, good, payment(JUNE, -1.0, -1.0)), series(b, good, null), series(c, good),
                new Series(c.getIsin(), "EUR", List.of(good)), new Series(null, null, null), series(d, good))),
        a, b, c);
    assertThat(rows(a)).isEmpty();
    assertThat(rows(b)).isEmpty();
    assertThat(rows(c)).hasSize(1);
    assertThat(rows(d)).as("not asked for").isEmpty();

    for (Payment faulty : List.of(payment(TODAY.plusDays(1), 1.0, 1.0), payment(null, 1.0, 1.0),
        payment(MARCH, Double.NaN, 1.0), payment(MARCH, Double.POSITIVE_INFINITY, 1.0), payment(MARCH, 1.0, null),
        payment(MARCH, 1e-12, 1e-12), new Payment(MARCH, null, 1.0, 1.0, "chf"),
        new Payment(MARCH, null, 1.0, 1.0, "QQQ"))) {
      load(Map.of("one.example", answer(series(a, faulty))), a);
      assertThat(rows(a)).as(faulty.toString()).isEmpty();
    }
    load(Map.of("one.example", _ -> List.of(series(a, good), series(a, good))), a);
    assertThat(rows(a)).as("stated twice").isEmpty();
  }

  @Test
  @DisplayName("What changed since the question decides whether the answer is stored")
  void checksTheSecurityAgain() {
    Series series = series(a, payment(MARCH, 1.0, 1.0));
    Integer idTenant = jdbc.queryForObject("SELECT MIN(id_tenant) FROM tenant", Integer.class);
    load(Map.of("one.example", _ -> {
      change(a, security -> security.setIdTenantPrivate(idTenant));
      return List.of(series);
    }), a);
    assertThat(rows(a)).isEmpty();
    change(a, security -> security.setIdTenantPrivate(null));
    load(Map.of("one.example", _ -> {
      connect(a);
      return List.of(series);
    }), a);
    assertThat(rows(a)).isEmpty();
  }

  @Test
  @DisplayName("A split another transaction is recording is taken into account")
  void waitsForARunningChange() throws Exception {
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch answered = new CountDownLatch(1);
    CompletableFuture<Void> recording = CompletableFuture.runAsync(() -> inTransaction(() -> {
      securities.findByIdForSecurityAction(a.getId()).orElseThrow();
      locked.countDown();
      await(answered);
      // The other side has the answer now and waits for this transaction, or it would store without the split
      sleep(500);
      Securitysplit split = new Securitysplit(a.getId(), JUNE, 1, 2, OWN);
      split.setCreateModifyTime(LocalDateTime.now());
      em.persist(split);
      return null;
    }));
    await(locked);
    load(Map.of("one.example", _ -> {
      answered.countDown();
      return List.of(series(a, payment(MARCH, 1.0, 1.0)));
    }), a);
    recording.get(10, TimeUnit.SECONDS);
    assertThat(rows(a)).as("the peer does not know the split").isEmpty();
  }

  @Test
  @DisplayName("An answer that is too large is asked for in halves; no peer is asked for a private security")
  void halvesTheBatch() {
    Integer idTenant = jdbc.queryForObject("SELECT MIN(id_tenant) FROM tenant", Integer.class);
    change(d, security -> security.setIdTenantPrivate(idTenant));
    List<Listing> askedAlone = new ArrayList<>();
    LoadResult result = load(Map.of("one.example", listings -> {
      if (listings.size() > 1) {
        return null;
      }
      askedAlone.addAll(listings);
      return listings.stream().map(l -> new Series(l.isin(), l.currency(), List.of(payment(MARCH, 1.0, 1.0)))).toList();
    }), a, b, c, d);
    assertThat(result).isEqualTo(new LoadResult(3, 3, 0, true));
    assertThat(askedAlone).containsExactlyInAnyOrder(listing(a), listing(b), listing(c));
  }

  @Test
  @DisplayName("The adjusted amounts of a peer follow the splits, also without a distribution or with a connector")
  void followsTheSplits() {
    store(a, MARCH, 1.0, 1.0, PEER);
    store(a, JUNE.plusDays(1), 1.0, 1.0, PEER);
    store(a, JUNE.plusDays(2), 1.0, 1.0, USER);
    split(a, JUNE, 1, 2);
    change(a, security -> security.setDistributionFrequency(DistributionFrequency.DF_NONE));
    connect(a);
    SecurityDividendPeerService service = service(Map.of());
    service.adjustToSplits(a.getId());
    assertThat(rows(a)).extracting(Row::adjusted).containsExactly(0.5, 1.0, 1.0);
    assertThat(rows(a)).extracting(Row::amount).containsOnly(1.0);

    jdbc.update("DELETE FROM securitysplit WHERE id_securitycurrency = ?", a.getId());
    split(a, JUNE, 10, 1);
    service.adjustToSplits(a.getId());
    assertThat(rows(a)).extracting(Row::adjusted).containsExactly(10.0, 1.0, 1.0);
  }

  // ---- selection

  @Test
  @DisplayName("Asked for are the due securities without a working connector")
  void selectsDueSecurities() {
    connect(b);
    connect(c);
    change(c, security -> security.setRetryDividendLoad(globalparametersService.getMaxDividendRetry()));
    assertThat(due()).contains(a.getId(), c.getId(), d.getId()).doesNotContain(b.getId());

    store(a, TODAY.minusYears(2), 1.0, 1.0, PEER);
    store(a, TODAY.plusDays(5), 1.0, 1.0, OWN);
    assertThat(due()).as("an announced dividend hides no missing one").contains(a.getId());
    store(a, TODAY.minusDays(20), 1.0, 1.0, PEER);
    assertThat(due()).as("up to date").doesNotContain(a.getId());
    jdbc.update("DELETE FROM dividend WHERE id_securitycurrency = ? AND ex_date < ?", a.getId(), TODAY.minusYears(1));
    assertThat(due()).as("the history is missing").contains(a.getId());

    change(a, security -> security.setDistributionFrequency(DistributionFrequency.DF_NONE));
    change(c, security -> security.setActiveToDate(TODAY.minusDays(1)));
    jdbc.update("""
        INSERT INTO bankrupt_security (id_securitycurrency, created_by, last_modified_by, version)
        VALUES (?, 0, 0, 0)""", d.getId());
    assertThat(due()).doesNotContain(a.getId(), c.getId(), d.getId());
  }

  private List<Integer> due() {
    return dividends.getIdSecurityForPeerUpdate(GlobalConstants.DIVIDEND_FREQUENCY_PLUS_DAY,
        globalparametersService.getMaxDividendRetry(), TODAY);
  }

  // ---- fixtures

  private record Row(LocalDate exDate, double amount, double adjusted, CreateType createType) {
  }

  private List<Row> rows(Security security) {
    return dividends.findByIdSecuritycurrencyOrderByExDateAsc(security.getId()).stream()
        .map(dividend -> new Row(dividend.getExDate(), dividend.getAmount(), dividend.getAmountAdjusted(),
            dividend.getCreateType()))
        .toList();
  }

  private void connect(Security security) {
    change(security, s -> s.setIdConnectorDividend(CONNECTOR));
  }

  private void store(Security security, LocalDate exDate, double amount, double adjusted, CreateType createType) {
    Dividend dividend = new Dividend(security.getId(), exDate, null, amount, adjusted, "CHF", createType);
    dividend.setCreateModifyTime(LocalDateTime.now());
    dividends.save(dividend);
  }

  private void split(Security security, LocalDate date, int from, int to) {
    Securitysplit split = new Securitysplit(security.getId(), date, from, to, OWN);
    split.setCreateModifyTime(LocalDateTime.now());
    splits.save(split);
  }

  private static Listing listing(Security security) {
    return new Listing(security.getIsin(), security.getCurrency());
  }

  private static Query query(Security... wanted) {
    return new Query(Arrays.stream(wanted).map(SecurityDividendPeerIntegrationTest::listing).toList());
  }

  private static Series series(Security security, Payment... payments) {
    return new Series(security.getIsin(), security.getCurrency(), Arrays.asList(payments));
  }

  private static Payment payment(LocalDate exDate, Double amount, Double adjusted) {
    return new Payment(exDate, null, amount, adjusted, "CHF");
  }

  private static Function<List<Listing>, List<Series>> answer(Series... series) {
    return _ -> List.of(series);
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void sleep(long milliseconds) {
    try {
      Thread.sleep(milliseconds);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }

  private LoadResult load(Map<String, Function<List<Listing>, List<Series>>> peers, Security... wanted) {
    return service(peers).load(Arrays.stream(wanted).map(Security::getId).toList());
  }

  /** A peer that returns null has an answer that is too large. */
  private SecurityDividendPeerService service(Map<String, Function<List<Listing>, List<Series>>> peers) {
    List<String> domains = List.copyOf(peers.keySet());
    GNetDatasetClient client = new GNetDatasetClient(null, null, null, null, null, null, null, null, null) {
      @Override
      public <I, M> List<GNetDatasetSupplier<I, M>> suppliers(GNetDatasetSession session,
          GNetDatasetContract<I, M> contract) {
        return domains.stream().map(domain -> {
          GNet peer = new GNet();
          peer.setIdGNet(domains.indexOf(domain) + 1);
          peer.setDomainRemoteName(domain);
          return new GNetDatasetSupplier<>(peer, contract.readers().getFirst());
        }).toList();
      }

      @Override
      public int batchSize(GNetDatasetSupplier<?, ?> supplier) {
        return 50;
      }

      @Override
      @SuppressWarnings("unchecked")
      public <I, M> GNetDatasetResult<M> ask(GNetDatasetSession session, GNetDatasetSupplier<I, M> supplier, I input) {
        List<Series> series = peers.get(supplier.peer().getDomainRemoteName()).apply((List<Listing>) input);
        return series == null ? new Failure<>(Scope.SIZE, "too large") : new Success<>((M) series);
      }
    };
    return new SecurityDividendPeerService(client, securities, dividends, splits, globalparametersService,
        transactionManager);
  }
}
