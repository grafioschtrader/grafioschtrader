package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.IntStream;

import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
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
import grafioschtrader.connector.instrument.IFeedConnector.FeedSupport;
import grafioschtrader.connector.instrument.generic.GenericFeedConnector;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.PeerConnectorMatcher;
import grafioschtrader.gtnet.PeerListing;
import grafioschtrader.gtnet.PeerListing.PeerFeed;
import grafioschtrader.gtnet.SecurityStateDatasetProvider;
import grafioschtrader.gtnet.SecurityStatePeerService;
import grafioschtrader.gtnet.SecurityStatePeerService.PeerStates;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.Feed;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.FeedUse;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.Listing;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.Query;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.State;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.types.DistributionFrequency;
import grafioschtrader.types.HistoryquoteCreateType;
import tools.jackson.databind.ObjectMapper;

/** The dataset security-state on both sides; only the transport between the instances is replaced. */
@GTIntegrationTestContext
class SecurityStatePeerIntegrationTest extends SecurityActionHintTestBase {

  private static final LocalDate TODAY = LocalDate.now(ZoneOffset.UTC);
  private static final LocalDate SILENT = LocalDate.of(2026, 6, 8);

  @Autowired
  private SecurityStateDatasetProvider provider;
  @Autowired
  private PeerConnectorMatcher matcher;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private ObjectMapper objectMapper;

  @AfterEach
  void deleteStates() {
    for (Security security : List.of(a, b, c, d)) {
      jdbc.update("DELETE FROM bankrupt_security WHERE id_securitycurrency = ?", security.getId());
      jdbc.update("DELETE FROM historyquote WHERE id_securitycurrency = ?", security.getId());
    }
  }

  @Test
  @DisplayName("A marked security keeps the day of its last delivered price, and its note never travels")
  void suppliesAMarkedSecurity() {
    quote(a, SILENT.minusDays(3), HistoryquoteCreateType.CONNECTOR_CREATED);
    quote(a, TODAY.minusDays(1), HistoryquoteCreateType.FILLED_CLOSED_LINEAR_TRADING_DAY);
    jdbc.update("""
        INSERT INTO bankrupt_security (id_securitycurrency, no_data_since, no_trading_since, note, created_by,
          creation_time, last_modified_by, last_modified_time, version)
        VALUES (?, ?, NULL, 'told by somebody', 1, UTC_TIMESTAMP(), 1, UTC_TIMESTAMP(), 0)""", a.getId(), SILENT);
    change(a, security -> {
      security.setIdConnectorHistory("gt.datafeed.yahoo");
      security.setUrlHistoryExtend("ABC.DE");
      security.setRetryHistoryLoad((short) 1000);
    });
    var answer = provider.answer(query(a, a)).body();
    assertThat(answer.states()).singleElement().satisfies(state -> {
      assertThat(state.mic()).isEqualTo(a.getStockexchange().getMic());
      assertThat(state.lastPriceDate()).isEqualTo(SILENT.minusDays(3));
      assertThat(state.noDataSince()).isEqualTo(SILENT);
      assertThat(state.noTradingSince()).isNull();
      assertThat(state.replaced()).isNull();
      assertThat(state.feeds()).containsExactly(new Feed("HISTORY", "yahoo", "ABC.DE", null, null, true));
    });
    assertThat(objectMapper.writeValueAsString(answer)).doesNotContain("told by somebody", "null")
        .contains("\"noDataSince\":\"2026-06-08\"");
  }

  @Test
  @DisplayName("An ended and a replaced security state it, a private and an unknown one are both missing")
  void suppliesEndedAndReplaced() {
    change(a, security -> security.setActiveToDate(SILENT));
    record(b, c, STEP_1, 1, 1);
    Integer idTenant = jdbc.queryForObject("SELECT MIN(id_tenant) FROM tenant", Integer.class);
    change(d, security -> security.setIdTenantPrivate(idTenant));
    List<State> states = provider.answer(query(a, b, d)).body().states();
    assertThat(states).extracting(State::isin).containsExactlyInAnyOrder(a.getIsin(), b.getIsin());
    assertThat(states).filteredOn(state -> state.isin().equals(a.getIsin())).singleElement()
        .satisfies(state -> assertThat(state.activeToDate()).isEqualTo(SILENT));
    assertThat(states).filteredOn(state -> state.isin().equals(b.getIsin())).singleElement()
        .satisfies(state -> assertThat(state.replaced()).isTrue());
    assertThat(provider.answer(new Query(List.of(new Listing(a.getIsin(), "JPY")))).body().states()).isEmpty();
  }

