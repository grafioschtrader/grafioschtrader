package grafioschtrader.sector;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.GNet;
import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.gnet.dataset.GNetDatasetClient;
import grafiosch.gnet.dataset.GNetDatasetContract;
import grafiosch.gnet.dataset.GNetDatasetResult;
import grafiosch.gnet.dataset.GNetDatasetResult.Failure;
import grafiosch.gnet.dataset.GNetDatasetResult.Scope;
import grafiosch.gnet.dataset.GNetDatasetResult.Success;
import grafiosch.gnet.dataset.GNetDatasetSession;
import grafiosch.gnet.dataset.GNetDatasetSupplier;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.connector.sector.ClassificationAnswer;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.FinanceDatabaseSectorConnector;
import grafioschtrader.connector.sector.HoldingsContent;
import grafioschtrader.connector.sector.IFundCompositionConnector;
import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.connector.sector.SectorShareSources;
import grafioschtrader.connector.sector.SectorSources;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.BondIssuer;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.entities.SecuritySectorWeight;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.gtnet.EquitySectorDatasetProvider;
import grafioschtrader.gtnet.FundCompositionDatasetProvider;
import grafioschtrader.gtnet.FundInventoryDatasetProvider;
import grafioschtrader.gtnet.GTNetFundExchangeService;
import grafioschtrader.gtnet.GTNetSectorExchangeService;
import grafioschtrader.gtnet.SharedFundCompositions;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1.Equity;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1.Result;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Bond;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Composition;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Holding;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.SleeveWeight;
import grafioschtrader.gtnet.model.FundInventoryDatasetV1;
import grafioschtrader.gtnet.model.FundInventoryDatasetV1.Offer;
import grafioschtrader.reportviews.securityaccount.LookThroughDto;
import grafioschtrader.reportviews.securityaccount.LookThroughDto.CompanyTotalDto;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.repository.BondIssuerJpaRepository;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueListingJpaRepository;
import grafioschtrader.repository.EquityIssueObservationJpaRepository;
import grafioschtrader.repository.FundBondHoldingJpaRepository;
import grafioschtrader.repository.FundHoldingJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritySectorAttemptJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.repository.SecuritySectorWeightJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CountryKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.Replication;
import grafioschtrader.types.ReportRowType;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;
import jakarta.persistence.EntityManager;
import tools.jackson.databind.ObjectMapper;

/**
 * The datasets fund-inventory and fund-composition on both sides with committed data in the test database. Only the
 * transport between the instances and the requests to the providers are replaced.
 */
@GTIntegrationTestContext
@TestPropertySource(properties = { "gt.use.sector=true", "g.background.worker.enabled=false",
    "gt.startup.price.update.task=false" })
class PeerCompositionIntegrationTest {

  private static final LocalDate TODAY = LocalDate.now(ZoneOffset.UTC);
  private static final LocalDate EARLIER = TODAY.minusDays(20);
  private static final LocalDate LATER = TODAY.minusDays(10);
  /** Long past, so that the equity phase reaches no other issue of the database. */
  private static final LocalDate DUE = LocalDate.of(2001, 5, 7);
  private static final String FUND = "CH9988773006";
  private static final String SECOND_FUND = "CH9988773030";
  private static final String A = "CH9988773014";
  private static final String B = "CH9988773022";
  private static final String BOND = "US99GTP1AA07";
  private static final String BOND_KEY = "C:99GTP1";
  private static final double EPS = 1e-9;

  @Autowired
  private GlobalparametersService parameters;
  @Autowired
  private JdbcTemplate jdbc;
  @Autowired
  private EntityManager em;
  @Autowired
  private PlatformTransactionManager manager;
  @Autowired
  private FeatureConfig features;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private SecuritySectorConfigJpaRepository configs;
  @Autowired
  private SecuritySectorProfileJpaRepository profiles;
  @Autowired
  private SecuritySectorWeightJpaRepository weights;
  @Autowired
  private SecuritySectorAttemptJpaRepository attempts;
  @Autowired
  private FundHoldingJpaRepository holdings;
  @Autowired
  private FundBondHoldingJpaRepository bondHoldings;
  @Autowired
  private EquityIssueJpaRepository issues;
  @Autowired
  private EquityIssueListingJpaRepository listings;
  @Autowired
  private EquityIssueObservationJpaRepository observations;
  @Autowired
  private BondIssuerJpaRepository issuers;
  @Autowired
  private EquityIssueService resolver;
  @Autowired
  private EquityObservationService classification;
  @Autowired
  private FinanceDatabaseSectorConnector financeDatabase;
  @Autowired
  private SectorConfigService configuration;
  @Autowired
  private SectorProfileStore store;
  @Autowired
  private SectorAttemptService diagnostics;
  @Autowired
  private SectorProxyService proxies;
  @Autowired
  private LookThroughDataService lookThrough;
  @Autowired
  private ObjectMapper mapper;

