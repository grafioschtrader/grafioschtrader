package grafioschtrader.sector;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.GNet;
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
import grafioschtrader.connector.sector.EquityIssueKey;
import grafioschtrader.connector.sector.FinanceDatabaseSectorConnector;
import grafioschtrader.connector.sector.IEquitySectorConnector;
import grafioschtrader.connector.sector.SectorShareSources;
import grafioschtrader.connector.sector.SectorSources;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.EquityIssueListing;
import grafioschtrader.entities.EquityIssueObservation;
import grafioschtrader.entities.ProviderValueMap;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.gtnet.EquitySectorDatasetProvider;
import grafioschtrader.gtnet.GTNetSectorExchangeService;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1.Equity;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1.Query;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1.Result;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueListingJpaRepository;
import grafioschtrader.repository.EquityIssueObservationJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.CountryKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorCheck;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import jakarta.persistence.EntityManager;
import tools.jackson.databind.ObjectMapper;

/**
 * The dataset equity-sector on both sides with committed data in the test database. Only the transport between the
 * instances and the requests to the providers are replaced. The loads run on a day long past, so that they reach no
 * other issue of the database.
 */
@GTIntegrationTestContext
@TestPropertySource(properties = { "gt.use.sector=true", "g.background.worker.enabled=false",
    "gt.startup.price.update.task=false" })
class PeerClassificationIntegrationTest {

  private static final LocalDate TODAY = LocalDate.of(2001, 5, 7);
  private static final int REFRESH_DAYS = 90;
  private static final LocalDate REGULAR = TODAY.plusDays(REFRESH_DAYS);
  private static final LocalDate AS_OF = LocalDate.of(2026, 12, 1);
  private static final String UNKNOWN_SECTOR = "TEST_QUANTUM";
  private static final List<String> ISINS = List.of("CH9988770002", "CH9988770010", "CH9988770028", "CH9988770036");
  private static final List<String> FUNDS = List.of("CH9988771000", "CH9988771018");

  @Autowired
  private JdbcTemplate jdbc;
  @Autowired
  private EntityManager em;
  @Autowired
  private PlatformTransactionManager manager;
  @Autowired
  private FeatureConfig features;
  @Autowired
  private EquityIssueJpaRepository issues;
  @Autowired
  private EquityIssueListingJpaRepository listings;
  @Autowired
  private EquityIssueObservationJpaRepository observations;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private EquityIssueService resolver;
  @Autowired
  private EquityObservationService classification;
  @Autowired
  private FinanceDatabaseSectorConnector financeDatabase;
  @Autowired
  private EquityIssueMerger merger;
  @Autowired
  private ObjectMapper mapper;

  /** What a peer answers to a batch; a missing entry does not know the issue, null is a failed request. */
  private final Map<Integer, Function<List<Equity>, List<Result>>> peers = new LinkedHashMap<>();
  private final Map<SectorSource, List<String>> asked = new LinkedHashMap<>();
  private final Map<Integer, List<String>> sent = new LinkedHashMap<>();
  private final Map<String, String> known = new LinkedHashMap<>();
  private SectorOutcome eulerpoolOtherwise = SectorOutcome.NOT_FOUND;
  private Integer publicFund;
  private Integer privateFund;
  private Integer one;
  private Integer two;
  private Integer peerOne;
  private Integer peerTwo;

  @BeforeEach
  void prepare() {
    cleanUp();
    publicFund = createFund(FUNDS.get(0));
    privateFund = createFund(FUNDS.get(1));
    jdbc.update("UPDATE security SET id_tenant_private = (SELECT MIN(id_tenant) FROM tenant) "
        + "WHERE id_securitycurrency = ?", privateFund);
    one = createIssue(ISINS.get(0), publicFund);
    two = createIssue(ISINS.get(1), publicFund);
    peerOne = createPeer("http://sector-one.example");
    peerTwo = createPeer("http://sector-two.example");
  }

