package grafioschtrader.connector.instrument.generic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.IntStream;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.GNet;
import grafiosch.entities.User;
import grafiosch.gnet.dataset.GNetDatasetClient;
import grafiosch.gnet.dataset.GNetDatasetContract;
import grafiosch.gnet.dataset.GNetDatasetResult;
import grafiosch.gnet.dataset.GNetDatasetResult.Failure;
import grafiosch.gnet.dataset.GNetDatasetResult.Scope;
import grafiosch.gnet.dataset.GNetDatasetResult.Success;
import grafiosch.gnet.dataset.GNetDatasetSession;
import grafiosch.gnet.dataset.GNetDatasetSupplier;
import grafiosch.repository.UserJpaRepository;
import grafiosch.security.UserAuthentication;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.connector.instrument.generic.ConnectorOfferComparator.OfferState;
import grafioschtrader.connector.instrument.generic.ConnectorOfferService.OfferPreview;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.gtnet.GenericConnectorDatasetProvider;
import grafioschtrader.gtnet.GenericConnectorPeerService;
import grafioschtrader.gtnet.GenericConnectorPeerService.OfferPeer;
import grafioschtrader.gtnet.GenericConnectorPeerService.OfferRow;
import grafioschtrader.gtnet.GenericConnectorPeerService.PeerOffers;
import grafioschtrader.gtnet.GenericConnectorPeerService.PeerProblem;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Answer;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Connector;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Example;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Offer;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Query;
import grafioschtrader.repository.GenericConnectorDefJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.GTNetDefinitionState;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import tools.jackson.databind.json.JsonMapper;

/**
 * The dataset generic-connector on both sides; only the transport between the instances is replaced. Every test is
 * rolled back.
 */
@GTIntegrationTestContext
@Transactional
class GenericConnectorPeerIntegrationTest {

  private static final String SHORT_ID = "exchangeit";
  private static final String NAME = "Private name";
  private static final String DRAFT = """
      {"shortId": "exchangeit", "readableName": "Private name", "domainUrl": "https://api.example.com/",
       "description": {"de": "Private Beschreibung", "en": "Private description"}, "needsApiKey": true,
       "supportedCategories": ["EQUITIES"], "httpHeaders": [{"name": "X-Client", "value": "gt"}],
       "endpoints": [
        {"feedSupport": "FS_HISTORY", "instrumentType": "SECURITY", "urlTemplate": "h/{ticker}?key={apiKey}",
         "responseFormat": "JSON", "jsonDataStructure": "ARRAY_OF_OBJECTS",
         "fieldMappings": [{"targetField": "date", "source": "d"}, {"targetField": "close", "source": "c"}]},
        {"feedSupport": "FS_INTRA", "instrumentType": "SECURITY", "urlTemplate": "q/{ticker}",
         "responseFormat": "JSON", "jsonDataStructure": "SINGLE_OBJECT",
         "fieldMappings": [{"targetField": "last", "source": "l"}]},
        {"feedSupport": "FS_HISTORY", "instrumentType": "CURRENCY", "urlTemplate": "fx/{fromCurrency}{toCurrency}",
         "responseFormat": "JSON", "jsonDataStructure": "ARRAY_OF_OBJECTS",
         "fieldMappings": [{"targetField": "date", "source": "d"}, {"targetField": "close", "source": "c"}]},
        {"feedSupport": "FS_INTRA", "instrumentType": "CURRENCY", "urlTemplate": "fxq/{fromCurrency}{toCurrency}",
         "responseFormat": "JSON", "jsonDataStructure": "SINGLE_OBJECT",
         "fieldMappings": [{"targetField": "last", "source": "l"}]}]}""";
  private static final Map<String, String> TEXTS = Map.of("de", "Kurse", "en", "Prices");

