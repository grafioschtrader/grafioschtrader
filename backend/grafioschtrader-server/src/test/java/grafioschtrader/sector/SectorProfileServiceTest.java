package grafioschtrader.sector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafioschtrader.config.FeatureConfig;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.DerivedSectorConnector;
import grafioschtrader.connector.sector.HoldingsContent;
import grafioschtrader.connector.sector.IFundCompositionConnector;
import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.entities.SecuritySectorWeight;
import grafioschtrader.repository.FundHoldingJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritySectorAttemptJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.repository.SecuritySectorWeightJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.sector.SectorCalculation.Distribution;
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
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

/** Real, separate transactions against the test database. A synthetic issuer replaces only the network call. */
@GTIntegrationTestContext
class SectorProfileServiceTest {
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private SecuritySectorConfigJpaRepository configs;
  @Autowired
  private SecuritySectorProfileJpaRepository profiles;
  @Autowired
  private SecuritySectorAttemptJpaRepository attempts;
  @Autowired
  private SecuritySectorWeightJpaRepository weights;
  @Autowired
  private FundHoldingJpaRepository holdings;
  @Autowired
  private EquityIssueService resolver;
  @Autowired
  private SectorConfigService configuration;
  @Autowired
  private SectorProfileStore store;
  @Autowired
  private SectorAttemptService diagnostics;
  @Autowired
  private SectorProxyService proxies;
  @Autowired
  private PlatformTransactionManager manager;
  @PersistenceContext
  private EntityManager entityManager;

  private Security fund;
  private Integer createdBondId;
  private Integer createdAssetclassId;
  private SectorProfileService service;
  private TransactionTemplate transaction;
  private Runnable duringDownload = () -> {
  };

  @BeforeEach
  void prepare() {
    Security security = securities.findByIsinAndCurrency("US78355W1062", "USD");
    assertThat(profiles.findById(security.getIdSecuritycurrency())).isEmpty();
    assertThat(configs.findById(security.getIdSecuritycurrency())).isEmpty();
    fund = security;
    var enabled = new FeatureConfig();
    enabled.setSector(true);
    transaction = new TransactionTemplate(manager);
    service = new SectorProfileService(enabled, configuration, securities, configs, profiles, resolver, store,
        diagnostics, proxies, List.of(new Issuer(), new DerivedSectorConnector(enabled)), manager, 120);
  }

  @AfterEach
  void clearPublication() {
    if (fund != null) {
      transaction.executeWithoutResult(_ -> {
        Integer id = fund.getIdSecuritycurrency();
        profiles.deleteById(id);
        attempts.deleteByIdSecuritycurrency(id);
        configs.deleteById(id);
        if (createdBondId != null) {
          profiles.deleteById(createdBondId);
          attempts.deleteByIdSecuritycurrency(createdBondId);
          configs.deleteById(createdBondId);
          Security bond = entityManager.find(Security.class, createdBondId);
          if (bond != null) {
            entityManager.remove(bond);
          }
          createdBondId = null;
        }
        if (createdAssetclassId != null) {
          Assetclass ac = entityManager.find(Assetclass.class, createdAssetclassId);
          if (ac != null) {
            entityManager.remove(ac);
          }
          createdAssetclassId = null;
        }
        resolver.deleteUnreferenced();
      });
    }
  }

  @Test
  @DisplayName("An interruption after flushing a replacement rolls back profile, holdings and weights together")
  void rollbackPublication() throws InterruptedException {
    assertThat(service.refresh(fund)).isEqualTo(SectorOutcome.VALID);
    Integer id = fund.getIdSecuritycurrency();
    String original = profiles.findById(id).orElseThrow().getContentHash();
    assertThatThrownBy(() -> transaction.executeWithoutResult(_ -> {
      configs.findForUpdate(id).orElseThrow();
      var profile = profiles.findForUpdate(id).orElseThrow();
      var replacement = new Distribution(CompositionKind.AGGREGATED, SectorAssignment.PROVIDER, SectorQuality.VALID, 1,
          1, 1, 0, 0, 0, List.of(),
          Map.of(new WeightKey(SectorSleeve.HELD, EconomicSector.ENERGY), Weight.of(1.0, SectorAssignment.PROVIDER)));
      store.publish(profile, Decision.REPLACE, SectorSource.EULERPOOL, answer(), LocalDateTime.now(), replacement,
          null);
      entityManager.flush();
      assertThat(holdings.findByIdSecuritycurrency(id)).isEmpty();
      assertThat(weights.findByIdSecuritycurrency(id)).extracting(SecuritySectorWeight::getSector)
          .containsExactly(EconomicSector.ENERGY);
      throw new IllegalStateException("Interrupted publication");
    })).isInstanceOf(IllegalStateException.class).hasMessage("Interrupted publication");
    assertThat(profiles.findById(id).orElseThrow().getContentHash()).isEqualTo(original);
    assertThat(holdings.findByIdSecuritycurrency(id)).singleElement()
        .satisfies(h -> assertThat(h.getWeight()).isEqualTo(0.75));
    assertThat(weights.findByIdSecuritycurrency(id)).extracting(SecuritySectorWeight::getSector)
        .containsExactlyInAnyOrder(EconomicSector.HEALTH_CARE, EconomicSector.NON_EQUITY);
  }