  @AfterEach
  void cleanUp() {
    for (String isin : FUNDS) {
      for (Integer id : jdbc.queryForList("SELECT id_securitycurrency FROM security WHERE isin = ?", Integer.class,
          isin)) {
        jdbc.update("DELETE FROM security_sector_profile WHERE id_securitycurrency = ?", id);
        jdbc.update("DELETE FROM task_data_change WHERE id_entity = ?", id);
        jdbc.update("DELETE FROM security WHERE id_securitycurrency = ?", id);
        jdbc.update("DELETE FROM securitycurrency WHERE id_securitycurrency = ?", id);
      }
    }
    jdbc.update("DELETE i FROM equity_issue i JOIN equity_issue_listing l USING (id_equity_issue) WHERE l.symbol LIKE "
        + "'GTPEER%'");
    ISINS.forEach(isin -> jdbc.update("DELETE FROM equity_issue WHERE isin = ?", isin));
    jdbc.update("DELETE FROM provider_value_map WHERE provider_key = ?", UNKNOWN_SECTOR);
    jdbc.update("DELETE FROM g_net WHERE domain_remote_name LIKE 'http://sector-%.example'");
  }

  // ---- order of asking, budget and due date

  @Test
  @DisplayName("The peers learn only what no local source classifies, Yahoo is asked for the rest")
  void eachSourceIsAskedForTheRest() throws Exception {
    createIssue(ISINS.get(2), publicFund);
    createIssue(ISINS.get(3), publicFund);
    known.put("FINDB" + ISINS.get(0), "Energy");
    known.put("EULERPOOL" + ISINS.get(1), "Materials");
    known.put("YAHOO" + ISINS.get(3), "Utilities");
    peers.put(peerOne, answering(ISINS.get(2), "HEALTH_CARE", "ISHARES", "CH"));

    SectorLoadRun run = new SectorLoadRun();
    assertThat(load(500, run)).as("issues charged to the budget").isEqualTo(3);

    assertThat(asked.get(SectorSource.EULERPOOL)).containsExactlyElementsOf(ISINS.subList(1, 4));
    assertThat(sent.get(peerOne)).containsExactlyElementsOf(ISINS.subList(2, 4));
    assertThat(asked.get(SectorSource.YAHOO)).containsExactly(ISINS.get(3));
    assertThat(ISINS.stream().map(isin -> issues.findByIsin(isin).orElseThrow().getSectorSource()))
        .containsExactly(SectorSource.FINDB, SectorSource.EULERPOOL, SectorSource.GTNET, SectorSource.YAHOO);
    assertThat(run.diagnostics()).contains("GTNET: usable=1 notFound=1 failed=0 stopped=false",
        "GTNET notFound: " + ISINS.get(3));
  }

  @Test
  @DisplayName("A stored local sector keeps the issue from the peers, even while its source fails")
  void storedLocalSectorIsNotDisclosed() throws Exception {
    known.put("EULERPOOL" + ISINS.get(0), "Energy");
    load(500, new SectorLoadRun());
    known.clear();
    eulerpoolOtherwise = SectorOutcome.TRANSIENT_FAILURE;
    peers.put(peerOne, answering(ISINS.get(0), "HEALTH_CARE", "ISHARES", null));
    makeDue();
    load(500, new SectorLoadRun());

    assertThat(sent.get(peerOne)).containsExactly(ISINS.get(1));
    EquityIssue issue = issue(one);
    assertThat(issue.getSector()).isEqualTo(EconomicSector.ENERGY);
    assertThat(issue.getClassifyDue()).as("the failed source is asked again with the next load").isEqualTo(TODAY);

    eulerpoolOtherwise = SectorOutcome.NOT_FOUND;
    makeDue();
    load(500, new SectorLoadRun());
    assertThat(issue(one).getSectorSource()).as("the local source has withdrawn its sector")
        .isEqualTo(SectorSource.GTNET);
  }

