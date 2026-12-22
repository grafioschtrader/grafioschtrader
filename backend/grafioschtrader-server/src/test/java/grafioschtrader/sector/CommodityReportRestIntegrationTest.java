package grafioschtrader.sector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.security.UserAuthentication;
import grafiosch.types.Language;
import grafioschtrader.dto.sector.SectorAdminDto.MappingDto;
import grafioschtrader.dto.sector.SectorPanelRequest.CommodityDistribution;
import grafioschtrader.dto.sector.SectorPanelRequest.CommodityWeightEntry;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.reportviews.securityaccount.CommodityStructureDto;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.rest.SectorResource;
import grafioschtrader.rest.SecurityaccountResource;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;
import grafioschtrader.types.DistributionFrequency;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.ReportRowType;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/**
 * Stage 3 REST integration tests for tenant/portfolio commodity structure, manual commodity distribution and mapping.
 */
@GTIntegrationTestContext
@TestPropertySource(properties = { "gt.use.sector=true", "gt.sector.sources=", "gt.sector.load.cron=-",
    "g.background.worker.enabled=false", "gt.startup.price.update.task=false" })
@Transactional
class CommodityReportRestIntegrationTest {

  private static final LocalDate VALUATION_DATE = LocalDate.of(2024, 1, 5);
  private static final double EPS = 1e-6;