  /** The compositions of each peer by ISIN; their inventory follows from them. */
  private final Map<Integer, Map<String, Composition>> peers = new LinkedHashMap<>();
  private final Map<SectorSource, CompositionAnswer> local = new LinkedHashMap<>();
  private final List<SectorSource> asked = new ArrayList<>();
  private final List<Integer> requested = new ArrayList<>();
  private final List<List<String>> inventories = new ArrayList<>();
  private List<Result> equityResults = List.of();
  private int largestInventory = Integer.MAX_VALUE;
  private Security fund;
  private Integer peerOne;
  private Integer peerTwo;
  private SectorProfileService service;
  private GTNetFundExchangeService exchange;

  @BeforeEach
  void prepare() {
    cleanUp();
    fund = create(FUND, AssetclassType.MULTI_ASSET, SpecialInvestmentInstruments.ETF);
    peerOne = createPeer("http://sector-one.example");
    peerTwo = createPeer("http://sector-two.example");
    exchange = new GTNetFundExchangeService(client(), new SectorSources(features, () -> Set.of("GTNET")), securities,
        profiles, parameters, 10000);
    service = new SectorProfileService(features, configuration, securities, configs, profiles, resolver, store,
        diagnostics, proxies,
        List.of(new Local(SectorSource.ISHARES), new Local(SectorSource.EULERPOOL), new Local(SectorSource.YAHOO)),
        manager, parameters);
  }

  @AfterEach
  void cleanUp() {
    SecurityContextHolder.clearContext();
    for (String isin : List.of(FUND, SECOND_FUND, A)) {
      for (Integer id : jdbc.queryForList("SELECT id_securitycurrency FROM security WHERE isin = ?", Integer.class,
          isin)) {
        jdbc.update("DELETE FROM security_sector_profile WHERE id_securitycurrency = ?", id);
        jdbc.update("DELETE FROM task_data_change WHERE id_entity = ?", id);
        jdbc.update("DELETE FROM security WHERE id_securitycurrency = ?", id);
        jdbc.update("DELETE FROM securitycurrency WHERE id_securitycurrency = ?", id);
      }
    }
    deleteIdentities();
    jdbc.update("DELETE FROM g_net WHERE domain_remote_name LIKE 'http://sector-%.example'");
  }

  private void deleteIdentities() {
    jdbc.update("DELETE FROM equity_issue WHERE isin IN (?, ?)", A, B);
    jdbc.update("DELETE FROM bond_issuer WHERE issuer_key = ? OR issuer_key LIKE 'N:GTPEER%'", BOND_KEY);
  }

  // ---- behaviour of a due refresh

  @Test
  @DisplayName("Usable local holdings are published although a peer has newer ones, whose composition is not requested")
  void localHoldingsWin() throws Exception {
    local.put(SectorSource.ISHARES, mixedFile(EARLIER));
    peers.put(peerOne, Map.of(FUND, mixed(LATER)));
    assertThat(load()).isEqualTo(SectorOutcome.VALID);
    assertThat(inventories).containsExactly(List.of(FUND));
    assertThat(requested).isEmpty();
    assertThat(profile().getSource()).isEqualTo(SectorSource.ISHARES);
    assertThat(profile().getOriginSource()).isNull();
  }

  @Test
  @DisplayName("A failed local source leaves the fund to newer holdings of a peer and does not set it back later")
  void failedLocalSource() throws Exception {
    local.put(SectorSource.ISHARES, mixedFile(EARLIER));
    load();
    local.put(SectorSource.ISHARES, failed());
    peers.put(peerOne, Map.of(FUND, mixed(LATER)));
    load();
    assertPublished(peerOne, LATER);

    local.put(SectorSource.ISHARES, mixedFile(EARLIER));
    requested.clear();
    load();
    assertPublished(peerOne, LATER);
    assertThat(requested).as("the same peer confirms its composition").containsExactly(peerOne);
  }