  @Test
  @DisplayName("Without a budget a peer still classifies an issue until the regular due date; the rest stays due")
  void exhaustedBudget() throws Exception {
    peers.put(peerOne, answering(ISINS.get(0), "HEALTH_CARE", "ISHARES", null));
    assertThat(load(0, new SectorLoadRun())).isZero();
    assertThat(asked).doesNotContainKeys(SectorSource.EULERPOOL, SectorSource.YAHOO);
    assertThat(issue(one).getSector()).isEqualTo(EconomicSector.HEALTH_CARE);
    assertThat(issue(one).getClassifyDue()).isEqualTo(REGULAR);
    assertThat(issue(two).getClassifyDue()).isEqualTo(TODAY);

    eulerpoolOtherwise = SectorOutcome.TRANSIENT_FAILURE;
    makeDue();
    load(500, new SectorLoadRun());
    assertThat(issue(one).getClassifyDue()).as("a failed local source may replace the peer with the next load")
        .isEqualTo(TODAY);
  }

  // ---- replacing and withdrawing

  @Test
  @DisplayName("Only the peer of the stored content withdraws it, and only with a valid answer")
  void replacingAndWithdrawing() throws Exception {
    String isin = ISINS.get(0);
    peers.put(peerOne, answering(isin, "ENERGY", "ISHARES", "CH"));
    peers.put(peerTwo, _ -> List.of());
    assertStored(EconomicSector.ENERGY, "CH", peerOne, SectorSource.ISHARES);

    // An invalid row and a repeated position are no answer
    peers.put(peerOne, batch -> List
        .of(new Result(position(batch, isin), "UTILITIES", "ISHARES", LocalDate.of(2999, 1, 1), null, null)));
    assertStored(EconomicSector.ENERGY, "CH", peerOne, SectorSource.ISHARES);
    peers.put(peerOne, answering(isin, "UTILITIES", "GTNET", null));
    assertStored(EconomicSector.ENERGY, "CH", peerOne, SectorSource.ISHARES);
    peers.put(peerOne, batch -> List.of(new Result(position(batch, isin), "UTILITIES", "ISHARES", null, null, null),
        new Result(position(batch, isin), null, null, null, null, "DE")));
    assertStored(EconomicSector.ENERGY, "CH", peerOne, SectorSource.ISHARES);

    // The country of another peer is not added while the peer of the sector is silent
    peers.put(peerOne, null);
    peers.put(peerTwo, answering(isin, null, null, "DE"));
    assertStored(EconomicSector.ENERGY, "CH", peerOne, SectorSource.ISHARES);

    // A mapped sector of another peer replaces everything
    peers.put(peerTwo, answering(isin, "UTILITIES", "SOURCE_OF_A_NEWER_VERSION", null));
    assertStored(EconomicSector.UTILITIES, null, peerTwo, null);

    // The peer of the sector no longer knows the issue, another one knows its country
    peers.put(peerOne, answering(isin, null, null, "FR"));
    peers.put(peerTwo, _ -> List.of());
    assertStored(null, "FR", peerOne, null);

    // A stored country survives the silence of its peer, unless another peer has a statement
    peers.put(peerOne, null);
    assertStored(null, "FR", peerOne, null);
    peers.put(peerTwo, answering(isin, null, null, "IT"));
    assertStored(null, "IT", peerTwo, null);

    peers.put(peerTwo, _ -> List.of());
    assertStored(null, null, null, null);
    assertThat(peerRow(one).getOutcome()).isEqualTo(SectorOutcome.NOT_FOUND);
    assertThat(issue(one).getCountrySource()).isNull();
  }

  /** Repeats the load and compares issue and observation of the first ISIN. */
  private void assertStored(EconomicSector sector, String country, Integer idGNet, SectorSource origin)
      throws InterruptedException {
    makeDue();
    load(500, new SectorLoadRun());
    EquityIssue issue = issue(one);
    assertThat(issue.getSector()).isEqualTo(sector);
    assertThat(issue.getCountryCode()).isEqualTo(country);
    EquityIssueObservation row = peerRow(one);
    assertThat(row.getSector()).isEqualTo(sector);
    assertThat(row.getIdGNet()).isEqualTo(idGNet);
    assertThat(row.getOriginSource()).isEqualTo(origin);
  }