  @Autowired
  private GenericConnectorDatasetProvider provider;
  @Autowired
  private ConnectorOfferService offerService;
  @Autowired
  private ConnectorDraftService draftService;
  @Autowired
  private ConnectorDraftCheckService checkService;
  @Autowired
  private ConnectorDefinitionExchange exchange;
  @Autowired
  private ConnectorOfferComparator comparator;
  @Autowired
  private ConnectorDraftMessages messages;
  @Autowired
  private ConnectorDraftValidator validator;
  @Autowired
  private GenericConnectorDefJpaRepository connectorDefs;
  @Autowired
  private GlobalparametersService globalparametersService;
  @Autowired
  private UserJpaRepository users;
  @Autowired
  private JdbcTemplate jdbc;
  @Autowired
  private JsonMapper mapper;
  @PersistenceContext
  private EntityManager em;

  private User admin;
  private List<Integer> securities;

  @BeforeEach
  void setUp() {
    admin = signIn("admin");
    jdbc.update("UPDATE generic_connector_def SET gt_net_def_state = 0");
    securities = jdbc.queryForList("""
        SELECT id_securitycurrency FROM security WHERE isin IS NOT NULL AND id_tenant_private IS NULL
          AND id_link_securitycurrency IS NULL AND active_from_date <= CURDATE() AND active_to_date > CURDATE()
        ORDER BY id_securitycurrency LIMIT 3""", Integer.class);
  }

  @AfterEach
  void signOut() {
    SecurityContextHolder.clearContext();
  }

  // ------------------------------------------------ Supplier -----------------------------------------------

  @Test
  @DisplayName("A peer receives the used endpoints of an offered connector, but neither its name nor a private security")
  void sendsWhatIsOffered() {
    offeredConnector(Map.of());
    use(securities.get(0), SHORT_ID);
    use(securities.get(1), SHORT_ID);
    jdbc.update("UPDATE security SET id_tenant_private = ? WHERE id_securitycurrency = ?", admin.getIdTenant(),
        securities.get(0));
    em.clear();

    Answer answer = ask(new Query(SHORT_ID, null));

    Offer offer = answer.offers().getFirst();
    assertThat(offer.connector().endpoints()).extracting(e -> e.feedSupport() + "/" + e.instrumentType())
        .containsExactly("FS_HISTORY/SECURITY", "FS_INTRA/SECURITY");
    assertThat(offer.examples()).singleElement().satisfies(example -> {
      assertThat(example.isin()).isEqualTo(isin(securities.get(1)));
      assertThat(example.feeds()).containsExactly("FS_HISTORY");
      assertThat(example.historyExtension()).isEqualTo("EXT" + securities.get(1));
    });
    assertThat(mapper.writeValueAsString(answer)).contains("{apiKey}").doesNotContain("Private", "readableName");
  }

  @Test
  @DisplayName("A connector that is not offered, inactive, unused or has a token configuration is missing")
  void sendsNothingElse() {
    Integer id = offeredConnector(Map.of());
    assertThat(ask(new Query(null, null)).offers()).hasSize(1);
    for (String change : List.of("gt_net_def_state = 0", "gt_net_def_state = 2", "activated = 0",
        "token_config_yaml = 'token: x'")) {
      jdbc.update("UPDATE generic_connector_def SET " + change + " WHERE id_generic_connector = ?", id);
      em.clear();
      assertThat(ask(new Query(null, null)).offers()).as(change).isEmpty();
      jdbc.update("""
          UPDATE generic_connector_def SET gt_net_def_state = 1, activated = 1, token_config_yaml = NULL
          WHERE id_generic_connector = ?""", id);
    }
    jdbc.update("UPDATE generic_connector_endpoint SET ever_used_successfully = 0 WHERE id_generic_connector = ?", id);
    em.clear();
    assertThat(ask(new Query(null, null)).offers()).isEmpty();
  }

