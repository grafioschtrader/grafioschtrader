package grafioschtrader.sector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.User;
import grafiosch.exceptions.LimitEntityTransactionException;
import grafiosch.repository.UserEntityChangeCountJpaRepository;
import grafiosch.service.DailyLimitService;
import grafiosch.types.OperationType;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorWeight;
import grafioschtrader.entities.Tenant;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueObservationJpaRepository;
import grafioschtrader.repository.FundHoldingJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.repository.SecuritySectorWeightJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.TenantKindType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** Exercises real imports and limits without a network source. Each test rolls back its tenants and securities. */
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
  @DisplayName("Private names and fallback sectors never change another tenant's holdings or public observations")
  void privateHoldingsStayWithTheirFund() {
    var publicRow = new RawPosition(ISIN, null, null, "Public name", null, "EQUITY", "HEALTH_CARE", 100);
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

  private static void login(Integer tenant) {
    User user = new User(tenant);
    user.setIdUser(0);
    user.setRoles(List.of());
    var authentication = new UsernamePasswordAuthenticationToken("sector", "", List.of());
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }
}