  @Test
  @DisplayName("The sector outlives the peer it came from")
  void deletedPeer() throws Exception {
    peers.put(peerOne, answering(ISINS.get(0), "ENERGY", "ISHARES", null));
    load(500, new SectorLoadRun());
    jdbc.update("DELETE FROM g_net WHERE id_g_net = ?", peerOne);
    peers.clear();
    peers.put(peerTwo, _ -> List.of());
    assertStored(EconomicSector.ENERGY, null, null, SectorSource.ISHARES);
  }

  @Test
  @DisplayName("A sector of a newer version leaves the issue to the others and can be mapped")
  void unknownSector() throws Exception {
    peers.put(peerOne, answering(ISINS.get(0), UNKNOWN_SECTOR, "ISHARES", null));
    peers.put(peerTwo, _ -> List.of());
    load(500, new SectorLoadRun());
    assertThat(sent.get(peerTwo)).contains(ISINS.get(0));
    assertThat(asked.get(SectorSource.YAHOO)).contains(ISINS.get(0));
    assertThat(issue(one).getSector()).isNull();
    assertThat(observations.findUnmapped()).extracting(EquityIssueObservation::getRawKey).contains(UNKNOWN_SECTOR);

    saveMapping(SectorSource.GTNET, "sector");
    assertThat(issue(one).getSector()).isEqualTo(EconomicSector.TECHNOLOGY);
    assertThat(issue(one).getSectorSource()).isEqualTo(SectorSource.GTNET);
  }

  @Test
  @DisplayName("A batch the peer finds too large is halved, a refusal ends the questions to this peer")
  void sizeAndRefusal() throws Exception {
    createIssue(ISINS.get(2), publicFund);
    peers.put(peerOne, batch -> batch.size() > 1 ? List.of(new Result(-1, null, null, null, null, null))
        : answering(ISINS.get(2), "ENERGY", "ISHARES", null).apply(batch));
    load(500, new SectorLoadRun());
    assertThat(issues.findByIsin(ISINS.get(2)).orElseThrow().getSector()).isEqualTo(EconomicSector.ENERGY);
  }

  // ---- public use and origin of each field

  @Test
  @DisplayName("An issue of a public fund is asked and answered; without the fund it is private and unknown")
  void publicUse() throws Exception {
    hold(privateFund, one);
    classify(one, SectorSource.FINDB, "HEALTH_CARE");
    assertThat(answer(new Equity(ISINS.get(0), null, null))).extracting(Result::sector).containsExactly("HEALTH_CARE");
    assertThat(issues.publicUse(List.of(one, two))).containsExactlyInAnyOrder(one, two);

    jdbc.update("DELETE FROM fund_holding WHERE id_securitycurrency = ? AND id_equity_issue = ?", publicFund, one);
    assertThat(answer(new Equity(ISINS.get(0), null, null))).isEmpty();

    // The due issues were read with the public fund, which is removed before the first message
    jdbc.update("DELETE FROM equity_issue_observation WHERE id_equity_issue = ?", one);
    jdbc.update("UPDATE equity_issue SET sector = NULL, sector_source = NULL WHERE id_equity_issue = ?", one);
    hold(publicFund, one);
    peers.put(peerOne, _ -> List.of());
    makeDue();
    beforeTheMessage = () -> jdbc
        .update("DELETE FROM fund_holding WHERE id_securitycurrency = ? AND id_equity_issue = ?", publicFund, one);
    load(500, new SectorLoadRun());
    assertThat(sent.get(peerOne)).containsExactly(ISINS.get(1));
  }

