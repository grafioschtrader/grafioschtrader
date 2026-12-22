package grafioschtrader.sector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.within;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.transaction.AfterTransaction;
import org.springframework.test.context.transaction.BeforeTransaction;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.types.Language;
import grafioschtrader.connector.sector.AggregatedContent;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.HoldingsContent;
import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.connector.sector.RawSectorWeight;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.BondIssuer;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.CountryMarketClass;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.FundBondHolding;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingDaysPlus;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.reportviews.securityaccount.LookThroughDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.AssetclassTotalDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.ContributionDto;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.RowDto;
import grafioschtrader.reportviews.securityaccount.SecurityPositionDynamicGroupSummary;
import grafioschtrader.repository.AssetclassJpaRepository;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.rest.SectorResource;
import grafioschtrader.rest.SecurityaccountResource;
import grafioschtrader.sector.SectorCalculation.WeightKey;
import grafioschtrader.sector.SectorPublicationPolicy.Decision;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.DistributionFrequency;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.MarketClass;
import grafioschtrader.types.Replication;
import grafioschtrader.types.ReportRowType;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorGroup;
import grafioschtrader.types.SectorMacroGroup;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SectorTaxonomy;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import tools.jackson.databind.ObjectMapper;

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
  private SectorResource sector;
  @Autowired
  private ObjectMapper mapper;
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
  @Autowired
  private BondIssuerService bonds;
  @Autowired
  private CompanyKeyService companies;
  @Autowired
  private SectorConfigService configuration;
  @Autowired
  private AssetclassJpaRepository assetclasses;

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
  void marketClassRequiresAnExplicitChoice() {
    login();
    var choice = mapper.createObjectNode().put("marketClass", "EMERGING");
    assertThat(sector.saveMarketClass("CH", choice).getStatusCode().value()).isEqualTo(204);
    em.flush();
    em.clear();
    assertThat(sector.saveMarketClass("CH", mapper.createObjectNode()).getStatusCode().value()).isEqualTo(400);
    assertThat(sector.saveMarketClass("CH", mapper.createObjectNode().put("marketClass", 1)).getStatusCode().value())
        .isEqualTo(400);
    var row = em.find(CountryMarketClass.class, "CH");
    assertThat(row.getMarketClass()).isEqualTo(MarketClass.EMERGING);
    assertThat(row.getLastModifiedBy()).isZero();
    assertThat(row.getLastModifiedTime()).isBetween(LocalDateTime.now(ZoneOffset.UTC).minusMinutes(1),
        LocalDateTime.now(ZoneOffset.UTC).plusSeconds(1));
    assertThat(sector.saveMarketClass("CH", mapper.createObjectNode().putNull("marketClass")).getStatusCode().value())
        .isEqualTo(204);
    em.flush();
    em.clear();
    assertThat(em.find(CountryMarketClass.class, "CH")).isNull();
    sector.saveMarketClass("CH", choice);
    em.flush();
    assertThat(em.find(CountryMarketClass.class, "CH").getMarketClass()).isEqualTo(MarketClass.EMERGING);
    for (String invalid : List.of("ZZ", "ch", "CHE")) {
      var error = assertThrows(DataViolationException.class, () -> sector.saveMarketClass(invalid, choice));
      assertThat(error.getDataViolation().getFirst().getMessageKey()).isEqualTo("gt.sector.marketclass.code");
    }
  }

  @Test
  @DisplayName("Reloading the same holdings with the iShares mappings fills countries and reduces unclassified debt")
  void refreshBondMetadata() {
    login();
    var fund = securities.findByIsinAndCurrency("CH0226976816", "CHF");
    var rows = List.of(new RawPosition(null, null, null, "Test Agency", "Turkey", "Fixed Income", "Agency", 60, null),
        new RawPosition(null, null, null, "Test Company", "Russian Federation", "Fixed Income", "Corporates", 30, null),
        new RawPosition(null, null, null, "Test Mortgage", "Narnia", "Fixed Income", "CMBS", 10, null));
    var answer = new CompositionAnswer(SectorOutcome.VALID, new HoldingsContent(rows), WeightUnit.PERCENT,
        WeightBasis.WHOLE_FUND, true, SATURDAY, null, Replication.PHYSICAL, null, null, null, 200);
    var seeded = resolver.resolveHoldings(SectorSource.ISHARES, rows, SATURDAY, false);
    var initial = new SectorMappings(seeded.assetClasses(), Map.of(), Map.of(), false);
    var before = reloadDebt(fund.getId(), answer, initial);
    assertThat(before).hasSize(3).allMatch(b -> b.countryCode() == null && b.sector() == null);
    var after = reloadDebt(fund.getId(), answer, seeded);
    assertThat(after).extracting(b -> b.name(), b -> b.countryCode(), b -> b.sector()).containsExactlyInAnyOrder(
        tuple("Test Agency", "TR", EconomicSector.GOVERNMENT_RELATED),
        tuple("Test Company", "RU", EconomicSector.CORPORATE_UNSPECIFIED), tuple("Test Mortgage", null, null));
    assertThat(after.stream().filter(b -> b.sector() == null).mapToDouble(b -> b.grossWeight()).sum()).isCloseTo(0.1,
        within(EPS));
  }

  private List<SectorCalculation.BondHolding> reloadDebt(Integer id, CompositionAnswer answer,
      SectorMappings mappings) {
    var distribution = SectorCalculator.calculate(answer, mappings, null, AssetclassType.FIXED_INCOME).distribution();
    store.publish(store.forUpdate(id), Decision.REPLACE, SectorSource.ISHARES, answer,
        LocalDateTime.now(ZoneOffset.UTC), distribution, null);
    em.flush();
    em.clear();
    return bonds.positions(id);
  }

  @Test
  @DisplayName("A direct bond and a fund retain the same issuer and manual grouping across a recalculation")
  void bondIssuerRecalculation() {
    login();
    Integer bond = securities.findByIsinAndCurrency("CH0353945394", "CHF").getId();
    Integer fund = securities.findByIsinAndCurrency("CH0226976816", "CHF").getId();
    manual.setBondIssuer(bond, null, "Alpine Example");
    Integer issuer = em.find(SecuritySectorConfig.class, bond).getIdBondIssuer();
    assertThat(issuer).isNotNull();
    companies.saveBondCompanyKey(issuer, "Alpine", false, "Same issuer");
    manual.importHoldings(fund, """
        as_of;isin;exchange;ticker;name;weight;asset_class;sector
        2025-01-02;;;;Alpine Example 2% 2030;75;BOND;TECHNOLOGY
        2025-01-02;;;;Alpine Example 3% 2032;-15;BOND;TECHNOLOGY
        2025-01-02;;;;Alpine Example 2034;40;CONVERTIBLE_BOND;TECHNOLOGY
        """.getBytes(StandardCharsets.UTF_8), "Issuer weights");
    var profile = em.find(SecuritySectorProfile.class, fund);
    String hash = profile.getContentHash();
    profile.setRecomputePending(true);
    em.flush();
    em.clear();
    store.recompute(fund);
    em.flush();
    em.clear();
    assertThat(em.find(SecuritySectorConfig.class, bond).getIdBondIssuer()).isEqualTo(issuer);
    var storedIssuer = em.find(BondIssuer.class, issuer);
    assertThat(storedIssuer.getCompanyKey()).isEqualTo("ALPINE");
    assertThat(storedIssuer.getCountryCode()).isEqualTo("CH");
    var debt = em.find(FundBondHolding.class,
        new FundBondHolding.Key(fund, issuer, SectorSleeve.FIXED_INCOME.getValue()));
    assertThat(debt.getWeight()).isCloseTo(0.60, within(EPS));
    assertThat(debt.getGrossWeight()).isCloseTo(0.90, within(EPS));
    var convertible = em.find(FundBondHolding.class,
        new FundBondHolding.Key(fund, issuer, SectorSleeve.CONVERTIBLE_BOND.getValue()));
    assertThat(convertible.getWeight()).isCloseTo(0.40, within(EPS));
    var recalculated = em.find(SecuritySectorProfile.class, fund);
    assertThat(recalculated.isRecomputePending()).isFalse();
    assertThat(recalculated.getContentHash()).isEqualTo(hash);

    sector.saveMarketClass("CH", mapper.createObjectNode().putNull("marketClass"));
    var overview = sector.getMarketClasses().getBody();
    assertThat(overview.marketClasses()).containsExactly(MarketClass.values());
    var swiss = overview.rows().getFirst();
    assertThat(swiss.countryCode()).isEqualTo("CH");
    assertThat(swiss.marketClass()).isNull();
    assertThat(swiss.bondIssuerCount()).isEqualTo(1);
    assertThat(swiss.bondWeight()).isCloseTo(1.3, within(EPS));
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
    var tenant = reports.getSectorAllocationByTenant(SATURDAY, true, true).getBody();
    assertTotal(tenant, 725 + foreignValue);
    assertThat(tenant.rows()).filteredOn(row -> row.macroGroup() == SectorMacroGroup.SENSITIVE).singleElement()
        .satisfies(row -> assertThat(row.amount()).isCloseTo(foreignValue, within(EPS)));
  }

  /**
   * The examples of the specification: a share, a direct bond and a bond fund of the same issuer sector (the share
   * stands in for Nvidia), a mixed fund split into its sleeves, and the positions that close the classification.
   */
  @Test
  @DisplayName("Asset class branches keep shares, bonds, bond funds and mixed fund sleeves apart in both scopes")
  void allocateByAssetclass() throws Exception {
    login();
    var share = securities.findByIsinAndCurrency("CH0038863350", "CHF");
    var bond = securities.findByIsinAndCurrency("CH0353945394", "CHF");
    var bondFund = securities.findByIsinAndCurrency("CH0226976816", "CHF");
    var mixed = securities.findByIsinAndCurrency("LU3254343414", "CHF");
    var shortFund = securities.findByIsinAndCurrency("LU0292106241", "CHF");
    var currencyFund = securities.findByIsinAndCurrency("CH1593447597", "CHF");
    var unpriced = securities.findByIsinAndCurrency("CH0008742519", "CHF");
    manual.saveEquitySector(share.getId(), EconomicSector.TECHNOLOGY, "Share of the example");
    manual.saveDistribution(bond.getId(), Map.of(EconomicSector.TECHNOLOGY, 1.0), "Issuer of the bond");
    manual
        .saveDistribution(bondFund.getId(),
            Map.of(EconomicSector.TECHNOLOGY, 0.2, EconomicSector.SOVEREIGN, 0.3, EconomicSector.GOVERNMENT_RELATED,
                0.2, EconomicSector.CORPORATE_UNSPECIFIED, 0.1, EconomicSector.UNCLASSIFIED, 0.2),
            "Bond fund of the example");
    manual.saveSleeveDistribution(mixed.getId(),
        Map.of(new WeightKey(SectorSleeve.EQUITIES, EconomicSector.TECHNOLOGY), 0.15,
            new WeightKey(SectorSleeve.EQUITIES, EconomicSector.INDUSTRIALS), 0.45,
            new WeightKey(SectorSleeve.FIXED_INCOME, EconomicSector.TECHNOLOGY), 0.06,
            new WeightKey(SectorSleeve.FIXED_INCOME, EconomicSector.SOVEREIGN), 0.24,
            new WeightKey(SectorSleeve.HELD, EconomicSector.NON_EQUITY), 0.1),
        "Mixed fund of the example");
    LocalDate friday = SATURDAY.minusDays(1);
    for (var security : List.of(share, bond, bondFund, mixed, shortFund, currencyFund)) {
      quote(security.getId(), friday, 100.0);
    }
    em.createNativeQuery("DELETE FROM historyquote WHERE id_securitycurrency = ?1 AND date <= ?2")
        .setParameter(1, unpriced.getId()).setParameter(2, SATURDAY).executeUpdate();

    if (em.find(TradingDaysPlus.class, TRADE_DATE) == null) {
      em.persist(new TradingDaysPlus(TRADE_DATE));
    }
    var plan = new TradingPlatformPlan();
    plan.setPlatformPlanNameByLanguage("Asset class branches", Language.ENGLISH);
    plan.setPlatformPlanNameByLanguage("Anlageklassen", Language.GERMAN);
    em.persist(plan);
    var example = portfolio("Example");
    var exampleCash = cash(example, "CHF");
    deposit(exampleCash, 1000.0);
    var exampleDepot = account(example, plan);
    buy(exampleDepot, exampleCash, share, 4.0, 9);
    buy(exampleDepot, exampleCash, bond, 1.0, 10);
    buy(exampleDepot, exampleCash, bondFund, 5.0, 11);
    var mixedPortfolio = portfolio("Mixed");
    var mixedCash = cash(mixedPortfolio, "CHF");
    deposit(mixedCash, 1100.0);
    buy(account(mixedPortfolio, plan), mixedCash, mixed, 10.0, 9);
    var other = portfolio("Other");
    var otherCash = cash(other, "CHF");
    deposit(otherCash, 400.0);
    var otherDepot = account(other, plan);
    buy(otherDepot, otherCash, shortFund, 1.0, 9);
    buy(otherDepot, otherCash, currencyFund, 1.0, 10);
    buy(otherDepot, otherCash, unpriced, 1.0, 11);
    var offset = portfolio("Offset");
    var offsetCash = cash(offset, "CHF");
    offsetCash.setBorrowingRate(0.0);
    buy(account(offset, plan), offsetCash, share, 1.0, 9);
    em.flush();
    em.clear();

    assertExample(example.getId(), share.getId(), bondFund.getId());
    assertMixedFund(mixedPortfolio.getId());
    assertClosingPositions(other.getId(), shortFund.getId(), unpriced.getName());
    assertOffsettingRows(offset.getId());
    assertTenantBranches();
  }

  /** The example of the specification: 400 share, 100 bond and 500 bond fund of a CHF 1000 portfolio. */
  private void assertExample(Integer idPortfolio, Integer idShare, Integer idBondFund) throws Exception {
    var report = allocation(idPortfolio, false);
    assertTotal(report, 1000);
    assertThat(report.rows()).extracting(RowDto::rowId).containsExactly("EQUITIES/SECTOR/TECHNOLOGY",
        "FIXED_INCOME/SECTOR/TECHNOLOGY", "FIXED_INCOME/SECTOR/SOVEREIGN", "FIXED_INCOME/SECTOR/GOVERNMENT_RELATED",
        "FIXED_INCOME/SECTOR/CORPORATE_UNSPECIFIED", "FIXED_INCOME/UNCLASSIFIED");
    assertLeaf(report, "EQUITIES/SECTOR/TECHNOLOGY", 400, 40, 100);
    assertLeaf(report, "FIXED_INCOME/SECTOR/TECHNOLOGY", 200, 20, 100.0 / 3);
    assertLeaf(report, "FIXED_INCOME/SECTOR/SOVEREIGN", 150, 15, 25);
    assertLeaf(report, "FIXED_INCOME/SECTOR/GOVERNMENT_RELATED", 100, 10, 100.0 / 6);
    assertLeaf(report, "FIXED_INCOME/SECTOR/CORPORATE_UNSPECIFIED", 50, 5, 100.0 / 12);
    assertLeaf(report, "FIXED_INCOME/UNCLASSIFIED", 100, 10, 100.0 / 6);
    assertThat(report.assetclassTotals()).extracting(AssetclassTotalDto::assetclassType)
        .containsExactly(AssetclassType.EQUITIES, AssetclassType.FIXED_INCOME);
    assertThat(report.assetclassTotals()).extracting(AssetclassTotalDto::amount).satisfiesExactly(
        amount -> assertThat(amount).isCloseTo(400, within(EPS)),
        amount -> assertThat(amount).isCloseTo(600, within(EPS)));

    var technology = leaf(report, "FIXED_INCOME/SECTOR/TECHNOLOGY");
    assertThat(technology.contributions()).hasSize(2).extracting(ContributionDto::amount)
        .allSatisfy(amount -> assertThat(amount).isCloseTo(100, within(EPS)));
    var shareRow = leaf(report, "EQUITIES/SECTOR/TECHNOLOGY").contributions().getFirst();
    assertThat(shareRow.idSecuritycurrency()).isEqualTo(idShare);
    assertThat(shareRow.profile().sectorAssignment()).isEqualTo(SectorAssignment.CANONICAL);
    assertThat(shareRow.profile().taxonomy()).isNull();
    assertThat(technology.contributions()).filteredOn(c -> c.idSecuritycurrency().equals(idBondFund)).singleElement()
        .satisfies(c -> assertThat(c.weight()).isCloseTo(0.2, within(EPS)));

    var coverage = report.coverage();
    assertThat(coverage.economic()).isCloseTo(60, within(EPS));
    assertThat(coverage.sovereign()).isCloseTo(15, within(EPS));
    assertThat(coverage.governmentRelated()).isCloseTo(10, within(EPS));
    assertThat(coverage.corporateUnspecified()).isCloseTo(5, within(EPS));
    assertThat(coverage.categoryEstimate()).isZero();
    assertThat(coverage.unclassified()).isCloseTo(10, within(EPS));
    assertThat(coverage.canonical()).isCloseTo(400.0 * 100 / 600, within(EPS));

    var macro = reports.getSectorAllocationByPortfolio(idPortfolio, SATURDAY, false, true).getBody();
    assertThat(macro.coverage()).isEqualTo(coverage);
    assertThat(macro.rows()).extracting(RowDto::rowId).containsExactly("EQUITIES/MACRO_GROUP/SENSITIVE",
        "FIXED_INCOME/MACRO_GROUP/SENSITIVE", "FIXED_INCOME/SECTOR/SOVEREIGN", "FIXED_INCOME/SECTOR/GOVERNMENT_RELATED",
        "FIXED_INCOME/SECTOR/CORPORATE_UNSPECIFIED", "FIXED_INCOME/UNCLASSIFIED");
    assertThat(leaf(macro, "FIXED_INCOME/MACRO_GROUP/SENSITIVE").contributions()).extracting(ContributionDto::sector)
        .containsOnly(EconomicSector.TECHNOLOGY);

    LookThroughDto companies = reports.getLookThroughByPortfolio(idPortfolio, SATURDAY, false).getBody();
    assertThat(companies.companies().stream().mapToDouble(c -> c.amount()).sum()).isCloseTo(400, within(EPS));
    assertThat(companies.closingRows()).filteredOn(row -> row.rowType() == ReportRowType.NOT_IDENTIFIED).singleElement()
        .satisfies(row -> {
          assertThat(row.assetclassType()).isEqualTo(AssetclassType.FIXED_INCOME);
          assertThat(row.amount()).isCloseTo(100, within(EPS));
        });
    assertThat(companies.closingRows()).filteredOn(row -> row.rowType() == ReportRowType.FUND_REMAINDER).singleElement()
        .satisfies(row -> {
          assertThat(row.assetclassType()).isEqualTo(AssetclassType.FIXED_INCOME);
          assertThat(row.amount()).isCloseTo(500, within(EPS));
        });
    assertThat(LookThroughCalculator.summedRows(companies)).isCloseTo(1000, within(EPS));
    assertThat(LookThroughCalculator.summedTotalRows(companies)).isCloseTo(1000, within(EPS));

    var before = reports.getCountriesByPortfolio(idPortfolio, SATURDAY, false).getBody();
    assertThat(before.rows()).filteredOn(r -> "CH".equals(r.countryCode())).isNotEmpty()
        .allMatch(r -> r.marketClass() == MarketClass.DEVELOPED);
    sector.saveMarketClass("CH", mapper.createObjectNode().put("marketClass", "FRONTIER"));
    var after = reports.getCountriesByPortfolio(idPortfolio, SATURDAY, false).getBody();
    assertThat(after.rows()).filteredOn(r -> "CH".equals(r.countryCode())).isNotEmpty()
        .allMatch(r -> r.marketClass() == MarketClass.FRONTIER);
    assertThat(after.denominator()).isEqualTo(before.denominator());
  }

  /** A mixed fund of CHF 1000 with 60 % equities, 30 % bonds and 10 % fund cash; cash accounts change nothing. */
  private void assertMixedFund(Integer idPortfolio) throws Exception {
    var invested = allocation(idPortfolio, false);
    var withCash = allocation(idPortfolio, true);
    assertTotal(invested, 1000);
    assertTotal(withCash, 1100);
    var expected = Map.of("EQUITIES/SECTOR/TECHNOLOGY", 150.0, "EQUITIES/SECTOR/INDUSTRIALS", 450.0,
        "FIXED_INCOME/SECTOR/TECHNOLOGY", 60.0, "FIXED_INCOME/SECTOR/SOVEREIGN", 240.0, "MULTI_ASSET/NON_EQUITY",
        100.0);
    assertThat(invested.rows()).extracting(RowDto::rowId).containsExactly("EQUITIES/SECTOR/INDUSTRIALS",
        "EQUITIES/SECTOR/TECHNOLOGY", "FIXED_INCOME/SECTOR/TECHNOLOGY", "FIXED_INCOME/SECTOR/SOVEREIGN",
        "MULTI_ASSET/NON_EQUITY");
    expected.forEach((rowId, amount) -> {
      assertThat(leaf(invested, rowId).amount()).isCloseTo(amount, within(EPS));
      assertThat(leaf(withCash, rowId).amount()).isCloseTo(amount, within(EPS));
    });
    assertThat(leaf(withCash, "CURRENCY_CASH/CASH").amount()).isCloseTo(100, within(EPS));
    assertThat(leaf(invested, "EQUITIES/SECTOR/TECHNOLOGY").percentageOfAssetclass()).isCloseTo(25, within(EPS));
    assertThat(leaf(invested, "FIXED_INCOME/SECTOR/TECHNOLOGY").percentageOfAssetclass()).isCloseTo(20, within(EPS));
  }

  /** Negative leverage, a currency-pair fund outside the classification and a position without a price. */
  private void assertClosingPositions(Integer idPortfolio, Integer idShortFund, String unpricedName) throws Exception {
    var report = allocation(idPortfolio, false);
    var original = reports.getSecurityGroupByAssetclassWithCashReportByPortfolio(idPortfolio, false, SATURDAY)
        .getBody();
    double securitiesTotal = original.securityPositionGroupSummaryList.stream()
        .flatMap(g -> g.securityPositionSummaryList.stream()).filter(p -> p.getSecurity().getId() > 0)
        .mapToDouble(p -> p.accountValueSecurityMC).sum();
    assertTotal(report, securitiesTotal);
    assertThat(leaf(report, "EQUITIES/UNCLASSIFIED").contributions())
        .filteredOn(c -> c.idSecuritycurrency().equals(idShortFund)).singleElement()
        .satisfies(c -> assertThat(c.amount()).isCloseTo(-100, within(EPS)));
    assertThat(leaf(report, "EQUITIES/LEVERAGE_RESIDUAL").amount()).isCloseTo(200, within(EPS));
    assertChartSides(report);
    double unclassified = leaf(report, "EQUITIES/UNCLASSIFIED").amount();
    assertThat(unclassified).isNegative();
    assertThat(report.assetclassTotals()).filteredOn(t -> t.assetclassType() == AssetclassType.EQUITIES).singleElement()
        .satisfies(equities -> {
          assertThat(equities.negativeAmount()).isCloseTo(unclassified, within(EPS));
          assertThat(equities.leverageResidual()).isCloseTo(200, within(EPS));
        });
    var outside = leaf(report, "CURRENCY_PAIR/OUTSIDE_CLASSIFICATION");
    assertThat(outside.amount()).isCloseTo(100, within(EPS));
    assertThat(outside.contributions()).singleElement().satisfies(c -> {
      assertThat(c.leverageFactor()).isEqualTo(1.0);
      assertThat(c.profile()).isNull();
    });
    assertThat(report.rows()).noneMatch(
        row -> row.assetclassType() == AssetclassType.CURRENCY_PAIR && row.rowType() == ReportRowType.UNCLASSIFIED);
    assertThat(report.sectorInfo().priceMissing().count()).isEqualTo(1);
    assertThat(report.sectorInfo().priceMissing().names()).containsExactly(unpricedName);
  }

  /**
   * The sides of treemap and sunburst: per class the positive and the negative leaves without the leverage residual,
   * which is kept apart, and together the three parts give the class total and the denominator.
   */
  private static void assertChartSides(SectorAllocationDto report) {
    for (var total : report.assetclassTotals()) {
      var leaves = report.rows().stream().filter(row -> row.assetclassType() == total.assetclassType()).toList();
      double residual = leaves.stream().filter(row -> row.rowType() == ReportRowType.LEVERAGE_RESIDUAL)
          .mapToDouble(RowDto::amount).sum();
      var exposures = leaves.stream().filter(row -> row.rowType() != ReportRowType.LEVERAGE_RESIDUAL).toList();
      assertThat(total.positiveAmount())
          .isCloseTo(exposures.stream().mapToDouble(RowDto::amount).filter(a -> a > 0).sum(), within(EPS));
      assertThat(total.negativeAmount())
          .isCloseTo(exposures.stream().mapToDouble(RowDto::amount).filter(a -> a < 0).sum(), within(EPS));
      assertThat(total.leverageResidual()).isCloseTo(residual, within(EPS));
      assertThat(total.positiveAmount() + total.negativeAmount() + total.leverageResidual()).isCloseTo(total.amount(),
          within(EPS));
    }
    assertThat(report.positiveTotal() + report.negativeTotal() + report.leverageResidual())
        .isCloseTo(report.denominator(), within(EPS));
  }

  /** A security financed by an overdraft: the rows keep their amounts while every percentage becomes undefined. */
  private void assertOffsettingRows(Integer idPortfolio) throws Exception {
    var report = allocation(idPortfolio, true);
    assertTotal(report, 0);
    assertThat(leaf(report, "EQUITIES/SECTOR/TECHNOLOGY").amount()).isCloseTo(100, within(EPS));
    assertThat(leaf(report, "CURRENCY_CASH/CASH").amount()).isCloseTo(-100, within(EPS));
    assertChartSides(report);
    assertThat(report.negativeTotal()).isCloseTo(-100, within(EPS));
    assertThat(report.rows()).extracting(RowDto::percentage).containsOnlyNulls();
    assertThat(report.assetclassTotals()).extracting(AssetclassTotalDto::percentage).containsOnlyNulls();
    assertThat(leaf(report, "EQUITIES/SECTOR/TECHNOLOGY").percentageOfAssetclass()).isCloseTo(100, within(EPS));
    assertThat(leaf(report, "CURRENCY_CASH/CASH").percentageOfAssetclass()).isNull();
  }

  /** The tenant combines the same branches of all portfolios. */
  private void assertTenantBranches() throws Exception {
    var tenant = reports.getSectorAllocationByTenant(SATURDAY, false, false).getBody();
    assertThat(tenant.rows().stream().mapToDouble(RowDto::amount).sum()).isCloseTo(tenant.denominator(), within(EPS));
    assertThat(tenant.assetclassTotals().stream().mapToDouble(AssetclassTotalDto::amount).sum())
        .isCloseTo(tenant.denominator(), within(EPS));
    assertThat(leaf(tenant, "EQUITIES/SECTOR/TECHNOLOGY").amount()).isCloseTo(400 + 100 + 150, within(EPS));
    assertThat(leaf(tenant, "FIXED_INCOME/SECTOR/TECHNOLOGY").amount()).isCloseTo(100 + 100 + 60, within(EPS));
    assertThat(leaf(tenant, "FIXED_INCOME/SECTOR/SOVEREIGN").amount()).isCloseTo(150 + 240, within(EPS));
    assertThat(tenant.rows()).extracting(RowDto::rowId).doesNotHaveDuplicates();
  }

  /**
   * A long equity CFD, a short commodity CFD, an unproxied CFD and a Forex position. The two proxies are published only
   * after their replication is physical, because a later change would drop a profile that is not protected.
   */
  @Test
  @DisplayName("A CFD contributes its signed notional through the proxy and Forex stays at its account value")
  void marginExposure() throws Exception {
    login();
    var share = securities.findByIsinAndCurrency("CH0038863350", "CHF");
    var etf = securities.findByIsinAndCurrency("CH0237935652", "CHF");
    configuration.setReplication(share.getId(), Replication.PHYSICAL, null);
    manual.saveEquitySector(share.getId(), EconomicSector.TECHNOLOGY, "Share proxy");
    configuration.setReplication(etf.getId(), Replication.PHYSICAL, null);
    manual.saveDistribution(etf.getId(), Map.of(EconomicSector.TECHNOLOGY, 0.5, EconomicSector.ENERGY, 0.5),
        "ETF proxy");

    var exchange = share.getStockexchange();
    var equities = assetClass(AssetclassType.EQUITIES, SpecialInvestmentInstruments.CFD, "Aktien CFD", "Equity CFD");
    var commodities = assetClass(AssetclassType.COMMODITIES, SpecialInvestmentInstruments.CFD, "Rohstoff CFD",
        "Commodity CFD");
    var currencies = assetClass(AssetclassType.CURRENCY_PAIR, SpecialInvestmentInstruments.FOREX, "Devisen", "Forex");
    var longCfd = marginSecurity("Long equity CFD", equities, exchange);
    var shortCfd = marginSecurity("Short commodity CFD", commodities, exchange);
    var plainCfd = marginSecurity("Unproxied equity CFD", equities, exchange);
    var forex = marginSecurity("Forex pair", currencies, exchange);
    em.flush();

    if (em.find(TradingDaysPlus.class, TRADE_DATE) == null) {
      em.persist(new TradingDaysPlus(TRADE_DATE));
    }
    var plan = new TradingPlatformPlan();
    plan.setPlatformPlanNameByLanguage("Margin exposure", Language.ENGLISH);
    plan.setPlatformPlanNameByLanguage("Margin-Engagement", Language.GERMAN);
    em.persist(plan);
    var held = portfolio("Margin");
    var cash = cash(held, "CHF");
    deposit(cash, 10000.0);
    var depot = account(held, plan);
    margin(depot, cash, longCfd, TransactionType.ACCUMULATE, 10.0, 100.0, 9);
    margin(depot, cash, shortCfd, TransactionType.REDUCE, 4.0, 100.0, 10);
    margin(depot, cash, plainCfd, TransactionType.ACCUMULATE, 2.0, 100.0, 11);
    margin(depot, cash, forex, TransactionType.ACCUMULATE, 1.0, 100.0, 12);
    LocalDate friday = SATURDAY.minusDays(1);
    quote(longCfd.getId(), friday, 110.0);
    quote(shortCfd.getId(), friday, 90.0);
    quote(plainCfd.getId(), friday, 105.0);
    quote(forex.getId(), friday, 101.0);
    configuration.setProxy(longCfd.getId(), share.getId());
    configuration.setProxy(shortCfd.getId(), etf.getId());
    em.flush();
    em.clear();

    assertMarginExposure(held.getId(), longCfd.getId(), shortCfd.getId(), plainCfd.getId(), forex.getId());
  }

  /** 151 CHF of account value: 110 equities, 40 commodities and 1 Forex. */
  private void assertMarginExposure(Integer idPortfolio, Integer idLong, Integer idShort, Integer idPlain,
      Integer idForex) throws Exception {
    var report = allocation(idPortfolio, false);
    assertTotal(report, 151);
    assertThat(report.rows()).extracting(RowDto::rowId).containsExactly("EQUITIES/SECTOR/TECHNOLOGY",
        "EQUITIES/UNCLASSIFIED", "EQUITIES/LEVERAGE_RESIDUAL", "COMMODITIES/SECTOR/ENERGY",
        "COMMODITIES/SECTOR/TECHNOLOGY", "COMMODITIES/LEVERAGE_RESIDUAL", "CURRENCY_PAIR/OUTSIDE_CLASSIFICATION");
    assertThat(report.assetclassTotals()).extracting(AssetclassTotalDto::assetclassType)
        .containsExactly(AssetclassType.EQUITIES, AssetclassType.COMMODITIES, AssetclassType.CURRENCY_PAIR);
    assertThat(report.assetclassTotals()).extracting(AssetclassTotalDto::amount).satisfiesExactly(
        amount -> assertThat(amount).isCloseTo(110, within(EPS)),
        amount -> assertThat(amount).isCloseTo(40, within(EPS)),
        amount -> assertThat(amount).isCloseTo(1, within(EPS)));
    assertThat(report.assetclassTotals().stream().mapToDouble(AssetclassTotalDto::amount).sum()).isCloseTo(151,
        within(EPS));

    assertContribution(report, "EQUITIES/SECTOR/TECHNOLOGY", idLong, 100, 1, 1100, 1.0, 1100);
    assertContribution(report, "EQUITIES/UNCLASSIFIED", idPlain, 10, 1, 210, 1.0, 210);
    assertContribution(report, "EQUITIES/LEVERAGE_RESIDUAL", idLong, 100, 1, 1100, null, -1000);
    assertContribution(report, "EQUITIES/LEVERAGE_RESIDUAL", idPlain, 10, 1, 210, null, -200);
    assertContribution(report, "COMMODITIES/SECTOR/TECHNOLOGY", idShort, 40, 1, -360, 0.5, -180);
    assertContribution(report, "COMMODITIES/SECTOR/ENERGY", idShort, 40, 1, -360, 0.5, -180);
    assertContribution(report, "COMMODITIES/LEVERAGE_RESIDUAL", idShort, 40, 1, -360, null, 400);
    assertContribution(report, "CURRENCY_PAIR/OUTSIDE_CLASSIFICATION", idForex, 1, 1, 1, null, 1);
  }

  private Assetclass assetClass(AssetclassType category, SpecialInvestmentInstruments instrument, String de,
      String en) {
    var found = assetclasses.findByCategoryTypeAndSpecialInvestmentInstrument(category.getValue(),
        instrument.getValue());
    if (!found.isEmpty()) {
      return found.getFirst();
    }
    var created = new Assetclass(category, instrument, de, en);
    em.persist(created);
    return created;
  }

  private Security marginSecurity(String name, Assetclass assetClass, Stockexchange exchange) {
    var security = new Security(name, "CHF", assetClass, exchange, LocalDate.of(2000, 1, 3), LocalDate.of(2099, 12, 31),
        DistributionFrequency.DF_NONE, null, null);
    security.setLeverageFactor(1f);
    security.setFullLoadTimestamp(LocalDateTime.of(2024, 1, 1, 0, 0));
    em.persist(security);
    return security;
  }

  /** An opening margin trade. The cash amount is zero because only costs move the cash account. */
  private void margin(Securityaccount depot, Cashaccount cash, Security security, TransactionType type, double units,
      double quotation, int hour) throws Exception {
    var trade = new Transaction(depot.getId(), cash, security, 0.0, units, quotation, type, 0.0, 0.0, null,
        TRADE_DATE.atTime(hour, 0), null, null, null, null);
    trade.setAssetInvestmentValue2(1.0);
    trade.setSecurityRisk(units * quotation * (type == TransactionType.ACCUMULATE ? 1.0 : -1.0));
    trade.setIdTenant(idTenant);
    transactions.saveOnlyAttributes(trade, null, null);
  }

  private static void assertContribution(SectorAllocationDto report, String rowId, Integer id, double accountValue,
      double leverage, double exposure, Double weight, double amount) {
    var row = leaf(report, rowId).contributions().stream().filter(c -> c.idSecuritycurrency().equals(id)).findFirst()
        .orElseThrow();
    assertThat(row.accountValueSecurityMC()).isCloseTo(accountValue, within(EPS));
    assertThat(row.leverageFactor()).isCloseTo(leverage, within(EPS));
    assertThat(row.exposure()).isCloseTo(exposure, within(EPS));
    if (weight == null) {
      assertThat(row.weight()).isNull();
    } else {
      assertThat(row.weight()).isCloseTo(weight, within(EPS));
    }
    assertThat(row.amount()).isCloseTo(amount, within(EPS));
  }

  private void login() {
    User user = new User(idTenant);
    user.setIdUser(0);
    user.setLocaleStr("de-CH");
    user.setRoles(List.of(new Role(Role.ROLE_ADMIN)));
    var authentication = new UsernamePasswordAuthenticationToken("sector", "",
        List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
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
    return reports.getSectorAllocationByPortfolio(idPortfolio, SATURDAY, includeCash, false).getBody();
  }

  private static RowDto leaf(SectorAllocationDto report, String rowId) {
    return report.rows().stream().filter(row -> row.rowId().equals(rowId)).findFirst().orElseThrow();
  }

  private static void assertLeaf(SectorAllocationDto report, String rowId, double amount, double percentage,
      double percentageOfAssetclass) {
    var row = leaf(report, rowId);
    assertThat(row.amount()).isCloseTo(amount, within(EPS));
    assertThat(row.percentage()).isCloseTo(percentage, within(EPS));
    assertThat(row.percentageOfAssetclass()).isCloseTo(percentageOfAssetclass, within(EPS));
  }

  private static RowDto sector(SectorAllocationDto report, EconomicSector sector) {
    return report.rows().stream().filter(row -> row.sector() == sector).findFirst().orElseThrow();
  }

  private static void assertTotal(SectorAllocationDto report, double expected) {
    assertThat(report.denominator()).isCloseTo(expected, within(EPS));
    assertThat(report.rows().stream().mapToDouble(RowDto::amount).sum()).isCloseTo(expected, within(EPS));
  }
}
