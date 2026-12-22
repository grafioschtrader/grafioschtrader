package grafioschtrader.sector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.LimitEntityTransactionException;
import grafiosch.repository.UserEntityChangeCountJpaRepository;
import grafiosch.service.DailyLimitService;
import grafiosch.types.OperationType;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorWeight;
import grafioschtrader.entities.Tenant;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueObservationJpaRepository;
import grafioschtrader.repository.FundHoldingJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.repository.SecuritySectorWeightJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.sector.LookThroughCalculator.Composition;
import grafioschtrader.sector.LookThroughCalculator.Position;
import grafioschtrader.sector.LookThroughCalculator.PositionKind;
import grafioschtrader.sector.SectorCalculation.Distribution;
import grafioschtrader.sector.SectorCalculation.Holding;
import grafioschtrader.sector.SectorCalculation.Weight;
import grafioschtrader.sector.SectorCalculation.WeightKey;
import grafioschtrader.sector.SectorPublicationPolicy.Decision;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorQuality;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.TenantKindType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** Exercises real imports, direct bonds, sleeves and limits without a network source. */
@GTIntegrationTestContext
@TestPropertySource(properties = { "gt.use.sector=true", "gt.sector.sources=", "g.background.worker.enabled=false",
    "gt.startup.price.update.task=false" })
@Transactional
class SectorManualServiceTest {
  private static final String HEADER = "as_of;isin;exchange;ticker;name;weight;asset_class;sector\n";
  private static final String ISIN = "CH0012032048";

  @PersistenceContext
  private EntityManager em;
  @Autowired
  private SectorManualService manual;
  @Autowired
  private SectorAdminService admin;
  @Autowired
  private SectorConfigService configuration;
  @Autowired
  private SectorPanelService panels;
  @Autowired
  private SectorProfileStore store;
  @Autowired
  private SectorReportDataService reportData;
  @Autowired
  private SectorAccessService access;
  @Autowired
  private EquityIssueService resolver;
  @Autowired
  private EquityIssueJpaRepository issues;
  @Autowired
  private EquityIssueObservationJpaRepository observations;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private SecuritySectorConfigJpaRepository configs;
  @Autowired
  private SecuritySectorProfileJpaRepository profiles;
  @Autowired
  private SecuritySectorWeightJpaRepository weights;
  @Autowired
  private FundHoldingJpaRepository holdings;
  @Autowired
  private DailyLimitService limits;
  @Autowired
  private UserEntityChangeCountJpaRepository counters;

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Unconfirmed funds without an exchange rate sort after funds with a zero holding value")
  void replicationCandidatesWithoutExchangeRateSortLast() {
    loginAdmin(tenant("Replication Admin"));
    var foreign = security(null, "A Foreign ETF", AssetclassType.EQUITIES, SpecialInvestmentInstruments.ETF, null);
    foreign.setCurrency("XTS"); // ISO test currency without a CHF exchange rate
    var domestic = security(null, "Z Domestic ETF", AssetclassType.EQUITIES, SpecialInvestmentInstruments.ETF, null);
    var ids = List.of(foreign.getId(), domestic.getId());
    for (var id : ids) {
      manual.importHoldings(id, file("Example", "ENERGY"), "Fund statement");
    }
    em.flush();

    assertThat(admin.replicationCandidates("CHF")).filteredOn(row -> ids.contains(row.idSecuritycurrency()))
        .extracting(row -> row.idSecuritycurrency(), row -> row.heldValue())
        .containsExactly(tuple(domestic.getId(), 0.0), tuple(foreign.getId(), null));
  }