  @Test
  @DisplayName("Every field is supplied only with a shareable origin of its own")
  void originDecidesForEveryField() {
    inTransaction(() -> {
      EquityIssue issue = issues.findForUpdate(one).orElseThrow();
      issue.setSector(EconomicSector.ENERGY);
      issue.setSectorSource(SectorSource.MANUAL);
      issue.setCountryCode("CH");
      issue.setCountrySource(SectorSource.FINDB);
      issue.setCountryKind(CountryKind.LOCATION_OF_RISK);
      issue.setName("Text of a user", SectorSource.HOLDINGS_FILE);
      listing(one, "GTPEER.A", false);
      listing(one, "GTPEER.B", true);
    });
    var byIsin = new Equity(ISINS.get(0), null, null);
    assertThat(answer(byIsin)).as("neither origin may be shared").isEmpty();
    assertThat(answer("manual,holdings_file", byIsin)).singleElement().satisfies(result -> {
      assertThat(result.sector()).isEqualTo("ENERGY");
      assertThat(result.origin()).isEqualTo("MANUAL");
      assertThat(result.name()).isNull();
      assertThat(result.country()).isNull();
    });

    classify(one, SectorSource.FINDB, "Unmapped");
    inTransaction(() -> issues.findForUpdate(one).orElseThrow().setCountryKind(CountryKind.ISSUER));
    var byListing = new Equity(null, "XSWX", "gtpeer-a");
    assertThat(answer(new Equity("CH0000000000", null, null), byListing)).singleElement().satisfies(result -> {
      assertThat(result.position()).isEqualTo(1);
      assertThat(result.sector()).isNull();
      assertThat(result.origin()).isNull();
      assertThat(result.country()).isEqualTo("CH");
    });
    assertThat(answer(new Equity(null, "XSWX", "GTPEER.B"))).as("blocked listing").isEmpty();
    assertThat(answer(new Equity(ISINS.get(0), "XSWX", "GTPEER.A"), null)).as("two identifiers, none").isEmpty();
  }

  @Test
  @DisplayName("What came from one peer is not passed on to the next, the local observation below it is")
  void nothingOfAPeerIsPassedOn() throws Exception {
    peers.put(peerOne,
        batch -> List.of(new Result(position(batch, ISINS.get(0)), "ENERGY", "ISHARES", AS_OF, "Name from A", "CH")));
    load(500, new SectorLoadRun());
    assertThat(issue(one).getName()).isEqualTo("Name from A");
    assertThat(issue(one).getNameSource()).isEqualTo(SectorSource.GTNET);
    var provider = provider("gtnet,derived,proxy,yahoo,ishares,findb");
    String message = mapper
        .writeValueAsString(provider.answer(new Query(List.of(new Equity(ISINS.get(0), null, null)))).body());
    assertThat(message).isEqualTo("{\"results\":[]}");
  }

  // ---- observations

  @Test
  @DisplayName("A local sector replaces that of a peer, which neither confirms nor contradicts it")
  void precedence() {
    inTransaction(() -> {
      EquityIssue issue = issues.findForUpdate(one).orElseThrow();
      issue.setName("Local name", SectorSource.EULERPOOL);
      classification.record(issue, SectorSource.ISHARES, valid("sector", null, "Germany"),
          CountryKind.LOCATION_OF_RISK);
      classification.select(issue);
      assertThat(issue.getCountryCode()).isEqualTo("DE");

      var statement = new PeerClassification();
      statement.add(peerOne, new PeerClassification.Statement(peerOne, EconomicSector.ENERGY, "ENERGY",
          SectorSource.ISHARES, AS_OF, "Name of the peer", "CH"));
      classification.recordPeers(issue, statement);
      classification.select(issue);
      assertThat(issue.getSector()).isEqualTo(EconomicSector.ENERGY);
      assertThat(issue.getSectorAsOf()).isEqualTo(AS_OF);
      assertThat(issue.getSectorCheck()).isEqualTo(SectorCheck.UNCHECKED);
      assertThat(issue.getName()).isEqualTo("Local name");
      assertThat(issue.getCountryCode()).as("an issuer country wins over a location of risk").isEqualTo("CH");

      classification.record(issue, SectorSource.YAHOO, valid("assetProfile", "Utilities", "France"),
          CountryKind.ISSUER);
      classification.select(issue);
      assertThat(issue.getSectorSource()).isEqualTo(SectorSource.YAHOO);
      assertThat(issue.getSectorCheck()).isEqualTo(SectorCheck.UNCHECKED);
      assertThat(issue.getCountryCode()).isEqualTo("FR");
    });
  }