  @Test
  @DisplayName("Local holdings without a date do not hide newer holdings of a peer")
  void undatedLocalHoldings() throws Exception {
    peers.put(peerOne, Map.of(FUND, mixed(EARLIER)));
    load();
    local.put(SectorSource.EULERPOOL, mixedFile(null));
    local.put(SectorSource.YAHOO, failed());
    peers.put(peerOne, Map.of(FUND, mixed(LATER)));
    asked.clear();
    load();
    assertPublished(peerOne, LATER);
    assertThat(asked).containsExactly(SectorSource.EULERPOOL);

    // Without anything newer the published composition stays and the search ends
    asked.clear();
    requested.clear();
    peers.put(peerOne, Map.of(FUND, mixed(EARLIER)));
    load();
    assertPublished(peerOne, LATER);
    assertThat(asked).containsExactly(SectorSource.EULERPOOL);
    assertThat(requested).isEmpty();
  }

  @Test
  @DisplayName("After an unusable newest offer the holdings of the second peer precede aggregated local weights")
  void unusableOffer() throws Exception {
    Composition valid = mixed(EARLIER);
    peers.put(peerOne, Map.of(FUND, with(mixed(LATER), List.of(new Holding(B, null, null, 0.1, 0.1)))));
    peers.put(peerTwo, Map.of(FUND, with(valid, List.of(new Holding(A, null, null, 0.6, 0.6)))));
    local.put(SectorSource.YAHOO, failed());
    load();
    assertThat(requested).containsExactly(peerOne, peerTwo);
    assertPublished(peerTwo, EARLIER);
    assertThat(asked).as("aggregated weights are not needed").isEmpty();
    assertThat(issues.findByIsin(B)).as("nothing of the rejected composition remains").isEmpty();
    assertThat(attempts.findByIdSecuritycurrency(fund.getId())).singleElement().satisfies(row -> {
      assertThat(row.getSource()).isEqualTo(SectorSource.GTNET);
      assertThat(row.getDataset()).isEqualTo("holdings");
      assertThat(row.getNextDue()).isNull();
    });

    // Both fail: one attempt per dataset, and the published composition stays
    jdbc.update("DELETE FROM security_sector_profile WHERE id_securitycurrency = ?", fund.getId());
    peers.put(peerTwo, Map.of(FUND, with(valid, List.of())));
    load();
    assertThat(attempts.findByIdSecuritycurrency(fund.getId())).filteredOn(r -> r.getSource() == SectorSource.GTNET)
        .singleElement().satisfies(row -> {
          assertThat(row.getOutcome()).isEqualTo(SectorOutcome.INVALID);
          assertThat(row.getNextDue()).isNull();
        });
  }

  @Test
  @DisplayName("A local source with the content of the peer takes over without a new content")
  void localTakesOver() throws Exception {
    // The file also classifies its equities, which would otherwise change the content
    local.put(SectorSource.ISHARES, mixedFile(EARLIER));
    load();
    local.clear();
    jdbc.update("DELETE FROM security_sector_profile WHERE id_securitycurrency = ?", fund.getId());
    peers.put(peerOne, Map.of(FUND, mixed(EARLIER)));
    load();
    assertPublished(peerOne, EARLIER);
    String hash = profile().getContentHash();
    local.put(SectorSource.ISHARES, mixedFile(EARLIER));
    load();
    assertThat(profile().getSource()).isEqualTo(SectorSource.ISHARES);
    assertThat(profile().getOriginSource()).isNull();
    assertThat(profile().getIdGNet()).isNull();
    assertThat(profile().getContentHash()).isEqualTo(hash);
  }

  @Test
  @DisplayName("A new listing without ISIN is kept, an unknown exchange stays unidentified")
  void listings() throws Exception {
    peers.put(peerOne, Map.of(FUND, with(mixed(LATER),
        List.of(new Holding(A, null, null, 0.4, 0.4), new Holding(null, "ZZZZ", "GTPEER.X", 0.2, 0.2)))));
    load();
    assertPublished(peerOne, LATER);
    assertThat(holdings.findByIdSecuritycurrency(fund.getId())).hasSize(1);
    assertThat(profile().getUnidentifiedGrossWeight()).isCloseTo(0.2, within(EPS));
  }