  @Test
  @DisplayName("Private names and fallback sectors never change another tenant's holdings or public observations")
  void privateHoldingsStayWithTheirFund() {
    var publicRow = new RawPosition(ISIN, null, null, "Public name", null, "EQUITY", "HEALTH_CARE", 100, null);
    resolver.resolveHoldings(SectorSource.HOLDINGS_FILE, List.of(publicRow), LocalDate.of(2026, 1, 1), false);
    Integer tenantB = tenant("Sector B");
    Integer fundB = privateSecurity(tenantB, "Fund B");
    login(tenantB);
    manual.importHoldings(fundB, file("Private B", "TECHNOLOGY"), "B statement");

    Integer tenantA = tenant("Sector A");
    Integer fundA = privateSecurity(tenantA, "Fund A");
    login(tenantA);
    assertThat(access.canRead(fundB)).isFalse();
    manual.saveDistribution(fundA, Map.of(EconomicSector.ENERGY, 1.0), "Initial allocation");
    assertThat(profiles.findById(fundA).orElseThrow().getSource()).isEqualTo(SectorSource.MANUAL);
    manual.importHoldings(fundA, file("Private A", "ENERGY"), "A statement");
    em.flush();
    em.clear();
    assertThat(holdings.findByIdSecuritycurrency(fundA)).allSatisfy(row -> {
      assertThat(row.getFileName()).isEqualTo("Private A");
      assertThat(row.getFileSector()).isEqualTo(EconomicSector.ENERGY);
    });
    assertThat(weights.findByIdSecuritycurrency(fundA)).extracting(SecuritySectorWeight::getSector)
        .containsExactlyInAnyOrder(EconomicSector.HEALTH_CARE, EconomicSector.ENERGY);
    login(tenantB);
    assertThat(access.canRead(fundA)).isFalse();
    assertThat(access.canRead(fundB)).isTrue();
    assertThat(weights.findByIdSecuritycurrency(fundB)).extracting(SecuritySectorWeight::getSector)
        .containsExactlyInAnyOrder(EconomicSector.HEALTH_CARE, EconomicSector.TECHNOLOGY);
    var shared = issues.findByIsin("CH0038863350").orElseThrow();
    assertThat(shared.getName()).isNull();
    assertThat(shared.getSector()).isNull();
    assertThat(observations.findByIdEquityIssue(shared.getIdEquityIssue())).isEmpty();

    em.remove(em.find(Security.class, fundA));
    em.flush();
    em.clear();
    resolver.deleteUnreferenced();
    assertThat(holdings.findByIdSecuritycurrency(fundA)).isEmpty();
    assertThat(holdings.findByIdSecuritycurrency(fundB)).hasSize(2)
        .allSatisfy(row -> assertThat(row.getFileName()).isEqualTo("Private B"));
    var issue = issues.findByIsin(ISIN).orElseThrow();
    assertThat(issue.getName()).isEqualTo("Public name");
    assertThat(issue.getSector()).isEqualTo(EconomicSector.HEALTH_CARE);
    assertThat(observations.findByIdEquityIssue(issue.getIdEquityIssue())).hasSize(1);
  }

  @Test
  @DisplayName("A second upload over the daily row budget leaves the first file and its counter intact")
  void rejectsSecondFileAsAWhole() {
    Integer tenant = tenant("Sector budget");
    Integer fund = privateSecurity(tenant, "Budget fund");
    login(tenant);
    String key = LimitKeyConfig.ENTITY_NAME_SECTOR_HOLDINGS_ROW;
    limits.log(0, key, OperationType.UPDATE, 9997);
    String row = "2026-01-01;" + ISIN + ";;;First;50;EQUITY;ENERGY\n";
    manual.importHoldings(fund, (HEADER + row + row).getBytes(StandardCharsets.UTF_8), "First statement");
    em.flush();
    em.clear();
    assertThatThrownBy(() -> manual.importHoldings(fund, file("Second", "TECHNOLOGY"), "Second statement"))
        .isInstanceOf(LimitEntityTransactionException.class);
    assertThat(counters.getCudTransactionCount(0, key)).isEqualTo(9999);
    assertThat(holdings.findByIdSecuritycurrency(fund)).singleElement().satisfies(holding -> {
      assertThat(holding.getFileName()).isEqualTo("First");
      assertThat(holding.getWeight()).isEqualTo(1.0);
    });
    assertThat(profiles.findById(fund).orElseThrow().getManualReason()).isEqualTo("First statement");
  }