  @Test
  @DisplayName("Twenty-one offers need a second page with the last one, and both are read")
  void pages() {
    IntStream.rangeClosed(10, 30).forEach(i -> offeredConnector(Map.of("shortId", "page" + i)));

    Answer first = ask(new Query(null, null));
    assertThat(first.offers()).hasSize(20);
    assertThat(first.nextShortId()).isEqualTo("page29");
    Answer second = ask(new Query(null, first.nextShortId()));
    assertThat(second.offers()).extracting(offer -> offer.connector().shortId()).containsExactly("page30");
    assertThat(second.nextShortId()).isNull();

    assertThat(service(Map.of("one.example", this::success)).findOffers(null).offers()).hasSize(21)
        .allMatch(offer -> offer.state() == OfferState.IDENTICAL);
  }

  @Test
  @DisplayName("Offering needs the content the administrator has seen, even if only a field mapping changed")
  void offersOnlyWhatWasSeen() {
    Integer id = activeConnector(Map.of());
    OfferPreview preview = offerService.preview(id).orElseThrow();
    assertThat(preview.reason()).isNull();
    assertThat(preview.endpointsNotUsed()).containsExactly("FS_HISTORY/CURRENCY", "FS_INTRA/CURRENCY");
    assertThat(preview.conspicuousPlaces()).extracting(ConnectorDefinitionExchange.ConspicuousPlace::path)
        .containsExactly("httpHeaders[X-Client]");

    changeMapping(id, "changed");
    assertThat(messageKey(() -> offerService.changeOffer(id, true, preview.fingerprint())))
        .isEqualTo("gt.connector.gtnet.changed");
    assertThat(state(id)).isEqualTo(GTNetDefinitionState.OWN);

    offerService.changeOffer(id, true, offerService.preview(id).orElseThrow().fingerprint());
    assertThat(state(id)).isEqualTo(GTNetDefinitionState.OFFERED);
    offerService.changeOffer(id, false, null);
    assertThat(state(id)).isEqualTo(GTNetDefinitionState.OWN);

    jdbc.update("UPDATE generic_connector_def SET gt_net_def_state = 2 WHERE id_generic_connector = ?", id);
    em.clear();
    assertThat(offerService.preview(id).orElseThrow().reason()).isNotBlank();
    assertThat(messageKey(() -> offerService.changeOffer(id, true, preview.fingerprint())))
        .isEqualTo("gt.connector.gtnet.from.peer");
  }

  @Test
  @DisplayName("Only an administrator keeps an offer by a change, and not when a value that could be a secret changes")
  void stateAfterSaving() throws Exception {
    Integer id = offeredConnector(Map.of());

    edit(id, def -> def.getEndpoints().getFirst().getFieldMappings().getFirst().setSourceExpression("x"));
    assertThat(state(id)).isEqualTo(GTNetDefinitionState.OFFERED);
    edit(id, def -> def.setGtNetDefState(GTNetDefinitionState.FROM_PEER));
    assertThat(state(id)).as("a posted state is ignored").isEqualTo(GTNetDefinitionState.OFFERED);
    edit(id, def -> def.getHttpHeaders().getFirst().setHeaderValue("other"));
    assertThat(state(id)).as("a changed header").isEqualTo(GTNetDefinitionState.OWN);

    setState(id, GTNetDefinitionState.OFFERED);
    signIn("alledit");
    edit(id, def -> def.setReadableName("Other name"));
    assertThat(state(id)).as("the name is not sent").isEqualTo(GTNetDefinitionState.OFFERED);
    edit(id, def -> def.getEndpoints().getFirst().getFieldMappings().getFirst().setSourceExpression("y"));
    assertThat(state(id)).as("changed by another user").isEqualTo(GTNetDefinitionState.OWN);
  }

  // ------------------------------------------------ Consumer -----------------------------------------------