  @Test
  @DisplayName("A manual profile committed while downloading wins over the late issuer answer")
  void manualWins() throws InterruptedException {
    duringDownload = () -> transaction.executeWithoutResult(_ -> {
      Integer id = fund.getIdSecuritycurrency();
      configs.findForUpdate(id).orElseThrow();
      var profile = new SecuritySectorProfile();
      profile.setIdSecuritycurrency(id);
      var manual = new Distribution(CompositionKind.MANUAL, SectorAssignment.MANUAL, SectorQuality.VALID, 1, 1, 1, 0, 0,
          0, List.of(),
          Map.of(new WeightKey(SectorSleeve.HELD, EconomicSector.UTILITIES), Weight.of(1.0, SectorAssignment.MANUAL)));
      store.publish(profile, Decision.REPLACE, SectorSource.MANUAL, answer(), LocalDateTime.now(), manual, null);
    });
    assertThat(service.refresh(fund)).isEqualTo(SectorOutcome.SUPERSEDED);
    Integer id = fund.getIdSecuritycurrency();
    assertThat(profiles.findById(id).orElseThrow().getSource()).isEqualTo(SectorSource.MANUAL);
    assertThat(weights.findByIdSecuritycurrency(id)).extracting(SecuritySectorWeight::getSector)
        .containsExactly(EconomicSector.UTILITIES);
    assertThat(holdings.findByIdSecuritycurrency(id)).isEmpty();
  }

  @Test
  @DisplayName("A public direct bond without a profile clears its refresh request instead of retrying on every run")
  void publicDirectBondClearsRefreshRequest() throws InterruptedException {
    Security bond = transaction.execute(_ -> {
      List<Assetclass> existing = entityManager
          .createQuery("SELECT a FROM Assetclass a WHERE a.categoryType = :cat AND a.specialInvestmentInstrument = :si",
              Assetclass.class)
          .setParameter("cat", AssetclassType.FIXED_INCOME.getValue())
          .setParameter("si", SpecialInvestmentInstruments.DIRECT_INVESTMENT.getValue()).setMaxResults(1)
          .getResultList();
      Assetclass ac;
      if (existing.isEmpty()) {
        ac = new Assetclass(AssetclassType.FIXED_INCOME, SpecialInvestmentInstruments.DIRECT_INVESTMENT,
            "Test Anleihe direkt", "Test direct bond");
        entityManager.persist(ac);
        createdAssetclassId = ac.getIdAssetClass();
      } else {
        ac = existing.getFirst();
      }
      var created = new Security("Public Direct Bond Refresh Test", "CHF", ac, fund.getStockexchange(),
          fund.getActiveFromDate(), fund.getActiveToDate(), null, null, null);
      created.setLeverageFactor(1f);
      entityManager.persist(created);
      createdBondId = created.getIdSecuritycurrency();
      return created;
    });
    assertThat(service.refresh(bond)).isEqualTo(SectorOutcome.INSUFFICIENT);
    assertThat(profiles.findById(bond.getIdSecuritycurrency())).isEmpty();
    assertThat(configs.findById(bond.getIdSecuritycurrency()).orElseThrow().getRefreshRequestedTime()).isNull();
  }

  private static CompositionAnswer answer() {
    var equity = new RawPosition(null, "SIX Swiss Exchange", "TEST.SECTOR", "Example", null, "Equity", "Health Care",
        75);
    var cash = new RawPosition(null, null, null, null, null, "Cash", null, 25);
    return new CompositionAnswer(SectorOutcome.VALID, new HoldingsContent(List.of(equity, cash)), WeightUnit.PERCENT,
        WeightBasis.WHOLE_FUND, true, null, null, Replication.UNKNOWN, null, null, null, 200);
  }

  private class Issuer implements IFundCompositionConnector {
    @Override
    public SectorSource getSectorSource() {
      return SectorSource.ISHARES;
    }

    @Override
    public boolean isAvailable() {
      return true;
    }

    @Override
    public boolean supports(Security security, SecuritySectorConfig config) {
      return true;
    }

    @Override
    public CompositionAnswer load(Security security, SecuritySectorConfig config) {
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
      duringDownload.run();
      return answer();
    }

    @Override
    public Duration getPause() {
      return Duration.ZERO;
    }
  }
}