  // ---- runs and privacy

  @Test
  @DisplayName("Offers belong to the run that asked for them")
  void runsAreSeparate() throws Exception {
    peers.put(peerOne, Map.of(FUND, mixed(LATER)));
    var first = new SectorLoadRun();
    first.setPeerFunds(exchange.offers(List.of(fund.getId())));
    service.refresh(fund, new SectorLoadRun());
    assertThat(requested).isEmpty();
    assertThat(profiles.findById(fund.getId())).isEmpty();
    service.refresh(fund, first);
    assertPublished(peerOne, LATER);
  }

  @Test
  @DisplayName("A fund that becomes private is neither named to the peers nor requested, and is answered as unknown")
  void privateFund() throws Exception {
    local.put(SectorSource.ISHARES, mixedFile(EARLIER));
    load();
    local.clear();
    peers.put(peerOne, Map.of(FUND, mixed(LATER)));
    var run = new SectorLoadRun();
    run.setPeerFunds(exchange.offers(List.of(fund.getId())));
    assertThat(find("ishares")).isNotEmpty();
    jdbc.update("UPDATE security SET id_tenant_private = (SELECT MIN(id_tenant) FROM tenant) "
        + "WHERE id_securitycurrency = ?", fund.getId());
    service.refresh(fund, run);
    assertThat(requested).isEmpty();
    assertThat(find("ishares")).isEmpty();
    assertThat(composition("ishares")).isNull();

    inventories.clear();
    assertThat(exchange.offers(List.of(fund.getId()))).isEmpty();
    assertThat(inventories).isEmpty();
  }

  @Test
  @DisplayName("An inventory the peer finds too large is halved until each fund was asked once")
  void inventorySize() throws Exception {
    Security second = create(SECOND_FUND, AssetclassType.MULTI_ASSET, SpecialInvestmentInstruments.ETF);
    peers.put(peerOne, Map.of(FUND, mixed(LATER)));
    largestInventory = 1;
    assertThat(exchange.offers(List.of(fund.getId(), second.getId()))).containsOnlyKeys(fund.getId());
    assertThat(inventories).containsExactly(List.of(FUND), List.of(SECOND_FUND));
  }

  // ---- the supplier

  @Test
  @DisplayName("Only a composition of a shared source is offered, whoever classified its equities")
  void sharedCompositions() throws Exception {
    local.put(SectorSource.ISHARES, mixedFile(EARLIER));
    load();
    List<Offer> offers = find("ishares");
    assertThat(offers).singleElement().satisfies(offer -> {
      assertThat(offer.isin()).isEqualTo(FUND);
      assertThat(offer.kind()).isEqualTo("HOLDINGS");
      assertThat(offer.origin()).isEqualTo("ISHARES");
      assertThat(offer.asOfDate()).isEqualTo(EARLIER);
      assertThat(offer.rows()).isEqualTo(3);
    });
    Composition before = composition("ishares");
    inTransaction(() -> {
      EquityIssue issue = issues.findForUpdate(issues.findByIsin(B).orElseThrow().getIdEquityIssue()).orElseThrow();
      issue.setSector(EconomicSector.UTILITIES);
      issue.setSectorSource(SectorSource.GTNET);
    });
    service.recomputePending();
    assertThat(find("ishares")).isEqualTo(offers);
    assertThat(composition("ishares")).isEqualTo(before);

    assertThat(find("xtrackers")).isEmpty();
    for (SectorSource source : List.of(SectorSource.GTNET, SectorSource.DERIVED, SectorSource.PROXY)) {
      setSource(source);
      assertThat(find("gtnet,derived,proxy")).as(source.name()).isEmpty();
    }
    setSource(SectorSource.ISHARES);
    jdbc.update("UPDATE security_sector_config SET needs_confirmation = 1 WHERE id_securitycurrency = ?", fund.getId());
    assertThat(find("ishares")).as("the decision of an administrator is pending").isEmpty();
  }