  @Test
  @DisplayName("Direct corporate, sovereign, convertible and unknown bonds enforce validation, permissions and overlap exclusion")
  void directBondsValidationAndPermissions() {
    Integer adminTenant = tenant("Bond Admin");
    loginAdmin(adminTenant);
    Security corporate = security(null, "Nvidia Bond", AssetclassType.FIXED_INCOME,
        SpecialInvestmentInstruments.DIRECT_INVESTMENT, "US");
    Security sovereign = security(null, "Swiss Bund", AssetclassType.FIXED_INCOME,
        SpecialInvestmentInstruments.DIRECT_INVESTMENT, "CH");
    Security convertible = security(null, "Convertible Note", AssetclassType.CONVERTIBLE_BOND,
        SpecialInvestmentInstruments.DIRECT_INVESTMENT, "DE");
    Security unknownBond = security(null, "Unknown Bond", AssetclassType.FIXED_INCOME,
        SpecialInvestmentInstruments.DIRECT_INVESTMENT, "FR");
    Security physicalRef = security(null, "Physical ETF", AssetclassType.EQUITIES, SpecialInvestmentInstruments.ETF,
        null);
    configuration.setReplication(physicalRef.getId(), Replication.PHYSICAL, null);

    manual.saveDistribution(corporate.getId(), Map.of(EconomicSector.TECHNOLOGY, 1.0), "Corporate issuer");
    manual.saveDistribution(sovereign.getId(), Map.of(EconomicSector.SOVEREIGN, 1.0), "Sovereign issuer");
    manual.saveDistribution(convertible.getId(), Map.of(EconomicSector.INDUSTRIALS, 1.0), "Convertible issuer");
    em.flush();
    em.clear();

    var corpProfile = profiles.findById(corporate.getId()).orElseThrow();
    assertThat(corpProfile.getEquityWeight()).isZero();
    assertThat(corpProfile.getNonEquityWeight()).isEqualTo(1.0);
    assertThat(weights.findByIdSecuritycurrency(corporate.getId())).singleElement().satisfies(w -> {
      assertThat(w.getSleeve()).isEqualTo(SectorSleeve.HELD);
      assertThat(w.getSector()).isEqualTo(EconomicSector.TECHNOLOGY);
      assertThat(w.getWeight()).isEqualTo(1.0);
      assertThat(w.getGrossWeight()).isEqualTo(1.0);
      assertThat(w.getSectorAssignment()).isEqualTo(SectorAssignment.MANUAL);
    });
    assertThat(weights.findByIdSecuritycurrency(sovereign.getId())).singleElement()
        .satisfies(w -> assertThat(w.getSector()).isEqualTo(EconomicSector.SOVEREIGN));

    var panel = panels.load(corporate.getId());
    assertThat(panel.directBond()).isTrue();
    assertThat(panel.directEquity()).isFalse();
    assertThat(panel.assetclassType()).isEqualTo(AssetclassType.FIXED_INCOME);
    assertThat(panel.permissions().distribution()).isTrue();
    assertThat(panel.permissions().removeManual()).isTrue();
    assertThat(panel.permissions().holdingsFile()).isFalse();
    assertThat(panel.permissions().replication()).isFalse();
    assertThat(panel.permissions().issuerReference()).isFalse();
    assertThat(panel.permissions().proxy()).isFalse();

    manual.saveDistribution(sovereign.getId(), Map.of(EconomicSector.GOVERNMENT_RELATED, 1.0), "Agency");
    manual.saveDistribution(corporate.getId(), Map.of(EconomicSector.CORPORATE_UNSPECIFIED, 1.0), "Broad corporate");
    manual.saveDistribution(convertible.getId(), Map.of(EconomicSector.CORPORATE_UNSPECIFIED, 1.0), "Broad corporate");
    assertThatThrownBy(
        () -> manual.saveDistribution(convertible.getId(), Map.of(EconomicSector.GOVERNMENT_RELATED, 1.0), "Invalid"))
            .isInstanceOf(DataViolationException.class);
    assertThatThrownBy(
        () -> manual.saveDistribution(convertible.getId(), Map.of(EconomicSector.SOVEREIGN, 1.0), "Invalid"))
            .isInstanceOf(DataViolationException.class);
    assertThatThrownBy(
        () -> manual.saveDistribution(corporate.getId(), Map.of(EconomicSector.NON_EQUITY, 1.0), "Invalid"))
            .isInstanceOf(DataViolationException.class);
    assertThatThrownBy(() -> manual.saveDistribution(corporate.getId(),
        Map.of(EconomicSector.TECHNOLOGY, 0.5, EconomicSector.ENERGY, 0.5), "Split not allowed"))
            .isInstanceOf(DataViolationException.class);
    assertThatThrownBy(() -> manual.importHoldings(corporate.getId(), file("Bond", "TECHNOLOGY"), "Not a fund"))
        .isInstanceOf(DataViolationException.class);
    assertThatThrownBy(() -> configuration.setReplication(corporate.getId(), Replication.PHYSICAL, null))
        .isInstanceOf(DataViolationException.class);
    assertThatThrownBy(() -> configuration.setProxy(corporate.getId(), physicalRef.getId()))
        .isInstanceOf(DataViolationException.class);
    Security directShare = securities.findByIsinAndCurrency("CH0038863350", "CHF");
    assertThatThrownBy(() -> manual.saveEquitySector(directShare.getId(), EconomicSector.SOVEREIGN, "No sovereign"))
        .isInstanceOf(DataViolationException.class);

    // An unclassified direct bond resolves to UNCLASSIFIED in report data and is DIRECT_NON_EQUITY in look-through.
    var summary = new SecurityPositionSummary("CHF", unknownBond, Map.of());
    var loaded = reportData.load(List.of(summary));
    assertThat(loaded.get(unknownBond.getId()).bySector())
        .containsExactlyEntriesOf(Map.of(EconomicSector.UNCLASSIFIED, 1.0));
    assertThat(LookThroughDataService.kind(corporate)).isEqualTo(PositionKind.DIRECT_NON_EQUITY);
    assertThat(LookThroughDataService.issuerCountry(corporate, PositionKind.DIRECT_NON_EQUITY)).isEqualTo("US");
    var bondPos = new Position(corporate.getId(), corporate.getName(), 500.0, 1.0, PositionKind.DIRECT_NON_EQUITY, null,
        null, Map.of(EconomicSector.TECHNOLOGY, 1.0), null, "US");
    var fundPos = new Position(physicalRef.getId(), physicalRef.getName(), 500.0, 1.0, PositionKind.FUND, null,
        new Composition(List.of(), 0.0), Map.of(), null, null);
    assertThat(LookThroughDataService.heldFunds(List.of(bondPos, fundPos))).extracting(Position::idSecuritycurrency)
        .containsExactly(physicalRef.getId());
  }