  @Test
  @DisplayName("Many securities need as many statements as one")
  void constantNumberOfStatements() {
    List<Listing> many = jdbc.query("""
        SELECT isin, currency FROM security WHERE isin IS NOT NULL AND id_tenant_private IS NULL
          AND id_link_securitycurrency IS NULL ORDER BY isin LIMIT 100""",
        (row, _) -> new Listing(row.getString(1), row.getString(2)));
    provider.answer(new Query(many));
    assertThat(provider.answer(new Query(many)).body().states()).hasSize(many.size());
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

  @Test
  @DisplayName("What a peer was not asked for, states twice or cannot be true is left out")
  void checksTheAnswers() {
    State doubtful = new State(a.getIsin(), "CHF", "XETR", SILENT, TODAY.plusDays(2), "DF_SOMETIMES",
        TODAY.plusDays(1), LocalDate.of(1900, 1, 1), null,
        Arrays.asList(new Feed("HISTORY", "yahoo", " ABC.DE ", null, null, null),
            new Feed("DIVIDEND", "yahoo", null, null, null, null),
            new Feed("DIVIDEND", "eodhd", null, null, null, null), new Feed("SPLIT", "yahoo", null, null, null, null),
            null, new Feed("INTRADAY", "a-family-nobody-has", null, null, null, true)));
    PeerStates states = ask(Map.of("one.example", _ -> Arrays.asList(doubtful, state(b, "XETR"), state(b, "XFRA"),
        state(d, "XETR"), null)), a, b);
    assertThat(states.listings()).containsOnlyKeys(a.getId());
    assertThat(states.listingsOf(a.getId())).containsExactly(new PeerListing("one.example", SILENT, null, false, null,
        "XETR", null, null, null, List.of(new PeerFeed(FeedUse.HISTORY, "gt.datafeed.yahoo", "ABC.DE", false),
            new PeerFeed(FeedUse.INTRADAY, null, null, true))));
    assertThat(states.unanswered()).isEmpty();
  }

  @Test
  @DisplayName("Two peers are kept apart; the securities a failed one was asked for count as unanswered")
  void peerWithoutAnswer() {
    Map<String, Function<List<Listing>, List<State>>> peers = new LinkedHashMap<>();
    peers.put("one.example", _ -> List.of(state(a, "XETR")));
    peers.put("two.example", _ -> null);
    PeerStates states = ask(peers, a, b);
    assertThat(states.peers()).containsExactlyInAnyOrder(1, 2);
    assertThat(states.listingsOf(a.getId())).extracting(PeerListing::domain).containsExactly("one.example");
    assertThat(states.unansweredOf(a.getId())).isEqualTo(1);
    assertThat(states.unansweredOf(b.getId())).as("unknown at one, no answer of two").isEqualTo(1);
  }

  @Test
  @DisplayName("A private security is not asked for")
  void asksForNoPrivateSecurity() {
    Integer idTenant = jdbc.queryForObject("SELECT MIN(id_tenant) FROM tenant", Integer.class);
    change(a, security -> security.setIdTenantPrivate(idTenant));
    List<Listing> asked = new ArrayList<>();
    ask(Map.of("one.example", listings -> {
      asked.addAll(listings);
      return List.of();
    }), a, b);
    assertThat(asked).containsExactly(new Listing(b.getIsin(), "CHF"));
  }

  @Test
  @DisplayName("A generic connector corresponds only with the same domain and pattern, and only for a use it serves")
  void matchesGenericConnectors() {
    GenericFeedConnector generic = securities.getFeedConnectors().stream()
        .filter(GenericFeedConnector.class::isInstance).map(GenericFeedConnector.class::cast)
        .filter(connector -> connector.getConnectorDef().getEndpoints().stream()
            .anyMatch(SecurityStatePeerIntegrationTest::isSecurityHistory))
        .findFirst().orElseThrow();
    GenericConnectorDef def = generic.getConnectorDef();
    String family = def.getShortId();
    assertThat(matcher.match(family, def.getDomainUrl(), def.getRegexUrlPattern(), FeedSupport.FS_HISTORY))
        .contains(generic.getID());
    assertThat(matcher.match(family, null, null, FeedSupport.FS_HISTORY)).isEmpty();
    assertThat(matcher.match(family, "https://elsewhere.example", def.getRegexUrlPattern(), FeedSupport.FS_HISTORY))
        .isEmpty();
    assertThat(matcher.match(family, def.getDomainUrl(), def.getRegexUrlPattern(), FeedSupport.FS_DIVIDEND)).isEmpty();
    assertThat(matcher.match("yahoo", null, null, FeedSupport.FS_DIVIDEND)).contains("gt.datafeed.yahoo");
    assertThat(matcher.match("yahoo", "https://elsewhere.example", null, FeedSupport.FS_HISTORY)).isEmpty();
  }

  @Test
  @DisplayName("A generic connector that loads only currency pairs does not correspond for a security")
  void endpointForCurrencyPairsOnly() {
    GenericFeedConnector generic = securities.getFeedConnectors().stream()
        .filter(GenericFeedConnector.class::isInstance).map(GenericFeedConnector.class::cast)
        .filter(connector -> connector.getConnectorDef().getEndpoints().stream()
            .anyMatch(SecurityStatePeerIntegrationTest::isSecurityHistory))
        .findFirst().orElseThrow();
    GenericConnectorDef def = generic.getConnectorDef();
    List<GenericConnectorEndpoint> changed = def.getEndpoints().stream()
        .filter(SecurityStatePeerIntegrationTest::isSecurityHistory).toList();
    // The connector is shared by the whole test context, so its endpoint gets its type back
    changed.forEach(endpoint -> endpoint.setInstrumentType("CURRENCY"));
    try {
      assertThat(matcher.match(def.getShortId(), def.getDomainUrl(), def.getRegexUrlPattern(), FeedSupport.FS_HISTORY))
          .isEmpty();
    } finally {
      changed.forEach(endpoint -> endpoint.setInstrumentType("SECURITY"));
    }
    assertThat(matcher.match(def.getShortId(), def.getDomainUrl(), def.getRegexUrlPattern(), FeedSupport.FS_HISTORY))
        .contains(generic.getID());
  }

  private static boolean isSecurityHistory(GenericConnectorEndpoint endpoint) {
    return "FS_HISTORY".equals(endpoint.getFeedSupport()) && "SECURITY".equals(endpoint.getInstrumentType());
  }

  private void quote(Security security, LocalDate date, HistoryquoteCreateType type) {
    jdbc.update("INSERT INTO historyquote (id_securitycurrency, date, close, create_type) VALUES (?, ?, 10, ?)",
        security.getId(), date, type.getValue());
  }

  private static Query query(Security... wanted) {
    return new Query(Arrays.stream(wanted).map(s -> new Listing(s.getIsin(), s.getCurrency())).toList());
  }

  private static State state(Security security, String mic) {
    return new State(security.getIsin(), security.getCurrency(), mic, null, null,
        DistributionFrequency.DF_YEAR.name(), null, null, null, null);
  }

  /** A peer that returns null does not answer. */
  private PeerStates ask(Map<String, Function<List<Listing>, List<State>>> peers, Security... wanted) {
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
        List<State> states = peers.get(supplier.peer().getDomainRemoteName()).apply((List<Listing>) input);
        return states == null ? new Failure<>(Scope.PEER, "no answer") : new Success<>((M) states);
      }
    };
    return new SecurityStatePeerService(client, securities, matcher)
        .ask(Arrays.stream(wanted).map(Security::getId).toList());
  }
}