  @Test
  @DisplayName("A connector taken over has exactly the sent endpoints, is inactive and shares no prices")
  void takesOver() throws Exception {
    Integer idSupplier = offeredConnector(Map.of());
    Answer sent = ask(new Query(SHORT_ID, null));
    remove(idSupplier);
    GenericConnectorPeerService peers = service(Map.of("one.example", _ -> new Success<>(sent)));

    OfferRow offer = peers.findOffers(null).offers().getFirst();
    assertThat(offer.state()).isEqualTo(OfferState.NEW);
    assertThat(offer.proposedDescription()).containsEntry("de", "Kurse von api.example.com").containsEntry("en",
        "Prices from api.example.com");
    Integer id = peers.takeOver(offer.connector(), "Taken over", TEXTS, admin).getIdGenericConnector();
    em.flush();
    em.clear();

    GenericConnectorDef stored = connectorDefs.findById(id).orElseThrow();
    assertThat(stored.isActivated() || stored.isGtNetSendAllowed()).isFalse();
    assertThat(stored.getGtNetDefState()).isEqualTo(GTNetDefinitionState.FROM_PEER);
    assertThat(stored.getReadableName()).isEqualTo("Taken over");
    assertThat(stored.getEndpoints()).hasSize(2).noneMatch(GenericConnectorEndpoint::isEverUsedSuccessfully);
    assertThat(peers.findOffers(null).offers()).singleElement().satisfies(again -> {
      assertThat(again.state()).isEqualTo(OfferState.IDENTICAL);
      assertThat(again.activated()).isFalse();
    });
  }

  @Test
  @DisplayName("An API key without a connector blocks the takeover, because it would be sent to the offered address")
  void leftoverApiKey() {
    jdbc.update("INSERT INTO connector_apikey (id_provider, api_key) VALUES (?, 'x')", SHORT_ID);
    Connector offered = connector(Map.of());

    assertThat(onlyOffer(offered).state()).isEqualTo(OfferState.SHORT_ID_TAKEN);
    assertThat(messageKey(() -> service(Map.of()).takeOver(offered, NAME, TEXTS, admin)))
        .isEqualTo("gt.connector.gtnet.key.left");
    assertThat(connectorDefs.findByShortId(SHORT_ID)).isEmpty();
  }

  @Test
  @DisplayName("An update changes what is offered, keeps everything else and lets the instruments load again")
  void updatesActivatedConnector() throws Exception {
    Integer id = activeConnector(Map.of());
    Integer idHistory = endpoint(id, "FS_HISTORY", "SECURITY").getIdEndpoint();
    use(securities.get(0), SHORT_ID);
    use(securities.get(1), "exchangeother");
    exhaust(securities);
    jdbc.update("UPDATE securitycurrency SET gt_net_historical_send = 1 WHERE id_securitycurrency = ?",
        securities.get(0));
    em.clear();
    Connector offered = connector(Map.of("endpoints", List.of(offeredHistory("new/{ticker}?key={apiKey}", "price"))));

    OfferRow offer = onlyOffer(offered);
    assertThat(offer.state()).isEqualTo(OfferState.DIFFERENT);
    assertThat(offer.differences()).extracting(ConnectorDefinitionExchange.Difference::path).containsExactlyInAnyOrder(
        "endpoints[FS_HISTORY/SECURITY].urlTemplate", "endpoints[FS_HISTORY/SECURITY].fieldMappings[close].source");
    assertThat(offer.impact().instruments()).isEqualTo(1);
    assertThat(offer.impact().exhaustedHistory()).isEqualTo(1);
    assertThat(offer.impact().endpointsNotOffered()).containsExactlyInAnyOrder("FS_INTRA/SECURITY",
        "FS_HISTORY/CURRENCY", "FS_INTRA/CURRENCY");
    service(Map.of()).update(offered, id, offer.ownFingerprint(), admin);
    em.flush();
    em.clear();

    GenericConnectorDef stored = connectorDefs.findById(id).orElseThrow();
    assertThat(stored.getReadableName()).isEqualTo(NAME);
    assertThat(stored.getDescriptionNLS().getMap()).containsEntry("en", "Private description");
    assertThat(stored.isActivated() && stored.isGtNetSendAllowed()).isTrue();
    assertThat(stored.getGtNetDefState()).isEqualTo(GTNetDefinitionState.FROM_PEER);
    assertThat(stored.getEndpoints()).hasSize(4);
    GenericConnectorEndpoint history = endpoint(id, "FS_HISTORY", "SECURITY");
    assertThat(history.getIdEndpoint()).isEqualTo(idHistory);
    assertThat(history.isEverUsedSuccessfully()).isTrue();
    assertThat(history.getUrlTemplate()).isEqualTo("new/{ticker}?key={apiKey}");
    assertThat(history.getFieldMappings()).extracting(mapping -> mapping.getSourceExpression())
        .containsExactlyInAnyOrder("d", "price");
    assertThat(retries(securities.get(0))).isZero();
    assertThat(retries(securities.get(1))).isPositive();
    assertThat(jdbc.queryForObject("SELECT gt_net_historical_send FROM securitycurrency WHERE id_securitycurrency = ?",
        Boolean.class, securities.get(0))).isTrue();
    assertThat(onlyOffer(offered).state()).isEqualTo(OfferState.IDENTICAL);
  }