  @Test
  @DisplayName("Private direct bonds restrict access to their owner and keep manual protection across identity changes")
  void privateDirectBondAndManualProtection() {
    Integer ownerTenant = tenant("Bond Owner");
    Integer otherTenant = tenant("Bond Other");
    Security privateBond = security(ownerTenant, "Private Corp Bond", AssetclassType.FIXED_INCOME,
        SpecialInvestmentInstruments.DIRECT_INVESTMENT, "CH");

    login(ownerTenant);
    manual.saveDistribution(privateBond.getId(), Map.of(EconomicSector.FINANCIALS, 1.0), "Owner classification");
    em.flush();
    em.clear();

    login(otherTenant);
    assertThat(access.canRead(privateBond.getId())).isFalse();
    assertThatThrownBy(
        () -> manual.saveDistribution(privateBond.getId(), Map.of(EconomicSector.ENERGY, 1.0), "Unauthorized"))
            .isInstanceOf(AccessDeniedException.class);

    login(ownerTenant);
    Security managed = em.find(Security.class, privateBond.getId());
    Security before = new Security();
    before.setAssetClass(managed.getAssetClass());
    before.setLeverageFactor(managed.getLeverageFactor());
    before.setIdTenantPrivate(managed.getIdTenantPrivate());
    managed.setTickerSymbol("CHANGED.BOND");
    configuration.afterSave(managed, before);
    em.flush();
    em.clear();

    assertThat(configs.findById(privateBond.getId()).orElseThrow().isNeedsConfirmation()).isTrue();
    var protectedProfile = profiles.findById(privateBond.getId()).orElseThrow();
    assertThat(SectorPublicationPolicy.protectedProfile(protectedProfile)).isTrue();
    assertThat(weights.findByIdSecuritycurrency(privateBond.getId())).singleElement()
        .satisfies(w -> assertThat(w.getSector()).isEqualTo(EconomicSector.FINANCIALS));
  }