  @Test
  @DisplayName("Neither a commodity fund nor a direct bond with a manual distribution is exchanged")
  void otherInstruments() {
    var config = new SecuritySectorConfig();
    config.setReplication(Replication.PHYSICAL);
    assertThat(SectorProfileService.isExchangeable(fund, config)).isTrue();
    fund.setAssetClass(assetclass(AssetclassType.COMMODITIES, SpecialInvestmentInstruments.ETF));
    assertThat(SectorProfileService.isExchangeable(fund, config)).isFalse();
    fund.setAssetClass(assetclass(AssetclassType.FIXED_INCOME, SpecialInvestmentInstruments.DIRECT_INVESTMENT));
    assertThat(SectorProfileService.isExchangeable(fund, config)).isFalse();
  }

  @Test
  @DisplayName("No name of an uploaded file reaches a peer, neither with an equity nor in the key of a bond issuer")
  void namesOfAFile() throws Exception {
    local.put(SectorSource.ISHARES, file(EARLIER, equity(A, "Gtpeer secret share", "Energy", 60),
        bond(null, "Gtpeer secret issuer", 30), cash(10)));
    load();
    String shared = json(composition("ishares"));
    assertThat(shared).contains("N:GTPEER SECRET ISSUER").doesNotContain("secret share").doesNotContain("ENERGY");

    setSource(SectorSource.HOLDINGS_FILE);
    Composition composition = composition("holdings_file");
    assertThat(json(composition)).doesNotContainIgnoringCase("secret");
    assertThat(composition.rows()).isEqualTo(1).isEqualTo(find("holdings_file").getFirst().rows());
    assertThat(composition("ishares")).as("not shared by default").isNull();
  }

  // ---- issuers and reports

  @Test
  @DisplayName("A bond issuer known here keeps its name, sector and country")
  void knownBondIssuer() throws Exception {
    local.put(SectorSource.ISHARES, mixedFile(EARLIER));
    load();
    jdbc.update("UPDATE bond_issuer SET country_code = 'US' WHERE issuer_key = ?", BOND_KEY);
    BondIssuer before = issuer();
    assertThat(before.getName()).isEqualTo("Gtpeer Bond");
    assertThat(before.getSector()).isNotNull();
    local.clear();
    peers.put(peerOne, Map.of(FUND, mixed(LATER)));
    load();
    assertPublished(peerOne, LATER);
    BondIssuer after = issuer();
    assertThat(after.getIdBondIssuer()).isEqualTo(before.getIdBondIssuer());
    assertThat(after.getName()).isEqualTo(before.getName());
    assertThat(after.getSector()).isEqualTo(before.getSector());
    assertThat(after.getCountryCode()).isEqualTo("US");
  }

  @Test
  @DisplayName("From the supplier to the look-through: CHF 1,000 of the fund and CHF 100 of one of its shares")
  void endToEnd() throws Exception {
    Composition message = supply();
    peers.put(peerOne, Map.of(FUND, message));
    Security share = create(A, AssetclassType.EQUITIES, SpecialInvestmentInstruments.DIRECT_INVESTMENT);
    service.refresh(share);
    classify(A, SectorSource.YAHOO, "assetProfile", "Technology", null);

    fullLoad();
    assertPublished(peerOne, EARLIER);
    assertThat(profile().getOriginSource()).isEqualTo(SectorSource.ISHARES);
    assertThat(weight(SectorSleeve.EQUITIES, EconomicSector.TECHNOLOGY)).isCloseTo(0.4, within(EPS));
    assertThat(weight(SectorSleeve.EQUITIES, EconomicSector.HEALTH_CARE)).isCloseTo(0.2, within(EPS));
    assertThat(weights.findByIdSecuritycurrency(fund.getId()).stream()
        .filter(row -> row.getSleeve() == SectorSleeve.FIXED_INCOME).mapToDouble(SecuritySectorWeight::getWeight).sum())
            .isCloseTo(0.3, within(EPS));
    assertThat(weight(SectorSleeve.HELD, EconomicSector.NON_EQUITY)).isCloseTo(0.1, within(EPS));
    assertLookThrough(share);

    long issueCount = issues.count();
    long issuerCount = issuers.count();
    fullLoad();
    assertLookThrough(share);
    assertThat(issues.count()).isEqualTo(issueCount);
    assertThat(issuers.count()).isEqualTo(issuerCount);
  }