  @PersistenceContext
  private EntityManager em;
  @Autowired
  private SecurityaccountResource reports;
  @Autowired
  private SectorResource sectorResource;
  @Autowired
  private TransactionJpaRepository transactions;

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("REST endpoints serve tenant/portfolio commodity structure, manual commodity distribution and admin mapping")
  void commodityRestEndpointsEndToEnd() throws Exception {
    User admin = createUser("CmdRestAdmin", true);
    login(admin);

    Security goldEtf = createCommoditySecurity("Gold Basket ETF", SpecialInvestmentInstruments.ETF);
    Security energyEtf = createCommoditySecurity("Brent Futures ETF", SpecialInvestmentInstruments.ETF);

    // 1. Save manual commodity distributions via SectorResource PUT /{id}/commoditydistribution.
    var goldPanelResponse = sectorResource.saveCommodityDistribution(goldEtf.getId(),
        new CommodityDistribution(
            List.of(new CommodityWeightEntry(CommodityGroup.PRECIOUS_METALS, CommodityType.GOLD, 0.75),
                new CommodityWeightEntry(CommodityGroup.PRECIOUS_METALS, CommodityType.OTHER, 0.25)),
            "Gold + other precious metals"));
    assertThat(goldPanelResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(goldPanelResponse.getBody()).isNotNull();
    assertThat(goldPanelResponse.getBody().commodityWeights()).hasSize(2);
    assertThat(goldPanelResponse.getBody().permissions().editCommodityDistribution()).isTrue();
    assertThat(goldPanelResponse.getBody().permissions().distribution()).isFalse();

    var energyPanelResponse = sectorResource.saveCommodityDistribution(energyEtf.getId(),
        new CommodityDistribution(
            List.of(new CommodityWeightEntry(CommodityGroup.ENERGY, CommodityType.BRENT_CRUDE, 0.90),
                new CommodityWeightEntry(CommodityGroup.NON_COMMODITY, CommodityType.OTHER, 0.10)),
            "Brent futures plus cash collateral"));
    assertThat(energyPanelResponse.getStatusCode()).isEqualTo(HttpStatus.OK);

    // 2. Save a commodity admin mapping via SectorResource PUT /admin/mapping and verify overview lists commodity
    // enums.
    var mappingResponse = sectorResource.saveMapping(new MappingDto(SectorSource.EXTRA_ETF,
        CommodityMappings.GROUP_DATASET, "  Edelmetalle  Extra ", CommodityGroup.PRECIOUS_METALS.name(), null));
    assertThat(mappingResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(mappingResponse.getBody().providerKey()).isEqualTo("edelmetalle extra");

    var overview = sectorResource.getMappings().getBody();
    assertThat(overview).isNotNull();
    assertThat(overview.commodityGroups()).contains(CommodityGroup.PRECIOUS_METALS, CommodityGroup.NON_COMMODITY);
    assertThat(overview.commodityTypes()).contains(CommodityType.GOLD, CommodityType.BRENT_CRUDE)
        .doesNotContain(CommodityType.OTHER);

    // 3. Create two portfolios under the tenant and buy 1000 CHF of goldEtf in portfolio 1, 500 CHF of energyEtf in
    // portfolio 2.
    Portfolio p1 = createPortfolioWithPurchase(admin, "Metals Portfolio", goldEtf, 10.0, 100.0);
    Portfolio p2 = createPortfolioWithPurchase(admin, "Energy Portfolio", energyEtf, 5.0, 100.0);
    em.flush();
    em.clear();

    // 4. Tenant detail commodity structure (1500 CHF total).
    var tenantDetailResp = reports.getCommodityStructureByTenant(VALUATION_DATE, false);
    assertThat(tenantDetailResp.getStatusCode()).isEqualTo(HttpStatus.OK);
    CommodityStructureDto tenantDetail = tenantDetailResp.getBody();
    assertThat(tenantDetail).isNotNull();
    assertThat(tenantDetail.currency()).isEqualTo("CHF");
    assertThat(tenantDetail.groupOnly()).isFalse();
    assertThat(tenantDetail.denominator()).isCloseTo(1500.0, within(EPS));
    assertThat(CommodityStructureCalculator.summedRows(tenantDetail)).isCloseTo(1500.0, within(EPS));
    assertThat(tenantDetail.groupTotals()).hasSize(2);
    assertThat(tenantDetail.groupCoverage()).isCloseTo(1450.0 * 100.0 / 1500.0, within(EPS));
    assertThat(tenantDetail.typeCoverage()).isCloseTo(1200.0 * 100.0 / 1500.0, within(EPS));
    assertThat(tenantDetail.nonCommodityShare()).isCloseTo(50.0 * 100.0 / 1500.0, within(EPS));

    // 5. Tenant groupOnly commodity structure.
    CommodityStructureDto tenantGrouped = reports.getCommodityStructureByTenant(VALUATION_DATE, true).getBody();
    assertThat(tenantGrouped).isNotNull();
    assertThat(tenantGrouped.groupOnly()).isTrue();
    assertThat(tenantGrouped.rows()).extracting(r -> r.rowType()).containsExactly(ReportRowType.COMMODITY_GROUP,
        ReportRowType.COMMODITY_GROUP, ReportRowType.NON_COMMODITY);

    // 6. Portfolio-scoped commodity structure (only p1 -> 1000 CHF, only PRECIOUS_METALS).
    CommodityStructureDto portfolio1 = reports
        .getCommodityStructureByPortfolio(p1.getIdPortfolio(), VALUATION_DATE, false).getBody();
    assertThat(portfolio1).isNotNull();
    assertThat(portfolio1.denominator()).isCloseTo(1000.0, within(EPS));
    assertThat(portfolio1.groupTotals()).singleElement()
        .satisfies(g -> assertThat(g.commodityGroup()).isEqualTo(CommodityGroup.PRECIOUS_METALS));
    assertThat(portfolio1.nonCommodityShare()).isCloseTo(0.0, within(EPS));

    CommodityStructureDto portfolio2 = reports
        .getCommodityStructureByPortfolio(p2.getIdPortfolio(), VALUATION_DATE, false).getBody();
    assertThat(portfolio2).isNotNull();
    assertThat(portfolio2.denominator()).isCloseTo(500.0, within(EPS));
    assertThat(portfolio2.nonCommodityShare()).isCloseTo(10.0, within(EPS));
  }

  private User createUser(String name, boolean administrator) {
    var tenant = new Tenant(name, "CHF", 0, TenantKindType.MAIN, false);
    em.persist(tenant);
    var user = new User(name + "@test.local", "unused", name, "en", 0);
    user.setIdTenant(tenant.getId());
    var role = em.createQuery("SELECT r FROM Role r WHERE r.rolename = :name", Role.class)
        .setParameter("name", administrator ? Role.ROLE_ADMIN : Role.ROLE_USER).getSingleResult();
    user.setRoles(List.of(role));
    em.persist(user);
    em.flush();
    return user;
  }

  private static void login(User user) {
    SecurityContextHolder.getContext().setAuthentication(new UserAuthentication(user));
  }

  private Security createCommoditySecurity(String name, SpecialInvestmentInstruments instrument) {
    Assetclass assetclass = em
        .createQuery("SELECT a FROM Assetclass a WHERE a.categoryType = :cat AND a.specialInvestmentInstrument = :inst",
            Assetclass.class)
        .setParameter("cat", AssetclassType.COMMODITIES.getValue()).setParameter("inst", instrument.getValue())
        .setMaxResults(1).getResultStream().findFirst().orElseGet(() -> {
          var created = new Assetclass(AssetclassType.COMMODITIES, "Test Commodity " + instrument, instrument,
              Language.ENGLISH);
          created.getSubCategoryNLS().addText(Language.GERMAN.getKey(), "Test Rohstoff " + instrument);
          em.persist(created);
          em.flush();
          return created;
        });
    var exchange = em.createQuery("SELECT e FROM Stockexchange e", Stockexchange.class).setMaxResults(1)
        .getSingleResult();
    var security = new Security(name, "CHF", assetclass, exchange, LocalDate.of(2020, 1, 1), LocalDate.of(2099, 12, 31),
        DistributionFrequency.DF_NONE, null, null);
    security.setLeverageFactor(1.0f);
    em.persist(security);
    em.persist(new Historyquote(security.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, VALUATION_DATE, 100.0));
    em.flush();
    return security;
  }

  private Portfolio createPortfolioWithPurchase(User user, String portfolioName, Security security, double units,
      double price) throws Exception {
    Integer tenantId = user.getIdTenant();
    var portfolio = new Portfolio(tenantId, portfolioName, "CHF");
    em.persist(portfolio);
    var cash = new Cashaccount(portfolioName + " Cash", 0.0, "CHF", portfolio);
    cash.setIdTenant(tenantId);
    em.persist(cash);
    var plan = em.createQuery("SELECT p FROM TradingPlatformPlan p", TradingPlatformPlan.class).setMaxResults(1)
        .getSingleResult();
    var account = new Securityaccount(portfolioName + " Depot", portfolio);
    account.setIdTenant(tenantId);
    account.setTradingPlatformPlan(plan);
    em.persist(account);
    em.flush();
    var deposit = new Transaction(cash, 10000.0, TransactionType.DEPOSIT, VALUATION_DATE.minusDays(2).atTime(8, 0));
    deposit.setIdTenant(tenantId);
    transactions.saveOnlyAttributes(deposit, null, null);
    LocalDateTime tradeTime = VALUATION_DATE.minusDays(1).atTime(10, 0);
    var buy = new Transaction(account.getId(), cash, security, -units * price, units, price, TransactionType.ACCUMULATE,
        0.0, 0.0, null, tradeTime, null, null, null, false);
    buy.setIdTenant(tenantId);
    transactions.saveOnlyAttributes(buy, null, null);
    return portfolio;
  }
}