  @Test
  @DisplayName("An offer without an API key does not fit to an own endpoint that needs one, and nothing changes")
  void conflict() {
    Integer id = activeConnector(Map.of());
    use(securities.get(0), SHORT_ID);
    exhaust(securities);
    em.clear();
    Map<String, Object> intraday = Map.of("feedSupport", "FS_INTRA", "instrumentType", "SECURITY", "urlTemplate",
        "q/{ticker}", "responseFormat", "JSON", "jsonDataStructure", "SINGLE_OBJECT", "fieldMappings",
        List.of(Map.of("targetField", "last", "source", "l")));
    Connector offered = connector(Map.of("needsApiKey", false, "endpoints", List.of(intraday)));

    OfferRow offer = onlyOffer(offered);
    assertThat(offer.state()).isEqualTo(OfferState.CONFLICT);
    assertThat(offer.reason()).isNotBlank();
    assertThat(messageKey(() -> service(Map.of()).update(offered, id, offer.ownFingerprint(), admin))).isNotNull();
    em.clear();
    assertThat(connectorDefs.findById(id).orElseThrow().isNeedsApiKey()).isTrue();
    assertThat(retries(securities.get(0))).isPositive();
  }

  @Test
  @DisplayName("Another address and an own definition changed since the comparison are refused")
  void refusedUpdates() {
    Integer id = activeConnector(Map.of());
    Connector otherDomain = connector(Map.of("domainUrl", "https://other.example.com/"));
    OfferRow taken = onlyOffer(otherDomain);
    assertThat(taken.state()).isEqualTo(OfferState.SHORT_ID_TAKEN);
    assertThat(taken.reason()).contains("https://api.example.com/");
    assertThat(messageKey(() -> service(Map.of()).update(otherDomain, id, "", admin)))
        .isEqualTo("gt.connector.gtnet.other.domain");

    Connector offered = connector(Map.of("endpoints", List.of(offeredHistory("new/{ticker}?key={apiKey}", "c"))));
    String seen = onlyOffer(offered).ownFingerprint();
    // Without clearing the persistence context: the update itself has to read the definition again
    jdbc.update("""
        UPDATE generic_connector_field_mapping SET source_expression = 'z' WHERE target_field = 'close'
          AND id_endpoint IN (SELECT id_endpoint FROM generic_connector_endpoint WHERE id_generic_connector = ?)""", id);
    assertThat(messageKey(() -> service(Map.of()).update(offered, id, seen, admin)))
        .isEqualTo("gt.connector.gtnet.changed");
  }