  /** Publishes the fund of the supplier, records its messages as JSON and removes everything but the instrument. */
  private Composition supply() throws Exception {
    local.put(SectorSource.ISHARES, mixedFile(EARLIER));
    load();
    classify(B, SectorSource.FINDB, "sector", "Health Care", "Switzerland");
    Composition message = mapper.readValue(json(composition("ishares")), Composition.class);
    var equities = new EquitySectorDatasetProvider(features, new SectorShareSources(() -> Set.of("ISHARES", "FINDB")),
        issues, listings, observations);
    equityResults = equities.answer(new EquitySectorDatasetV1.Query(List.of(new Equity(B, null, null)))).body()
        .results();
    assertThat(equityResults).singleElement().satisfies(row -> assertThat(row.country()).isEqualTo("CH"));
    local.clear();
    jdbc.update("DELETE FROM security_sector_profile WHERE id_securitycurrency = ?", fund.getId());
    deleteIdentities();
    return message;
  }

  private void fullLoad() throws InterruptedException {
    var run = new SectorLoadRun();
    run.setPeerFunds(exchange.offers(List.of(fund.getId())));
    service.refresh(fund, run);
    jdbc.update("UPDATE equity_issue SET classify_due = ? WHERE isin = ?", DUE, B);
    var peerEquities = new GTNetSectorExchangeService(client(), new SectorSources(features, () -> Set.of("GTNET")),
        issues, listings, classification);
    new EquityClassificationService(features, issues, listings, observations, securities, resolver, classification,
        financeDatabase, List.of(), peerEquities, manager, 500).classifyDue(DUE, 90, run, null);
    service.recomputePending();
  }

  private void assertLookThrough(Security share) {
    User user = new User(jdbc.queryForObject("SELECT MIN(id_tenant) FROM tenant", Integer.class));
    user.setIdUser(0);
    user.setRoles(List.of(new Role(Role.ROLE_USER)));
    var authentication = new UsernamePasswordAuthenticationToken("sector", "", List.of());
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
    var input = lookThrough.load(List.of(position(fund, 1000.0), position(share, 100.0)), true);
    LookThroughDto report = LookThroughCalculator.calculate("CHF", input.positions(), input.issues(), false, _ -> null,
        null);
    assertThat(report.denominator()).isCloseTo(1100.0, within(EPS));
    assertThat(company(report, A).amount()).isCloseTo(500.0, within(1e-6));
    assertThat(company(report, B).amount()).isCloseTo(200.0, within(1e-6));
    assertThat(company(report, B).countryCode()).isEqualTo("CH");
    assertThat(report.companyTotals()).filteredOn(row -> row.idBondIssuer() != null).singleElement().satisfies(row -> {
      assertThat(row.amount()).isCloseTo(300.0, within(1e-6));
      assertThat(row.name()).as("the key stands for the missing name").isEqualTo(BOND_KEY);
    });
    assertThat(report.totalClosingRows()).singleElement().satisfies(row -> {
      assertThat(row.rowType()).isEqualTo(ReportRowType.NON_EQUITY);
      assertThat(row.amount()).isCloseTo(100.0, within(1e-6));
    });
    assertThat(LookThroughCalculator.summedTotalRows(report)).isCloseTo(1100.0, within(1e-6));
  }

  private static CompanyTotalDto company(LookThroughDto report, String isin) {
    return report.companyTotals().stream().filter(row -> isin.equals(row.isin())).findFirst().orElseThrow();
  }

  private static SecurityPositionSummary position(Security security, double value) {
    var summary = new SecurityPositionSummary("CHF", security, Map.of());
    summary.accountValueSecurityMC = value;
    return summary;
  }

  // ---- the load with replaced transports

  private SectorOutcome load() throws InterruptedException {
    var run = new SectorLoadRun();
    inventories.clear();
    requested.clear();
    run.setPeerFunds(exchange.offers(List.of(fund.getId())));
    return service.refresh(fund, run);
  }