  @Test
  @DisplayName("A failure keeps the last answer, and its unknown key can still be mapped")
  void failureKeepsTheAnswer() {
    inTransaction(() -> {
      EquityIssue issue = issues.findForUpdate(one).orElseThrow();
      classification.record(issue, SectorSource.YAHOO, valid("assetProfile", UNKNOWN_SECTOR, "France"),
          CountryKind.ISSUER);
      classification.record(issue, SectorSource.YAHOO, new ClassificationAnswer(SectorOutcome.TRANSIENT_FAILURE,
          "assetProfile", null, null, null, null, "HTTP", 503), CountryKind.ISSUER);
      classification.select(issue);
    });
    EquityIssueObservation row = observations.findByIdEquityIssue(one).getFirst();
    assertThat(row.getOutcome()).isEqualTo(SectorOutcome.TRANSIENT_FAILURE);
    assertThat(row.getHttpStatus()).isEqualTo((short) 503);
    assertThat(row.getRawKey()).isEqualTo(UNKNOWN_SECTOR);
    assertThat(issue(one).getCountryCode()).isEqualTo("FR");
    assertThat(observations.findUnmapped()).extracting(EquityIssueObservation::getIdEquityIssue).contains(one);

    saveMapping(SectorSource.YAHOO, "assetProfile");
    assertThat(issue(one).getSector()).isEqualTo(EconomicSector.TECHNOLOGY);
  }

  @Test
  @DisplayName("A merge keeps the later answer as a whole, not the later attempt")
  void mergeKeepsTheLaterAnswer() {
    LocalDateTime noon = LocalDateTime.of(2026, 12, 1, 12, 0);
    Integer listed = createIssue(null, publicFund);
    inTransaction(() -> {
      listing(listed, "GTPEER.C", false);
      observations.save(peerRow(listed, "ENERGY", EconomicSector.ENERGY, "CH", noon, noon, peerTwo));
      observations.save(
          peerRow(one, "UTILITIES", EconomicSector.UTILITIES, "DE", noon.plusDays(5), noon.minusDays(1), peerOne));
    });
    inTransaction(() -> assertThat(
        merger.merge(issues.findForUpdate(listed).orElseThrow(), issues.findForUpdate(one).orElseThrow())).isTrue());
    EquityIssueObservation row = peerRow(one);
    assertThat(row.getSector()).isEqualTo(EconomicSector.ENERGY);
    assertThat(row.getAnswerTime()).isEqualTo(noon);
    assertThat(row.getOriginSource()).isEqualTo(SectorSource.ISHARES);
    assertThat(row.getIdGNet()).isEqualTo(peerTwo);
    assertThat(row.getCountryKey()).isEqualTo("CH");
    assertThat(row.getCountryKind()).isEqualTo(CountryKind.ISSUER);
    assertThat(issue(one).getCountryKind()).isEqualTo(CountryKind.ISSUER);
  }

  private static EquityIssueObservation peerRow(Integer issue, String key, EconomicSector sector, String country,
      LocalDateTime attempt, LocalDateTime answer, Integer idGNet) {
    var row = new EquityIssueObservation();
    row.setIdEquityIssue(issue);
    row.setSource(SectorSource.GTNET);
    row.setDataset(EquityObservationService.PEER_DATASET);
    row.setRawKey(key);
    row.setSector(sector);
    row.setCountryKey(country);
    row.setCountryCode(country);
    row.setCountryKind(CountryKind.ISSUER);
    row.setOutcome(SectorOutcome.VALID);
    row.setAttemptTime(attempt);
    row.setAnswerTime(answer);
    row.setOriginSource(SectorSource.ISHARES);
    row.setIdGNet(idGNet);
    return row;
  }