  @Test
  @DisplayName("Peers with the same definition share a row, an unusable offer and a silent peer hide no other")
  void severalPeers() {
    Connector good = connector(Map.of());
    Connector unknownFormat = mapper.convertValue(ConnectorDraftValidatorTest.map(mapper.writeValueAsString(good)
        .replace(SHORT_ID, "exchangebad").replaceFirst("\"JSON\"", "\"PARQUET\"")), Connector.class);
    Map<String, Function<Query, GNetDatasetResult<Answer>>> peers = new LinkedHashMap<>();
    peers.put("silent.example", _ -> new Failure<>(Scope.PEER, "UNREACHABLE"));
    peers.put("two.example", _ -> page(null, good));
    peers.put("one.example", _ -> page(null, unknownFormat, good));
    peers.put("endless.example", _ -> page("exchangeit", good));

    PeerOffers found = service(peers).findOffers(null);

    assertThat(found.peersAsked()).isEqualTo(4);
    assertThat(found.problems()).containsExactly(new PeerProblem("silent.example", "UNREACHABLE"),
        new PeerProblem("endless.example", "INCOMPLETE"));
    assertThat(found.offers()).extracting(OfferRow::state).containsExactly(OfferState.UNUSABLE, OfferState.UNUSABLE,
        OfferState.NEW);
    OfferRow bad = found.offers().getFirst();
    assertThat(bad.shortId()).isEqualTo("exchangebad");
    assertThat(bad.reason()).contains("responseFormat");
    assertThat(bad.connector()).isNull();
    assertThat(found.offers().getLast().peers()).extracting(OfferPeer::domain).containsExactly("one.example",
        "two.example");
  }

  // ------------------------------------------------ Helpers ----------------------------------------------