  @Test
  @DisplayName("Same sector in two sleeves survives publication, equity reclassification and proxy copying; bond ETF has equity 0")
  void twoSleevesReclassificationProxyAndBondEtf() {
    Integer adminTenant = tenant("Sleeve Admin");
    loginAdmin(adminTenant);

    Security bondEtf = security(null, "Corporate & Sovereign Bond ETF", AssetclassType.FIXED_INCOME,
        SpecialInvestmentInstruments.ETF, null);
    manual.saveDistribution(bondEtf.getId(),
        Map.of(EconomicSector.TECHNOLOGY, 0.4, EconomicSector.SOVEREIGN, 0.4, EconomicSector.UNCLASSIFIED, 0.2),
        "Manual bond ETF");
    var bondEtfProfile = profiles.findById(bondEtf.getId()).orElseThrow();
    assertThat(bondEtfProfile.getEquityWeight()).isZero();
    assertThat(bondEtfProfile.getNonEquityWeight()).isEqualTo(1.0);

    // Publish a multi-asset fund with TECHNOLOGY in both EQUITIES (from an equity holding) and FIXED_INCOME (PROVIDER).
    Security mixed = security(null, "Mixed Physical ETF", AssetclassType.MULTI_ASSET, SpecialInvestmentInstruments.ETF,
        null);
    Security proxy = security(null, "Mixed Proxy ETF", AssetclassType.MULTI_ASSET, SpecialInvestmentInstruments.ETF,
        null);
    configuration.setReplication(mixed.getId(), Replication.PHYSICAL, null);

    var equityRow = new RawPosition(ISIN, null, null, "Tech Share", null, "EQUITY", "TECHNOLOGY", 60, null);
    var resolved = resolver.resolveHoldings(SectorSource.HOLDINGS_FILE, List.of(equityRow), LocalDate.of(2026, 2, 1),
        false);
    var issue = resolved.issues().get(equityRow);
    Map<WeightKey, Weight> initialWeights = Map.of(new WeightKey(SectorSleeve.EQUITIES, EconomicSector.TECHNOLOGY),
        new Weight(0.6, 0.6, SectorAssignment.CANONICAL),
        new WeightKey(SectorSleeve.FIXED_INCOME, EconomicSector.TECHNOLOGY),
        new Weight(0.3, 0.3, SectorAssignment.PROVIDER), new WeightKey(SectorSleeve.HELD, EconomicSector.NON_EQUITY),
        new Weight(0.1, 0.1, SectorAssignment.CANONICAL));
    var distribution = new Distribution(CompositionKind.HOLDINGS, SectorAssignment.CANONICAL, SectorQuality.VALID, 1.0,
        1.0, 0.6, 0.4, 0.0, 0.0, List.of(new Holding(issue.idEquityIssue(), ISIN, 0.6, 0.6, null, null)),
        initialWeights);
    var answer = new CompositionAnswer(SectorOutcome.VALID, null, null, null, true, LocalDate.of(2026, 2, 1), null,
        Replication.PHYSICAL, null, null, null, 200);
    store.publish(store.forUpdate(mixed.getId()), Decision.REPLACE, SectorSource.ISHARES, answer,
        LocalDateTime.now(ZoneOffset.UTC), distribution, null);

    configuration.setProxy(proxy.getId(), mixed.getId());
    em.flush();
    em.clear();

    assertThat(weights.findByIdSecuritycurrency(proxy.getId())).hasSize(3);
    assertThat(weights.findByIdSecuritycurrency(proxy.getId())).anySatisfy(w -> {
      assertThat(w.getSleeve()).isEqualTo(SectorSleeve.EQUITIES);
      assertThat(w.getSector()).isEqualTo(EconomicSector.TECHNOLOGY);
      assertThat(w.getWeight()).isEqualTo(0.6);
      assertThat(w.getSectorAssignment()).isEqualTo(SectorAssignment.CANONICAL);
    }).anySatisfy(w -> {
      assertThat(w.getSleeve()).isEqualTo(SectorSleeve.FIXED_INCOME);
      assertThat(w.getSector()).isEqualTo(EconomicSector.TECHNOLOGY);
      assertThat(w.getWeight()).isEqualTo(0.3);
      assertThat(w.getSectorAssignment()).isEqualTo(SectorAssignment.PROVIDER);
    });

    // Reclassify the equity issue: only the EQUITIES sleeve moves to HEALTH_CARE; FIXED_INCOME/TECHNOLOGY survives.
    manual.saveIssueSector(issue.idEquityIssue(), EconomicSector.HEALTH_CARE, "Equity reclassified");
    em.flush();
    em.clear();

    for (Integer id : List.of(mixed.getId(), proxy.getId())) {
      assertThat(weights.findByIdSecuritycurrency(id)).hasSize(3).anySatisfy(w -> {
        assertThat(w.getSleeve()).isEqualTo(SectorSleeve.EQUITIES);
        assertThat(w.getSector()).isEqualTo(EconomicSector.HEALTH_CARE);
        assertThat(w.getWeight()).isEqualTo(0.6);
      }).anySatisfy(w -> {
        assertThat(w.getSleeve()).isEqualTo(SectorSleeve.FIXED_INCOME);
        assertThat(w.getSector()).isEqualTo(EconomicSector.TECHNOLOGY);
        assertThat(w.getWeight()).isEqualTo(0.3);
        assertThat(w.getSectorAssignment()).isEqualTo(SectorAssignment.PROVIDER);
      }).anySatisfy(w -> {
        assertThat(w.getSleeve()).isEqualTo(SectorSleeve.HELD);
        assertThat(w.getSector()).isEqualTo(EconomicSector.NON_EQUITY);
        assertThat(w.getWeight()).isEqualTo(0.1);
      });
    }
  }

