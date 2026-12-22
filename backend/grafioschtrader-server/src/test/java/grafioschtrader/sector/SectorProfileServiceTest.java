package grafioschtrader.sector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.connector.sector.CommodityContent;
import grafioschtrader.connector.sector.CommodityPayloadKind;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.DerivedSectorConnector;
import grafioschtrader.connector.sector.HoldingsContent;
import grafioschtrader.connector.sector.HoldingsFileImport;
import grafioschtrader.connector.sector.IFundCompositionConnector;
import grafioschtrader.connector.sector.RawCommodityWeight;
import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.ProviderValueMap;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.entities.SecuritySectorWeight;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.FundHoldingJpaRepository;
import grafioschtrader.repository.SecurityCommodityWeightJpaRepository;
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
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CommodityType;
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
@TestPropertySource(properties = { "gt.use.sector=true", "g.background.worker.enabled=false",
    "gt.startup.price.update.task=false" })
class SectorProfileServiceTest {
  private static final String HEADER = "as_of;isin;exchange;ticker;name;weight;asset_class;sector\n";
  @Autowired
  private GlobalparametersService parameters;
  @Autowired
  private HoldingsFileImport files;
  @Autowired
  private SectorManualService manual;
  @Autowired
  private EquityObservationService observations;
  @Autowired
  private SectorAdminService admin;
  @Autowired
  private EquityIssueJpaRepository issues;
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
  private SecurityCommodityWeightJpaRepository commodityWeights;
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
  private Integer createdSecurityId;
  private Integer createdAssetclassId;
  private SectorProfileService service;
  private TransactionTemplate transaction;
  private CompositionAnswer response = answer();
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
        diagnostics, proxies,
        List.of(new Issuer(SectorSource.ISHARES), new Issuer(SectorSource.LANDG), new DerivedSectorConnector(enabled)),
        manager, parameters);
  }

  @AfterEach
  void clearPublication() {
    SecurityContextHolder.clearContext();
    if (fund != null) {
      transaction.executeWithoutResult(_ -> {
        Integer id = fund.getIdSecuritycurrency();
        profiles.deleteById(id);
        attempts.deleteByIdSecuritycurrency(id);
        configs.deleteById(id);
        if (createdSecurityId != null) {
          profiles.deleteById(createdSecurityId);
          attempts.deleteByIdSecuritycurrency(createdSecurityId);
          configs.deleteById(createdSecurityId);
          Security security = entityManager.find(Security.class, createdSecurityId);
          if (security != null) {
            entityManager.remove(security);
          }
          createdSecurityId = null;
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
    Security bond = createInstrument(AssetclassType.FIXED_INCOME, SpecialInvestmentInstruments.DIRECT_INVESTMENT);
    assertThat(service.refresh(bond)).isEqualTo(SectorOutcome.INSUFFICIENT);
    assertThat(profiles.findById(bond.getIdSecuritycurrency())).isEmpty();
    assertThat(configs.findById(bond.getIdSecuritycurrency()).orElseThrow().getRefreshRequestedTime()).isNull();
  }

  private Security createInstrument(AssetclassType category, SpecialInvestmentInstruments instrument) {
    return transaction.execute(_ -> {
      List<Assetclass> existing = entityManager
          .createQuery("SELECT a FROM Assetclass a WHERE a.categoryType = :cat AND a.specialInvestmentInstrument = :si",
              Assetclass.class)
          .setParameter("cat", category.getValue()).setParameter("si", instrument.getValue()).setMaxResults(1)
          .getResultList();
      Assetclass ac;
      if (existing.isEmpty()) {
        ac = new Assetclass(category, instrument, "Test Sektoren", "Test sectors");
        entityManager.persist(ac);
        createdAssetclassId = ac.getIdAssetClass();
      } else {
        ac = existing.getFirst();
      }
      var created = new Security("Sector Composition Test", "CHF", ac, fund.getStockexchange(),
          fund.getActiveFromDate(), fund.getActiveToDate(), null, null, null);
      created.setLeverageFactor(1f);
      entityManager.persist(created);
      createdSecurityId = created.getIdSecuritycurrency();
      return created;
    });
  }

  @Test
  @DisplayName("Synthetic commodity baskets refresh their index weights and keep the dated profile on issuer failure")
  void syntheticCommodity() throws InterruptedException {
    Security etf = createInstrument(AssetclassType.COMMODITIES, SpecialInvestmentInstruments.ETF);
    Integer id = etf.getId();
    response = basket(60);
    assertThat(service.refresh(etf)).isEqualTo(SectorOutcome.VALID);
    assertThat(configs.findById(id).orElseThrow().getReplication()).isEqualTo(Replication.SYNTHETIC);
    assertThat(commodityWeights.findByIdSecuritycurrency(id))
        .anyMatch(row -> row.getCommodityType() == CommodityType.GOLD && row.getWeight() == 0.6);
    response = basket(70);
    assertThat(service.refresh(etf)).isEqualTo(SectorOutcome.VALID);
    assertThat(commodityWeights.findByIdSecuritycurrency(id))
        .anyMatch(row -> row.getCommodityType() == CommodityType.GOLD && row.getWeight() == 0.7);
    assertThat(weights.findByIdSecuritycurrency(id)).singleElement().satisfies(row -> {
      assertThat(row.getSector()).isEqualTo(EconomicSector.NON_EQUITY);
      assertThat(row.getWeight()).isEqualTo(1.0);
    });
    assertThat(attempts.findByIdSecuritycurrency(id)).singleElement().satisfies(row -> {
      assertThat(row.getDataset()).isEqualTo("commodity");
      assertThat(row.getRawWeights()).contains("Gold");
    });

    LocalDate expired = LocalDate.now().minusDays(121);
    transaction.executeWithoutResult(_ -> profiles.findForUpdate(id).orElseThrow().setAsOfDate(expired));
    var before = profiles.findById(id).orElseThrow();
    response = new CompositionAnswer(SectorOutcome.TRANSIENT_FAILURE, null, null, null, false, null, null,
        Replication.UNKNOWN, null, null, "Unavailable", 503);
    service.refresh(etf);
    var after = profiles.findById(id).orElseThrow();
    assertThat(after.getSource()).isEqualTo(SectorSource.LANDG);
    assertThat(after.getContentHash()).isEqualTo(before.getContentHash());
    assertThat(after.getFetchedTime()).isEqualTo(before.getFetchedTime());
    assertThat(after.getAsOfDate()).isEqualTo(expired);
    assertThat(attempts.findByIdSecuritycurrency(id)).extracting(row -> row.getSource())
        .containsExactlyInAnyOrder(SectorSource.LANDG, SectorSource.DERIVED);
  }

  private static CompositionAnswer basket(double gold) {
    var content = new CommodityContent(CommodityPayloadKind.GROUP_AND_TOP_TYPES,
        List.of(new RawCommodityWeight("Precious Metals", gold), new RawCommodityWeight("Energy", 100 - gold)),
        List.of(new RawCommodityWeight("Gold", gold)), List.of());
    return new CompositionAnswer(SectorOutcome.VALID, content, WeightUnit.PERCENT, WeightBasis.WHOLE_FUND, true,
        LocalDate.now(), null, Replication.SYNTHETIC, null, null, null, 200);
  }

  @Test
  @DisplayName("A bond ETF publishes issuer sectors without equity identities and keeps them on a failed refresh")
  void bondEtf() throws InterruptedException {
    Security etf = createInstrument(AssetclassType.FIXED_INCOME, SpecialInvestmentInstruments.ETF);
    Integer id = etf.getId();
    response = debt(Replication.PHYSICAL);
    assertThat(service.refresh(etf)).isEqualTo(SectorOutcome.PARTIAL);
    var profile = profiles.findById(id).orElseThrow();
    assertThat(profile.getCompositionKind()).isEqualTo(CompositionKind.HOLDINGS);
    assertThat(profile.getNonEquityWeight()).isEqualTo(1.0);
    assertThat(profile.getUnresolvedGrossWeight()).isEqualTo(0.2);
    assertThat(holdings.findByIdSecuritycurrency(id)).isEmpty();
    assertThat(issues.findByIsin("US02079KCS42")).isEmpty();
    var amounts = weights.findByIdSecuritycurrency(id);
    assertThat(amounts).allSatisfy(weight -> {
      assertThat(weight.getSleeve()).isEqualTo(SectorSleeve.FIXED_INCOME);
      assertThat(weight.getSectorAssignment()).isEqualTo(SectorAssignment.PROVIDER);
    });
    assertThat(amounts).extracting(SecuritySectorWeight::getSector, row -> row.getWeight() * 500)
        .containsExactlyInAnyOrder(tuple(EconomicSector.TECHNOLOGY, 100.0), tuple(EconomicSector.SOVEREIGN, 300.0),
            tuple(EconomicSector.UNCLASSIFIED, 100.0));
    assertThat(100 + amounts.stream().filter(w -> w.getSector() == EconomicSector.TECHNOLOGY)
        .mapToDouble(w -> w.getWeight() * 500).sum()).isEqualTo(200);
    assertThat(admin.mappingOverview().unmapped())
        .filteredOn(key -> key.source() == SectorSource.ISHARES && key.dataset().equals("country")
            && key.providerKey().equals("Narnia"))
        .singleElement().satisfies(key -> assertThat(key.weight()).isEqualTo(0.2));
    checkMappingRefresh(id, "country", "Narnia", "TR");
    checkMappingRefresh(id, "bondSector", "Test debt sector", "ENERGY");
    response = new CompositionAnswer(SectorOutcome.TRANSIENT_FAILURE, null, null, null, false, null, null,
        Replication.UNKNOWN, null, null, null, 503);
    assertThat(service.refresh(etf)).isEqualTo(SectorOutcome.TRANSIENT_FAILURE);
    assertThat(profiles.findById(id).orElseThrow().getContentHash()).isEqualTo(profile.getContentHash());
    assertThat(weights.findByIdSecuritycurrency(id)).hasSize(3);
  }

  private void checkMappingRefresh(Integer id, String dataset, String key, String target) {
    assertThat(configs.findById(id).orElseThrow().getRefreshRequestedTime()).isNull();
    transaction.executeWithoutResult(status -> {
      var mapping = new ProviderValueMap();
      mapping.setSource(SectorSource.ISHARES);
      mapping.setDataset(dataset);
      mapping.setProviderKey(key);
      mapping.setTarget(target);
      observations.saveMapping(mapping);
      entityManager.flush();
      entityManager.clear();
      assertThat(configs.findById(id).orElseThrow().getRefreshRequestedTime()).isNotNull();
      status.setRollbackOnly();
    });
  }

  @Test
  @DisplayName("A synthetic bond ETF without a physical proxy never publishes its substitute bonds")
  void syntheticDebt() throws InterruptedException {
    Security etf = createInstrument(AssetclassType.FIXED_INCOME, SpecialInvestmentInstruments.ETF);
    response = debt(Replication.SYNTHETIC);
    assertThat(service.refresh(etf)).isEqualTo(SectorOutcome.INSUFFICIENT);
    assertThat(weights.findByIdSecuritycurrency(etf.getId())).extracting(SecuritySectorWeight::getSector)
        .containsExactly(EconomicSector.UNCLASSIFIED);
    assertThat(issues.findByIsin("US02079KCS42")).isEmpty();
  }

  private static CompositionAnswer debt(Replication replication) {
    var rows = List.of(
        new RawPosition("US02079KCS42", "NASDAQ", "GOOGL", null, null, "Fixed Income", "Technology", 20, null),
        new RawPosition(null, null, null, null, null, "Fixed Income", "Treasuries", 60, null),
        new RawPosition(null, null, null, null, "Narnia", "Fixed Income", "Test debt sector", 20, null));
    return new CompositionAnswer(SectorOutcome.VALID, new HoldingsContent(rows), WeightUnit.PERCENT,
        WeightBasis.WHOLE_FUND, true, null, null, replication, null, null, null, 200);
  }

  @Test
  @DisplayName("A protected file keeps both Technology sleeves, sovereign debt and anonymous fund cash separate")
  void mixedFile() throws InterruptedException {
    var user = new User(1);
    user.setIdUser(0);
    user.setRoles(List.of(new Role(Role.ROLE_ADMIN)));
    var login = new UsernamePasswordAuthenticationToken("admin", "", List.of());
    login.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(login);
    Security mixed = createInstrument(AssetclassType.MULTI_ASSET, SpecialInvestmentInstruments.ETF);
    Integer id = mixed.getId();
    manual.importHoldings(id, (HEADER + """
        2026-01-01;CH0000000114;;;Alpha;15;EQUITY;TECHNOLOGY
        2026-01-01;CH0000000122;;;Beta;45;EQUITY;INDUSTRIALS
        2026-01-01;;;;Alpha bond;6;BOND;TECHNOLOGY
        2026-01-01;CND10008WR28;;;;12;BOND;SOVEREIGN
        2026-01-01;;;;Agency;8;BOND;GOVERNMENT_RELATED
        2026-01-01;;;;Company;4;CONVERTIBLE_BOND;CORPORATE_UNSPECIFIED
        2026-01-01;;;;;10;NON_EQUITY;
        """).getBytes(StandardCharsets.UTF_8), "Mixed statement");
    assertThat(service.refresh(mixed)).isEqualTo(SectorOutcome.SKIPPED);
    assertThat(profiles.findById(id).orElseThrow().getSource()).isEqualTo(SectorSource.HOLDINGS_FILE);
    assertThat(holdings.findByIdSecuritycurrency(id)).hasSize(2);
    assertThat(issues.findByIsin("CND10008WR28")).isEmpty();
    assertThat(weights.findByIdSecuritycurrency(id))
        .extracting(SecuritySectorWeight::getSleeve, SecuritySectorWeight::getSector,
            row -> Math.round(row.getWeight() * 1000))
        .containsExactlyInAnyOrder(tuple(SectorSleeve.EQUITIES, EconomicSector.TECHNOLOGY, 150L),
            tuple(SectorSleeve.EQUITIES, EconomicSector.INDUSTRIALS, 450L),
            tuple(SectorSleeve.FIXED_INCOME, EconomicSector.TECHNOLOGY, 60L),
            tuple(SectorSleeve.FIXED_INCOME, EconomicSector.SOVEREIGN, 120L),
            tuple(SectorSleeve.FIXED_INCOME, EconomicSector.GOVERNMENT_RELATED, 80L),
            tuple(SectorSleeve.CONVERTIBLE_BOND, EconomicSector.CORPORATE_UNSPECIFIED, 40L),
            tuple(SectorSleeve.HELD, EconomicSector.NON_EQUITY, 100L));
  }

  @Test
  @DisplayName("File identity requirements depend on the asset class and every supplied ISIN is validated")
  void fileIdentifiers() {
    var file = files
        .parse((HEADER + "2026-01-01;;;;Convertible;100;CONVERTIBLE_BOND;ENERGY\n").getBytes(StandardCharsets.UTF_8));
    assertThat(((HoldingsContent) file.content()).positions().getFirst().name()).isEqualTo("Convertible");
    for (String fields : List.of(";;;;100;BOND;ENERGY", ";;;Name;100;EQUITY;ENERGY", "invalid;;;Name;100;BOND;ENERGY",
        "invalid;;;;100;NON_EQUITY;", "CH0000000114;;;;100;EQUITY;SOVEREIGN",
        "CH0000000114;;;;100;EQUITY;GOVERNMENT_RELATED", "CH0000000114;;;;100;EQUITY;CORPORATE_UNSPECIFIED")) {
      assertThatThrownBy(() -> files.parse((HEADER + "2026-01-01;" + fields + "\n").getBytes(StandardCharsets.UTF_8)))
          .isInstanceOf(DataViolationException.class);
    }
  }

  private static CompositionAnswer answer() {
    var equity = new RawPosition(null, "SIX Swiss Exchange", "TEST.SECTOR", "Example", null, "Equity", "Health Care",
        75, null);
    var cash = new RawPosition(null, null, null, null, null, "Cash", null, 25, null);
    return new CompositionAnswer(SectorOutcome.VALID, new HoldingsContent(List.of(equity, cash)), WeightUnit.PERCENT,
        WeightBasis.WHOLE_FUND, true, null, null, Replication.UNKNOWN, null, null, null, 200);
  }

  private class Issuer implements IFundCompositionConnector {
    private final SectorSource source;

    Issuer(SectorSource source) {
      this.source = source;
    }

    @Override
    public SectorSource getSectorSource() {
      return source;
    }

    @Override
    public List<String> getDatasets() {
      return source == SectorSource.LANDG ? List.of("holdings", "commodity") : List.of("holdings");
    }

    @Override
    public boolean supports(Security security, SecuritySectorConfig config, String dataset) {
      return supports(security, config) && (source == SectorSource.ISHARES || "commodity".equals(dataset));
    }

    @Override
    public boolean isAvailable() {
      return true;
    }

    @Override
    public boolean supports(Security security, SecuritySectorConfig config) {
      return IFundCompositionConnector.isCommodity(security) == (source == SectorSource.LANDG);
    }

    @Override
    public CompositionAnswer load(Security security, SecuritySectorConfig config) {
      assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
      duringDownload.run();
      return response;
    }

    @Override
    public Duration getPause() {
      return Duration.ZERO;
    }
  }
}