  private GenericConnectorPeerService service(Map<String, Function<Query, GNetDatasetResult<Answer>>> peers) {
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
      @SuppressWarnings("unchecked")
      public <I, M> GNetDatasetResult<M> ask(GNetDatasetSession session, GNetDatasetSupplier<I, M> supplier, I input) {
        return (GNetDatasetResult<M>) peers.get(supplier.peer().getDomainRemoteName()).apply((Query) input);
      }
    };
    return new GenericConnectorPeerService(client, exchange, comparator, checkService, draftService, messages);
  }

  private GNetDatasetResult<Answer> success(Query query) {
    return new Success<>(ask(query));
  }

  private static GNetDatasetResult<Answer> page(String nextShortId, Connector... connectors) {
    return new Success<>(new Answer(
        List.of(connectors).stream().map(connector -> new Offer(connector, true, List.<Example>of())).toList(),
        nextShortId));
  }

  /** The answer of this installation after its way over the network. */
  private Answer ask(Query query) {
    provider.entryCount(query);
    return mapper.readValue(mapper.writeValueAsString(provider.answer(query).body()), Answer.class);
  }

  private OfferRow onlyOffer(Connector offered) {
    return service(Map.of("one.example", _ -> page(null, offered))).findOffers(null).offers().getFirst();
  }

  private static ConnectorDraft draft(Map<String, Object> changes) {
    Map<String, Object> draft = new HashMap<>(ConnectorDraftValidatorTest.map(DRAFT));
    draft.putAll(changes);
    return ConnectorDraftReader.readDraft(draft);
  }

  /** The connector of these tests as a peer sends it, with changes. */
  private Connector connector(Map<String, Object> changes) {
    Map<String, Object> connector = new HashMap<>(ConnectorDraftValidatorTest.map(DRAFT));
    connector.keySet().removeAll(List.of("readableName", "description"));
    connector.putAll(changes);
    return mapper.convertValue(connector, Connector.class);
  }

  private static Map<String, Object> offeredHistory(String urlTemplate, String close) {
    return Map.of("feedSupport", "FS_HISTORY", "instrumentType", "SECURITY", "urlTemplate", urlTemplate,
        "responseFormat", "JSON", "jsonDataStructure", "ARRAY_OF_OBJECTS", "fieldMappings",
        List.of(Map.of("targetField", "date", "source", "d"), Map.of("targetField", "close", "source", close)));
  }

  private Integer offeredConnector(Map<String, Object> changes) {
    Integer id = activeConnector(changes);
    setState(id, GTNetDefinitionState.OFFERED);
    return id;
  }

  /** An activated connector whose two endpoints for securities have delivered data. */
  private Integer activeConnector(Map<String, Object> changes) {
    GenericConnectorDef def = validator.toSavableDefinition(draft(changes));
    def.setActivated(true);
    def.setGtNetSendAllowed(true);
    def.getEndpoints().stream().filter(endpoint -> "SECURITY".equals(endpoint.getInstrumentType()))
        .forEach(endpoint -> endpoint.setEverUsedSuccessfully(true));
    Integer id = connectorDefs.saveAndFlush(def).getIdGenericConnector();
    em.clear();
    return id;
  }

  private void remove(Integer id) {
    connectorDefs.deleteById(id);
    em.flush();
    em.clear();
  }

  /** Saves a changed copy the way the edit dialog does. */
  private void edit(Integer id, Consumer<GenericConnectorDef> change) throws Exception {
    GenericConnectorDef stored = connectorDefs.findById(id).orElseThrow();
    GenericConnectorDef edited = mapper.readValue(mapper.writeValueAsString(stored), GenericConnectorDef.class);
    change.accept(edited);
    connectorDefs.saveOnlyAttributes(edited, stored, connectorDefs.getUpdatePropertyLevels(stored));
    em.flush();
    em.clear();
  }

  private void changeMapping(Integer id, String source) {
    jdbc.update("""
        UPDATE generic_connector_field_mapping SET source_expression = ? WHERE target_field = 'close'
          AND id_endpoint IN (SELECT id_endpoint FROM generic_connector_endpoint WHERE id_generic_connector = ?)""",
        source, id);
    em.clear();
  }

  private void setState(Integer id, GTNetDefinitionState state) {
    jdbc.update("UPDATE generic_connector_def SET gt_net_def_state = ? WHERE id_generic_connector = ?",
        state.getValue(), id);
    em.clear();
  }

  private GTNetDefinitionState state(Integer id) {
    em.flush();
    em.clear();
    return connectorDefs.findById(id).orElseThrow().getGtNetDefState();
  }

  private GenericConnectorEndpoint endpoint(Integer id, String feedSupport, String instrumentType) {
    return connectorDefs.findById(id).orElseThrow().getEndpoints().stream()
        .filter(e -> e.getFeedSupport().equals(feedSupport) && e.getInstrumentType().equals(instrumentType)).findFirst()
        .orElseThrow();
  }

  private void use(Integer idSecurity, String shortId) {
    jdbc.update("""
        UPDATE securitycurrency SET id_connector_history = ?, url_history_extend = ?, retry_history_load = 0,
          id_connector_intra = NULL WHERE id_securitycurrency = ?""", BaseFeedConnector.ID_PREFIX + shortId,
        "EXT" + idSecurity, idSecurity);
  }

  private void exhaust(List<Integer> ids) {
    ids.forEach(id -> jdbc.update("UPDATE securitycurrency SET retry_history_load = ? WHERE id_securitycurrency = ?",
        globalparametersService.getMaxHistoryRetry(), id));
  }

  private int retries(Integer idSecurity) {
    return jdbc.queryForObject("SELECT retry_history_load FROM securitycurrency WHERE id_securitycurrency = ?",
        Integer.class, idSecurity);
  }

  private String isin(Integer idSecurity) {
    return jdbc.queryForObject("SELECT isin FROM security WHERE id_securitycurrency = ?", String.class, idSecurity);
  }

  private static String messageKey(ThrowingCallable call) {
    ConnectorDraftException refusal = catchThrowableOfType(ConnectorDraftException.class, call);
    assertThat(refusal).isNotNull();
    return refusal.getMessageKey();
  }

  private User signIn(String nickname) {
    User user = users
        .findById(jdbc.queryForObject("SELECT id_user FROM user WHERE nickname = ?", Integer.class, nickname))
        .orElseThrow();
    SecurityContextHolder.getContext().setAuthentication(new UserAuthentication(user));
    return user;
  }
}
