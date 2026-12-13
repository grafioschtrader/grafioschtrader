package grafioschtrader.sector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.context.transaction.BeforeTransaction;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.types.Language;
import grafioschtrader.connector.sector.AggregatedContent;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.RawSectorWeight;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingDaysPlus;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.RowDto;
import grafioschtrader.reportviews.securityaccount.SecurityPositionDynamicGroupSummary;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.rest.SecurityaccountResource;
import grafioschtrader.sector.SectorPublicationPolicy.Decision;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.Replication;
import grafioschtrader.types.ReportRowType;
import grafioschtrader.types.SectorGroup;
import grafioschtrader.types.SectorMacroGroup;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SectorTaxonomy;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** Reconciles the two sector views with the existing holdings report using real transactions and publications. */
@GTIntegrationTestContext
@TestPropertySource(properties = { "gt.use.sector=true", "gt.sector.sources=", "gt.sector.load.cron=-",
    "g.background.worker.enabled=false", "gt.startup.price.update.task=false" })
@Transactional
class SectorReportIntegrationTest {
  private static final LocalDate SATURDAY = LocalDate.of(2024, 1, 6);
  private static final LocalDate TRADE_DATE = SATURDAY.minusDays(2);
  private static final double DEFAULT_USD_CHF = 0.81234;
  private static final double EPS = 1e-9;

  @PersistenceContext
  private EntityManager em;
  @Autowired
  private PlatformTransactionManager manager;
  @Autowired
  private SecurityaccountResource reports;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private TransactionJpaRepository transactions;
  @Autowired
  private CurrencypairJpaRepository pairs;
  @Autowired
  private HistoryquoteJpaRepository quotes;
  @Autowired
  private SectorManualService manual;
  @Autowired
  private EquityIssueService resolver;
  @Autowired
  private SectorProfileStore store;

  private Integer idTenant;
  private Integer idCashOnly;
  private Integer idPair;
  private boolean createdPair;
  private Historyquote createdRate;
  /** USD value of the foreign position in CHF at the committed rate the asynchronous reader sees. */
  private double foreignValue;

  // Currency pairs and their rates are read asynchronously on a separate connection, which never sees the test
  // transaction. The empty account, the pair and the rate of the report date are therefore committed here; an existing
  // rate of the test data is used as it is. All bookings, prices and sector publications are rolled back.
  @BeforeTransaction
  void createCurrencyScope() {
    new TransactionTemplate(manager).executeWithoutResult(_ -> {
      var tenant = new Tenant("Sector report", "CHF", 0, TenantKindType.MAIN, false);
      em.persist(tenant);
      idTenant = tenant.getId();
      var portfolio = portfolio("Cash only");
      cash(portfolio, "USD");
      idCashOnly = portfolio.getId();
      var pair = pairs.findByFromCurrencyAndToCurrency("USD", "CHF");
      if (pair == null) {
        pair = new Currencypair("USD", "CHF");
        em.persist(pair);
        createdPair = true;
      }
      idPair = pair.getId();
      foreignValue = 5 * 123.45 * committedRate();
    });
  }

  /** The latest committed USD/CHF close up to the report date, written with a default when the data has none. */
  private double committedRate() {
    var closes = em.createNativeQuery("""
        SELECT close FROM historyquote WHERE id_securitycurrency = ?1 AND date <= ?2 ORDER BY date DESC LIMIT 1""")
        .setParameter(1, idPair).setParameter(2, SATURDAY).getResultList();
    if (!closes.isEmpty()) {
      return ((Number) closes.getFirst()).doubleValue();
    }
    createdRate = new Historyquote(idPair, HistoryquoteCreateType.CONNECTOR_CREATED, SATURDAY.minusDays(1),
        DEFAULT_USD_CHF);
    em.persist(createdRate);
    return DEFAULT_USD_CHF;
  }