  private GNetDatasetClient client() {
    return new GNetDatasetClient(null, null, null, null, null, null, null, null, null) {
      @Override
      public <I, M> List<GNetDatasetSupplier<I, M>> suppliers(GNetDatasetSession session,
          GNetDatasetContract<I, M> contract) {
        return peers.keySet().stream().map(id -> {
          GNet peer = new GNet();
          peer.setIdGNet(id);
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
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        Integer id = supplier.peer().getIdGNet();
        var dataset = supplier.reader().dataset();
        if (dataset.equals(FundInventoryDatasetV1.DATASET)) {
          List<String> isins = (List<String>) input;
          if (isins.size() > largestInventory) {
            return new Failure<>(Scope.SIZE, "RESPONSE_TOO_LARGE");
          }
          inventories.add(isins);
          return new Success<>((M) peers.get(id).values().stream().map(PeerCompositionIntegrationTest::offer).toList());
        }
        if (dataset.equals(FundCompositionDatasetV1.DATASET)) {
          requested.add(id);
          return new Success<>((M) Optional.ofNullable(peers.get(id).get(input)));
        }
        List<Equity> equities = (List<Equity>) input;
        return new Success<>((M) equityResults.stream()
            .filter(_ -> equities.size() == 1 && B.equals(equities.getFirst().isin())).toList());
      }
    };
  }

  /** A provider whose answer is set by the test; without one it does not support the fund. */
  private class Local implements IFundCompositionConnector {
    private final SectorSource source;

    Local(SectorSource source) {
      this.source = source;
    }

    @Override
    public SectorSource getSectorSource() {
      return source;
    }

    @Override
    public List<String> getDatasets() {
      return List.of(source == SectorSource.YAHOO ? "topHoldings" : "holdings");
    }

    @Override
    public boolean isAvailable() {
      return true;
    }

    @Override
    public boolean supports(Security security, SecuritySectorConfig config) {
      return local.containsKey(source);
    }

    @Override
    public CompositionAnswer load(Security security, SecuritySectorConfig config) {
      asked.add(source);
      return local.get(source);
    }

    @Override
    public Duration getPause() {
      return Duration.ZERO;
    }
  }

  // ---- compositions: 40 % A, 20 % B, 30 % bonds of one issuer and 10 % cash

  private static CompositionAnswer mixedFile(LocalDate asOf) {
    return file(asOf, equity(A, "Gtpeer A", "Energy", 40), equity(B, "Gtpeer B", "Health Care", 20),
        bond(BOND, "Gtpeer Bond", 30), cash(10));
  }

  private static CompositionAnswer file(LocalDate asOf, RawPosition... rows) {
    return new CompositionAnswer(SectorOutcome.VALID, new HoldingsContent(List.of(rows)), WeightUnit.PERCENT,
        WeightBasis.WHOLE_FUND, true, asOf, null, Replication.UNKNOWN, null, null, null, 200);
  }

  private static CompositionAnswer failed() {
    return new CompositionAnswer(SectorOutcome.TRANSIENT_FAILURE, null, null, null, false, null, null,
        Replication.UNKNOWN, null, null, "HTTP", 503);
  }

  private static RawPosition equity(String isin, String name, String sector, double weight) {
    return new RawPosition(isin, null, null, name, null, "Equity", sector, weight, null);
  }

  private static RawPosition bond(String isin, String name, double weight) {
    return new RawPosition(isin, null, null, name, null, "Fixed Income", "Treasuries", weight, null);
  }

  private static RawPosition cash(double weight) {
    return new RawPosition(null, null, null, null, null, "Cash", null, weight, null);
  }

  private static Composition mixed(LocalDate asOf) {
    return new Composition(FUND, "MULTI_ASSET", "HOLDINGS", "ISHARES", asOf, asOf.atStartOfDay(), 3, null, null, 1.0,
        1.0, 0.0,
        List.of(new SleeveWeight("EQUITIES", null, 0.6, 0.6), new SleeveWeight("FIXED_INCOME", "SOVEREIGN", 0.3, 0.3),
            new SleeveWeight("HELD", "NON_EQUITY", 0.1, 0.1)),
        List.of(new Holding(A, null, null, 0.4, 0.4), new Holding(B, null, null, 0.2, 0.2)),
        List.of(new Bond(BOND_KEY, "FIXED_INCOME", 0.3, 0.3, null, null)));
  }

  /** The same fund with other equities, consistent only if they add up to 60 %. */
  private static Composition with(Composition fund, List<Holding> equities) {
    return new Composition(fund.isin(), fund.assetClass(), fund.kind(), fund.origin(), fund.asOfDate(),
        fund.fetchedTime(), equities.size() + 1, null, null, 1.0, 1.0, 0.0, fund.weights(), equities, fund.bonds());
  }

  private static Offer offer(Composition row) {
    return new Offer(row.isin(), row.assetClass(), row.kind(), row.origin(), row.asOfDate(), row.fetchedTime(),
        row.rows());
  }

  // ---- the supplier side

  private SharedFundCompositions shared(String sources) {
    return new SharedFundCompositions(new SectorShareSources(() -> Set.of(sources.toUpperCase().split(","))),
        securities, configs, profiles, weights, holdings, bondHoldings, issues, listings, issuers, 10000);
  }

  private List<Offer> find(String sources) {
    return new FundInventoryDatasetProvider(features, shared(sources))
        .answer(new FundInventoryDatasetV1.Query(List.of(FUND, "no isin", SECOND_FUND))).body().offers();
  }

  private Composition composition(String sources) {
    return new FundCompositionDatasetProvider(features, shared(sources))
        .answer(new FundCompositionDatasetV1.Query(FUND)).body().composition();
  }

  private String json(Composition composition) {
    return mapper.writeValueAsString(composition);
  }

  // ---- data

  private void assertPublished(Integer idGNet, LocalDate asOf) {
    SecuritySectorProfile profile = profile();
    assertThat(profile.getSource()).isEqualTo(SectorSource.GTNET);
    assertThat(profile.getIdGNet()).isEqualTo(idGNet);
    assertThat(profile.getAsOfDate()).isEqualTo(asOf);
  }

  private SecuritySectorProfile profile() {
    return profiles.findById(fund.getId()).orElseThrow();
  }

  private double weight(SectorSleeve sleeve, EconomicSector sector) {
    return weights.findByIdSecuritycurrency(fund.getId()).stream()
        .filter(row -> row.getSleeve() == sleeve && row.getSector() == sector)
        .mapToDouble(SecuritySectorWeight::getWeight).sum();
  }

  private BondIssuer issuer() {
    return issuers
        .findById(
            jdbc.queryForObject("SELECT id_bond_issuer FROM bond_issuer WHERE issuer_key = ?", Integer.class, BOND_KEY))
        .orElseThrow();
  }

  private void setSource(SectorSource source) {
    jdbc.update("UPDATE security_sector_profile SET source = ? WHERE id_securitycurrency = ?", source.getValue(),
        fund.getId());
  }

  private void classify(String isin, SectorSource source, String dataset, String sector, String country) {
    inTransaction(() -> {
      EquityIssue issue = issues.findForUpdate(issues.findByIsin(isin).orElseThrow().getIdEquityIssue()).orElseThrow();
      classification.record(issue, source,
          new ClassificationAnswer(SectorOutcome.VALID, dataset, sector, null, country, null, null, 200),
          CountryKind.ISSUER);
      classification.select(issue);
      assertThat(issue.getSector()).isNotNull();
    });
  }

  private void inTransaction(Runnable work) {
    new TransactionTemplate(manager).executeWithoutResult(_ -> work.run());
  }

  private Assetclass assetclass(AssetclassType category, SpecialInvestmentInstruments instrument) {
    return em
        .createQuery("SELECT a FROM Assetclass a WHERE a.categoryType = :category AND "
            + "a.specialInvestmentInstrument = :instrument ORDER BY a.idAssetClass", Assetclass.class)
        .setParameter("category", category.getValue()).setParameter("instrument", instrument.getValue())
        .setMaxResults(1).getSingleResult();
  }

  private Security create(String isin, AssetclassType category, SpecialInvestmentInstruments instrument) {
    return new TransactionTemplate(manager).execute(_ -> {
      var exchange = em.createQuery("SELECT s FROM Stockexchange s ORDER BY s.idStockexchange", Stockexchange.class)
          .setMaxResults(1).getSingleResult();
      Security security = new Security("Gtpeer " + isin, "CHF", assetclass(category, instrument), exchange,
          LocalDate.of(2020, 1, 1), LocalDate.of(2070, 1, 1), null, null, isin);
      security.setLeverageFactor(1);
      security.setCreatedBy(0);
      em.persist(security);
      return security;
    });
  }

  private Integer createPeer(String domain) {
    jdbc.update("INSERT INTO g_net (domain_remote_name, time_zone) VALUES (?, 'UTC')", domain);
    return jdbc.queryForObject("SELECT id_g_net FROM g_net WHERE domain_remote_name = ?", Integer.class, domain);
  }
}