  // ---- the load with replaced transports

  private Runnable beforeTheMessage = () -> {
  };

  private int load(int budget, SectorLoadRun run) throws InterruptedException {
    asked.clear();
    sent.clear();
    var client = new GNetDatasetClient(null, null, null, null, null, null, null, null, null) {
      @Override
      public <I, M> List<GNetDatasetSupplier<I, M>> suppliers(GNetDatasetSession session,
          GNetDatasetContract<I, M> contract) {
        beforeTheMessage.run();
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
        Integer id = supplier.peer().getIdGNet();
        List<Equity> batch = (List<Equity>) input;
        sent.computeIfAbsent(id, _ -> new ArrayList<>()).addAll(batch.stream().map(Equity::isin).toList());
        if (peers.get(id) == null) {
          return new Failure<>(Scope.QUERY, "UNREADABLE_RESPONSE");
        }
        List<Result> results = peers.get(id).apply(batch);
        return results.stream().anyMatch(row -> row.position() < 0) ? new Failure<>(Scope.SIZE, "RESPONSE_TOO_LARGE")
            : new Success<>((M) results);
      }
    };
    var exchange = new GTNetSectorExchangeService(client, new SectorSources(features, () -> Set.of("GTNET")), issues,
        listings, classification);
    return new EquityClassificationService(features, issues, listings, observations, securities, resolver,
        classification, financeDatabase,
        List.of(connector(SectorSource.YAHOO, "assetProfile"), connector(SectorSource.FINDB, "sector"),
            connector(SectorSource.EULERPOOL, "sector")),
        exchange, manager, budget).classifyDue(TODAY, REFRESH_DAYS, run, null);
  }

  /** A provider that knows the sectors of {@link #known} and records the ISINs it was asked for. */
  private IEquitySectorConnector connector(SectorSource source, String dataset) {
    return new IEquitySectorConnector() {
      @Override
      public SectorSource getSectorSource() {
        return source;
      }

      @Override
      public boolean isAvailable() {
        return true;
      }

      @Override
      public boolean supports(EquityIssueKey key) {
        return key.isin() != null;
      }

      @Override
      public ClassificationAnswer classify(EquityIssueKey key) {
        asked.computeIfAbsent(source, _ -> new ArrayList<>()).add(key.isin());
        String sector = known.get(source.name() + key.isin());
        SectorOutcome otherwise = source == SectorSource.EULERPOOL ? eulerpoolOtherwise : SectorOutcome.NOT_FOUND;
        return new ClassificationAnswer(sector == null ? otherwise : SectorOutcome.VALID, dataset, sector, null, null,
            null, null, 200);
      }

      @Override
      public Duration getPause() {
        return Duration.ZERO;
      }
    };
  }

  private static Function<List<Equity>, List<Result>> answering(String isin, String sector, String origin,
      String country) {
    return batch -> position(batch, isin) < 0 ? List.of()
        : List.of(new Result(position(batch, isin), sector, origin, AS_OF, null, country));
  }

  /** The order of a batch depends on what is missing, so a peer finds its row by the ISIN. */
  private static int position(List<Equity> batch, String isin) {
    return batch.stream().map(Equity::isin).toList().indexOf(isin);
  }

  // ---- the supplier

  private List<Result> answer(Equity... equities) {
    return answer("ishares,findb", equities);
  }

  private List<Result> answer(String shared, Equity... equities) {
    return provider(shared).answer(new Query(Arrays.asList(equities))).body().results();
  }

  private EquitySectorDatasetProvider provider(String shared) {
    return new EquitySectorDatasetProvider(features,
        new SectorShareSources(() -> Set.of(shared.toUpperCase().split(","))), issues, listings, observations);
  }

  // ---- data