  @AfterTransaction
  void removeCurrencyScope() {
    new TransactionTemplate(manager).executeWithoutResult(_ -> {
      em.remove(em.find(Portfolio.class, idCashOnly));
      em.flush();
      em.remove(em.find(Tenant.class, idTenant));
      if (createdRate != null) {
        em.remove(em.find(Historyquote.class, createdRate.getIdHistoryQuote()));
        createdRate = null;
      }
      if (createdPair) {
        em.remove(em.find(Currencypair.class, idPair));
      }
    });
  }

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Sectors reconcile across portfolios and cash does not change the historical USD position")
  void reconcileSectors() throws Exception {
    login();
    var share = securities.findByIsinAndCurrency("CH0038863350", "CHF");
    var fund = securities.findByIsinAndCurrency("CH0237935652", "CHF");
    var aggregate = securities.findByIsinAndCurrency("US78355W1062", "USD");
    manual.saveEquitySector(share.getId(), EconomicSector.CONSUMER_DEFENSIVE, "Direct share");
    manual.importHoldings(fund.getId(), """
        as_of;isin;exchange;ticker;name;weight;asset_class;sector
        2025-01-02;CH0038863350;;;Nestle;60;EQUITY;CONSUMER_DEFENSIVE
        2025-01-02;LU0641007421;;;Bond fund;40;NON_EQUITY;
        """.getBytes(StandardCharsets.UTF_8), "Local statement");
    publishAggregate(aggregate);
    LocalDate friday = SATURDAY.minusDays(1);
    quote(share.getId(), friday, 100.0);
    quote(fund.getId(), friday, 100.0);
    quote(aggregate.getId(), friday, 123.45);
    quote(idPair, TRADE_DATE, 0.9);
    quote(idPair, SATURDAY.plusDays(2), 0.95);

    if (em.find(TradingDaysPlus.class, TRADE_DATE) == null) {
      em.persist(new TradingDaysPlus(TRADE_DATE));
    }
    var plan = new TradingPlatformPlan();
    plan.setPlatformPlanNameByLanguage("Sector report", Language.ENGLISH);
    plan.setPlatformPlanNameByLanguage("Sektorbericht", Language.GERMAN);
    em.persist(plan);
    var main = portfolio("Main");
    var depot = account(main, plan);
    var cash = cash(main, "CHF");
    deposit(cash, 1000.0);
    buy(depot, cash, share, 2.0, 9);
    buy(depot, cash, fund, 3.0, 10);
    buy(depot, cash, aggregate, 5.0, 11);
    var second = portfolio("Second");
    var other = cash(second, "CHF");
    deposit(other, 100.0);
    buy(account(second, plan), other, share, 1.0, 9);
    deposit(cash(em.find(Portfolio.class, idCashOnly), "CHF"), 75.0);
    em.flush();
    em.clear();

    assertAllocation(main.getId());
    assertGrouping(depot.getId());
    assertScope(second.getId());
  }

  private void assertAllocation(Integer idPortfolio) throws Exception {
    var invested = allocation(idPortfolio, false);
    var withCash = allocation(idPortfolio, true);
    assertTotal(invested, 500 + foreignValue);
    assertTotal(withCash, 550 + foreignValue);
    assertThat(withCash.rows()).extracting(RowDto::rowType).containsExactly(ReportRowType.SECTOR, ReportRowType.SECTOR,
        ReportRowType.SECTOR, ReportRowType.NON_EQUITY, ReportRowType.CASH);
    assertThat(withCash.rows().getLast().amount()).isCloseTo(50.0, within(EPS));
    for (var row : invested.rows()) {
      var included = sector(withCash, row.sector());
      assertThat(included.amount()).isEqualTo(row.amount());
      assertThat(included.contributions()).isEqualTo(row.contributions());
      assertThat(included.percentage()).isCloseTo(row.amount() * 100 / withCash.denominator(), within(EPS));
    }
    var defensive = sector(invested, EconomicSector.CONSUMER_DEFENSIVE);
    assertThat(defensive.amount()).isCloseTo(380.0, within(EPS));
    assertThat(defensive.contributions()).hasSize(2);
    assertThat(sector(invested, EconomicSector.NON_EQUITY).amount()).isCloseTo(120.0, within(EPS));
    var technology = sector(invested, EconomicSector.TECHNOLOGY);
    assertThat(technology.amount()).isCloseTo(foreignValue / 2, within(EPS));
    assertThat(technology.contributions().getFirst().profile().taxonomy()).isEqualTo(SectorTaxonomy.MORNINGSTAR_STYLE);
    assertThat(invested.coverage()).isEqualTo(withCash.coverage());
    assertThat(invested.coverage().canonical()).isCloseTo(38000 / (380 + foreignValue), within(EPS));
    assertThat(invested.sectorInfo().priceMissing().count()).isZero();
    assertThat(invested.sectorInfo().historyNote()).isNotBlank();
    assertThat(invested.sectorInfo().asOfFrom()).isEqualTo(LocalDate.of(2025, 1, 2));
    assertThat(invested.sectorInfo().asOfTo()).isEqualTo(LocalDate.of(2025, 1, 3));

    var original = reports.getSecurityGroupByAssetclassWithCashReportByPortfolio(idPortfolio, false, SATURDAY)
        .getBody();
    double securitiesTotal = original.securityPositionGroupSummaryList.stream()
        .flatMap(g -> g.securityPositionSummaryList.stream()).filter(p -> p.getSecurity().getId() > 0)
        .mapToDouble(p -> p.accountValueSecurityMC).sum();
    assertThat(invested.denominator()).isCloseTo(securitiesTotal, within(EPS));
  }