  private static byte[] file(String name, String sector) {
    return (HEADER + "2026-01-01;" + ISIN + ";;;" + name + ";60;EQUITY;" + sector + "\n" + "2026-01-01;CH0038863350;;;"
        + name + ";40;EQUITY;" + sector + "\n").getBytes(StandardCharsets.UTF_8);
  }

  private Integer tenant(String name) {
    var tenant = new Tenant(name, "CHF", 0, TenantKindType.MAIN, false);
    em.persist(tenant);
    return tenant.getId();
  }

  private Integer privateSecurity(Integer tenant, String name) {
    Security template = securities.findByIsinAndCurrency("US78355W1062", "USD");
    var security = new Security(name, "USD", template.getAssetClass(), template.getStockexchange(),
        template.getActiveFromDate(), template.getActiveToDate(), null, null, null);
    security.setLeverageFactor(1f);
    security.setIdTenantPrivate(tenant);
    em.persist(security);
    return security.getIdSecuritycurrency();
  }

  private Security security(Integer tenant, String name, AssetclassType category,
      SpecialInvestmentInstruments instrument, String issuerCountry) {
    Security template = securities.findByIsinAndCurrency("US78355W1062", "USD");
    Assetclass assetclass = assetclass(category, instrument);
    var security = new Security(name, "CHF", assetclass, template.getStockexchange(), template.getActiveFromDate(),
        template.getActiveToDate(), null, null, null);
    security.setLeverageFactor(1f);
    security.setIdTenantPrivate(tenant);
    security.setIssuerCountry(issuerCountry);
    em.persist(security);
    return security;
  }

  private Assetclass assetclass(AssetclassType category, SpecialInvestmentInstruments instrument) {
    List<Assetclass> existing = em
        .createQuery("SELECT a FROM Assetclass a WHERE a.categoryType = :cat AND a.specialInvestmentInstrument = :si",
            Assetclass.class)
        .setParameter("cat", category.getValue()).setParameter("si", instrument.getValue()).setMaxResults(1)
        .getResultList();
    if (!existing.isEmpty()) {
      return existing.getFirst();
    }
    var created = new Assetclass(category, instrument, "Test " + category.name(), "Test " + category.name());
    em.persist(created);
    return created;
  }

  private static void login(Integer tenant) {
    User user = new User(tenant);
    user.setIdUser(0);
    user.setRoles(List.of());
    var authentication = new UsernamePasswordAuthenticationToken("sector", "", List.of());
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  private static void loginAdmin(Integer tenant) {
    User user = new User(tenant);
    user.setIdUser(0);
    user.setRoles(List.of(new Role(Role.ROLE_ADMIN)));
    var authentication = new UsernamePasswordAuthenticationToken("admin", "", List.of());
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }
}