  private void classify(Integer id, SectorSource source, String key) {
    inTransaction(() -> {
      EquityIssue issue = issues.findForUpdate(id).orElseThrow();
      EquityIssueObservation row = classification.record(issue, source, valid("sector", key, null), CountryKind.ISSUER);
      if ("HEALTH_CARE".equals(key)) {
        row.setSector(EconomicSector.HEALTH_CARE);
        observations.flush();
      }
      classification.select(issue);
    });
  }

  private static ClassificationAnswer valid(String dataset, String key, String country) {
    return new ClassificationAnswer(SectorOutcome.VALID, dataset, key, null, country, null, null, 200);
  }

  private void saveMapping(SectorSource source, String dataset) {
    var mapping = new ProviderValueMap();
    mapping.setSource(source);
    mapping.setDataset(dataset);
    mapping.setProviderKey(UNKNOWN_SECTOR);
    mapping.setTarget(EconomicSector.TECHNOLOGY.name());
    classification.saveMapping(mapping);
  }

  private EquityIssue issue(Integer id) {
    return issues.findById(id).orElseThrow();
  }

  private EquityIssueObservation peerRow(Integer id) {
    return observations.findByIdEquityIssue(id).stream().filter(row -> row.getSource() == SectorSource.GTNET)
        .findFirst().orElseThrow();
  }

  private void makeDue() {
    ISINS.forEach(isin -> jdbc.update("UPDATE equity_issue SET classify_due = ? WHERE isin = ?", TODAY, isin));
  }

  private void inTransaction(Runnable work) {
    new TransactionTemplate(manager).executeWithoutResult(_ -> work.run());
  }

  private void listing(Integer id, String symbol, boolean blocked) {
    var listing = new EquityIssueListing();
    listing.setIdEquityIssue(id);
    listing.setMic("XSWX");
    listing.setSymbol(symbol);
    listing.setRawSymbol(symbol);
    listing.setSource(SectorSource.ISHARES);
    listing.setBlocked(blocked);
    listings.save(listing);
  }

  private Integer createIssue(String isin, Integer fund) {
    var issue = new EquityIssue();
    issue.setIsin(isin);
    issue.setClassifyDue(TODAY);
    issue.setUpdatedTime(LocalDateTime.now(ZoneOffset.UTC));
    issue.setSectorCheck(SectorCheck.UNCHECKED);
    Integer id = issues.save(issue).getIdEquityIssue();
    hold(fund, id);
    return id;
  }

  private void hold(Integer fund, Integer issue) {
    jdbc.update("INSERT INTO fund_holding (id_securitycurrency, id_equity_issue, weight, gross_weight) "
        + "VALUES (?, ?, 0.1, 0.1)", fund, issue);
  }

  private Integer createFund(String isin) {
    Integer id = new TransactionTemplate(manager).execute(_ -> {
      var assetclass = em.createQuery("SELECT a FROM Assetclass a ORDER BY a.idAssetClass", Assetclass.class)
          .setMaxResults(1).getSingleResult();
      var exchange = em.createQuery("SELECT s FROM Stockexchange s ORDER BY s.idStockexchange", Stockexchange.class)
          .setMaxResults(1).getSingleResult();
      Security security = new Security("Peer fund " + isin, "CHF", assetclass, exchange, LocalDate.of(2020, 1, 1),
          LocalDate.of(2070, 1, 1), null, "GTPEERF", isin);
      security.setLeverageFactor(1);
      security.setCreatedBy(0);
      em.persist(security);
      return security.getIdSecuritycurrency();
    });
    jdbc.update("""
        INSERT INTO security_sector_profile (id_securitycurrency, source, composition_kind, sector_assignment, quality,
          fetched_time, computed_time, content_hash) VALUES (?, 4, 1, 1, 1, NOW(), NOW(), REPEAT('a', 64))""", id);
    return id;
  }

  private Integer createPeer(String domain) {
    jdbc.update("INSERT INTO g_net (domain_remote_name, time_zone) VALUES (?, 'UTC')", domain);
    return jdbc.queryForObject("SELECT id_g_net FROM g_net WHERE domain_remote_name = ?", Integer.class, domain);
  }
}