  private void assertGrouping(Integer idSecurityaccount) throws Exception {
    var grouped = reports.getSecurityPositionSummaryBySectorAndSecurityaccount(idSecurityaccount, false, SATURDAY)
        .getBody();
    assertThat(grouped.securityPositionGroupSummaryList).hasSize(2);
    var expected = List.of(SectorGroup.CONSUMER_DEFENSIVE, SectorGroup.DIVERSIFIED);
    for (int i = 0; i < expected.size(); i++) {
      var group = (SecurityPositionDynamicGroupSummary<?>) grouped.securityPositionGroupSummaryList.get(i);
      assertThat(group.groupField).isEqualTo(expected.get(i));
      assertThat(group.securityPositionSummaryList).extracting(p -> p.sectorGroup).containsOnly(expected.get(i));
    }
  }

  private void assertScope(Integer idSecond) throws Exception {
    assertTotal(allocation(idSecond, false), 100);
    assertTotal(allocation(idCashOnly, true), 75);
    assertThat(allocation(idCashOnly, false).rows()).isEmpty();
    var tenant = reports.getSectorAllocationByTenant(false, SATURDAY, true, true).getBody();
    assertTotal(tenant, 725 + foreignValue);
    assertThat(tenant.rows()).filteredOn(row -> row.macroGroup() == SectorMacroGroup.SENSITIVE).singleElement()
        .satisfies(row -> assertThat(row.amount()).isCloseTo(foreignValue, within(EPS)));
  }

  private void login() {
    User user = new User(idTenant);
    user.setIdUser(0);
    user.setLocaleStr("de-CH");
    user.setRoles(List.of(new Role(Role.ROLE_ADMIN)));
    var authentication = new UsernamePasswordAuthenticationToken("sector", "", List.of());
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  private void publishAggregate(Security security) {
    var content = new AggregatedContent(List.of(new RawSectorWeight("sectorWeightings", "technology", 0.5),
        new RawSectorWeight("sectorWeightings", "energy", 0.5)), null);
    var date = LocalDate.of(2025, 1, 3);
    var answer = new CompositionAnswer(SectorOutcome.VALID, content, WeightUnit.FRACTION, WeightBasis.WHOLE_FUND, true,
        date, null, Replication.UNKNOWN, null, null, null, 200);
    var mappings = resolver.resolveHoldings(SectorSource.YAHOO, List.of(), date, false);
    var distribution = SectorCalculator.calculate(answer, mappings, null).distribution();
    store.publish(store.forUpdate(security.getId()), Decision.REPLACE, SectorSource.YAHOO, answer,
        LocalDateTime.now(ZoneOffset.UTC), distribution, null);
  }

  private Portfolio portfolio(String name) {
    var portfolio = new Portfolio(idTenant, name, "CHF");
    em.persist(portfolio);
    return portfolio;
  }

  private Cashaccount cash(Portfolio portfolio, String currency) {
    var cash = new Cashaccount(portfolio.getName() + " " + currency, 0.0, currency, portfolio);
    cash.setIdTenant(idTenant);
    em.persist(cash);
    return cash;
  }

  private Securityaccount account(Portfolio portfolio, TradingPlatformPlan plan) {
    var depot = new Securityaccount(portfolio.getName() + " depot", portfolio);
    depot.setIdTenant(idTenant);
    depot.setTradingPlatformPlan(plan);
    em.persist(depot);
    return depot;
  }

  private void deposit(Cashaccount cash, double amount) throws Exception {
    var deposit = new Transaction(cash, amount, TransactionType.DEPOSIT, SATURDAY.minusDays(3).atTime(8, 0));
    deposit.setIdTenant(idTenant);
    transactions.saveOnlyAttributes(deposit, null, null);
  }

  private void buy(Securityaccount depot, Cashaccount cash, Security security, double units, int hour)
      throws Exception {
    boolean usd = security.getCurrency().equals("USD");
    var trade = new Transaction(depot.getId(), cash, security, -units * (usd ? 90 : 100), units, 100.0,
        TransactionType.ACCUMULATE, 0.0, 0.0, null, TRADE_DATE.atTime(hour, 0), usd ? 0.9 : null, usd ? idPair : null,
        null, false);
    trade.setIdTenant(idTenant);
    transactions.saveOnlyAttributes(trade, null, null);
  }

  private void quote(Integer id, LocalDate date, double price) {
    quotes.findByIdSecuritycurrencyAndDate(id, date).ifPresentOrElse(q -> q.setClose(price),
        () -> em.persist(new Historyquote(id, HistoryquoteCreateType.CONNECTOR_CREATED, date, price)));
  }

  private SectorAllocationDto allocation(Integer idPortfolio, boolean includeCash) throws Exception {
    return reports.getSectorAllocationByPortfolio(idPortfolio, false, SATURDAY, includeCash, false).getBody();
  }

  private static RowDto sector(SectorAllocationDto report, EconomicSector sector) {
    return report.rows().stream().filter(row -> row.sector() == sector).findFirst().orElseThrow();
  }

  private static void assertTotal(SectorAllocationDto report, double expected) {
    assertThat(report.denominator()).isCloseTo(expected, within(EPS));
    assertThat(report.rows().stream().mapToDouble(RowDto::amount).sum()).isCloseTo(expected, within(EPS));
  }
}
