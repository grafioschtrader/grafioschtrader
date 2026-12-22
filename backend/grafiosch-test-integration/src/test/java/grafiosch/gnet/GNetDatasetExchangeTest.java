package grafiosch.gnet;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.entities.GNetEntity;
import grafiosch.entities.GNetMessageAnswer;
import grafiosch.gnet.dataset.GNetDatasetClient;
import grafiosch.gnet.dataset.GNetDatasetContract;
import grafiosch.gnet.dataset.GNetDatasetFailureCodes;
import grafiosch.gnet.dataset.GNetDatasetQueryMsg;
import grafiosch.gnet.dataset.GNetDatasetReader;
import grafiosch.gnet.dataset.GNetDatasetRegistry;
import grafiosch.gnet.dataset.GNetDatasetResponseMsg;
import grafiosch.gnet.dataset.GNetDatasetResult;
import grafiosch.gnet.dataset.GNetDatasetResult.Failure;
import grafiosch.gnet.dataset.GNetDatasetResult.Scope;
import grafiosch.gnet.dataset.GNetDatasetResult.Success;
import grafiosch.gnet.dataset.GNetDatasetSession;
import grafiosch.gnet.dataset.GNetDatasetSupplier;
import grafiosch.gnet.m2m.model.GNetEntityPublicDTO;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.integration.gnet.IntegrationDatasets;
import grafiosch.integration.gnet.IntegrationDatasets.EchoAnswerV1;
import grafiosch.integration.gnet.IntegrationDatasets.EchoAnswerV2;
import grafiosch.integration.gnet.IntegrationDatasets.EchoQuery;
import grafiosch.integration.gnet.IntegrationDatasets.EchoRow;
import grafiosch.integration.gnet.IntegrationExchangeKindType;
import grafiosch.m2m.rest.GNetM2MResource;
import grafiosch.repository.GNetConfigJpaRepository;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GNetMessageAnswerJpaRepository;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafiosch.rest.BaseIntegrationTest;
import grafiosch.rest.RequestMappings;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The dataset exchange over real HTTP and the test database. This instance is asked through its machine endpoint and
 * asks peers played by {@link SyntheticPeer}. Every test creates its own entry and peers and removes them again.
 */
class GNetDatasetExchangeTest extends BaseIntegrationTest {

  private static final IntegrationExchangeKindType STREAM = IntegrationExchangeKindType.INTEGRATION_STREAM;
  private static final IntegrationExchangeKindType LOOKUP = IntegrationExchangeKindType.INTEGRATION_LOOKUP;
  private static final IntegrationExchangeKindType MANUAL = IntegrationExchangeKindType.INTEGRATION_MANUAL;
  private static final String OWN_DOMAIN = "https://gtnet-dataset-own.invalid";
  private static final String TOKEN = "dataset-exchange-test-token";
  private static final byte UNKNOWN_KIND = 77;

  /** Reads both versions into rows of key and value; the first version names the keys only by their order. */
  private static final GNetDatasetContract<List<String>, Map<String, String>> ECHO = new GNetDatasetContract<>(
      List.of(new GNetDatasetReader<>(IntegrationDatasets.ECHO_V1, keys -> new EchoQuery(keys, 0), answer -> {
        Map<String, String> model = new HashMap<>();
        answer.values().forEach(value -> model.put(value, value));
        return model;
      }), new GNetDatasetReader<>(IntegrationDatasets.ECHO_V2, keys -> new EchoQuery(keys, 0), answer -> {
        Map<String, String> model = new HashMap<>();
        answer.rows().forEach(row -> model.put(row.key(), row.value()));
        return model;
      })));

  @Autowired
  private GNetJpaRepository gnetJpaRepository;
  @Autowired
  private GNetConfigJpaRepository gnetConfigJpaRepository;
  @Autowired
  private GNetMessageAnswerJpaRepository answerRules;
  @Autowired
  private GlobalparametersJpaRepository globalparametersJpaRepository;
  @Autowired
  private GNetDatasetRegistry datasetRegistry;
  @Autowired
  private GNetDatasetClient client;
  @Autowired
  private GNetProtocolLimits protocolLimits;
  @Autowired
  private ObjectMapper objectMapper;

  private Integer previousOwnEntry;
  private Integer idOwn;
  private final List<Integer> createdPeers = new ArrayList<>();
  private final List<SyntheticPeer> syntheticPeers = new ArrayList<>();

  @BeforeEach
  void createOwnEntry() {
    previousOwnEntry = globalparametersJpaRepository.getGNetMyEntryID();
    GNet leftOver = gnetJpaRepository.findByDomainRemoteName(OWN_DOMAIN);
    if (leftOver != null) {
      gnetJpaRepository.delete(leftOver);
    }
    GNet own = newGNet(OWN_DOMAIN);
    open(own, STREAM);
    open(own, LOOKUP);
    datasetRegistry.publish(own);
    idOwn = gnetJpaRepository.save(own).getIdGNet();
    globalparametersJpaRepository.saveGNetMyEntryID(idOwn);
  }

  @AfterEach
  void restore() {
    globalparametersJpaRepository.saveGNetMyEntryID(previousOwnEntry);
    syntheticPeers.forEach(SyntheticPeer::close);
    createdPeers.forEach(gnetJpaRepository::deleteById);
    gnetJpaRepository.deleteById(idOwn);
  }

  // ---- asked by a peer

  @Test
  @DisplayName("A kind with an agreement is answered with a grant only, a kind without one always")
  void grantDecidesForItsKindOnly() {
    GNet peer = storedPeer("https://gtnet-dataset-a.invalid", true);
    assertThat(echoed(ask(peer, IntegrationDatasets.ECHO_V1.name(), 1, List.of("a", "b"), 0))).containsExactly("a",
        "b");

    peer = gnetJpaRepository.findById(peer.getIdGNet()).orElseThrow();
    peer.getEntityByKind(STREAM.getValue()).orElseThrow().getGnetConfigEntity().setExchange(false);
    gnetJpaRepository.save(peer);
    assertRefused(ask(peer, IntegrationDatasets.ECHO_V1.name(), 1, List.of("a"), 0), GNetDatasetFailureCodes.NO_GRANT);
    assertThat(echoed(ask(peer, IntegrationDatasets.OPEN_ECHO.name(), 1, List.of("a"), 0))).containsExactly("a");
  }

  @Test
  @DisplayName("A closed kind, an unknown dataset, another version and an unreadable query have their own refusals")
  void refusalsNameTheirReason() {
    GNet peer = storedPeer("https://gtnet-dataset-a.invalid", true);
    assertRefused(ask(peer, "not-offered", 1, List.of("a"), 0), GNetDatasetFailureCodes.UNKNOWN_DATASET);
    assertRefused(ask(peer, IntegrationDatasets.ECHO_V1.name(), 9, List.of("a"), 0),
        GNetDatasetFailureCodes.UNSUPPORTED_DATASET_VERSION);
    assertRefused(ask(peer, IntegrationDatasets.ECHO_V1.name(), 1, null, 0), GNetDatasetFailureCodes.INVALID_PAYLOAD);

    MessageEnvelope withId = query(peer, IntegrationDatasets.ECHO_V1.name(), 1, List.of("a"), 0);
    withId.idSourceGNetMessage = 4711;
    assertRefused(post(withId), GNetDatasetFailureCodes.INVALID_PAYLOAD);

    GNet own = gnetJpaRepository.findById(idOwn).orElseThrow();
    own.getEntityByKind(LOOKUP.getValue()).orElseThrow().setAcceptRequest(AcceptRequestTypes.AC_CLOSED);
    gnetJpaRepository.save(own);
    assertRefused(ask(peer, IntegrationDatasets.OPEN_ECHO.name(), 1, List.of("a"), 0),
        GNetDatasetFailureCodes.NOT_ACCEPTING);
  }

  @Test
  @DisplayName("Too many entries are refused and counted; every query is charged, also an equal one")
  void limitsAndBudget() {
    GNet peer = storedPeer("https://gtnet-dataset-a.invalid", true);
    List<String> tooMany = Collections.nCopies(GNetEntity.DEFAULT_MAX_LIMIT + 1, "x");
    assertRefused(ask(peer, IntegrationDatasets.ECHO_V1.name(), 1, tooMany, 0),
        GNetDatasetFailureCodes.BATCH_LIMIT_EXCEEDED);
    assertThat(config(peer).getRequestViolationCount()).isEqualTo((byte) 1);

    int before = config(peer).getDailyRequestLimitCount();
    ask(peer, IntegrationDatasets.ECHO_V1.name(), 1, List.of("a"), 0);
    ask(peer, IntegrationDatasets.ECHO_V1.name(), 1, List.of("a"), 0);
    assertThat(config(peer).getDailyRequestLimitCount()).isEqualTo(before + 2);

    GNetConfig blocked = config(peer);
    blocked.setRequestViolationCount((byte) 99);
    gnetConfigJpaRepository.save(blocked);
    assertRefused(ask(peer, IntegrationDatasets.ECHO_V1.name(), 1, List.of("a"), 0),
        GNetDatasetFailureCodes.REQUESTS_BLOCKED);
  }

  @Test
  @DisplayName("The size limit counts the bytes of the complete message")
  void answerAtTheSizeLimit() {
    GNet peer = storedPeer("https://gtnet-dataset-a.invalid", true);
    int limit = protocolLimits.getMaxResponseBytes();
    // The timestamp in the envelope drops trailing zeros, so the same answer may be a few bytes shorter at times. The
    // calculation uses the usual, longest form, and a query that meets a shorter one is repeated.
    int frame = IntStream.range(0, 20).map(_ -> bytes(askRaw(peer, 1))).max().orElseThrow() - 1;
    int remaining = limit - frame;
    // Every character of the text takes two bytes, except those of the key
    String key = remaining % 2 == 1 ? "k" : "kk";
    int length = (remaining - key.length()) / 2 + key.length();

    assertThat(IntStream.range(0, 20)
        .map(_ -> bytes(postRaw(query(peer, IntegrationDatasets.ECHO_V1.name(), 1, List.of(key), length))))
        .anyMatch(size -> size == limit)).isTrue();
    assertThat(IntStream.range(0, 20)
        .mapToObj(_ -> ask(peer, IntegrationDatasets.ECHO_V1.name(), 1, List.of(key + "k"), length + 1))
        .anyMatch(answer -> GNetDatasetFailureCodes.RESPONSE_TOO_LARGE.equals(errorOf(answer)))).isTrue();
  }

  private static int bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8).length;
  }

  private static String errorOf(JsonNode answer) {
    return answer.path("errorMsgCode").asString(null);
  }

  // ---- asking peers

  @Test
  @DisplayName("Each peer is asked once in the highest common version, and all versions give the same model")
  void highestCommonVersion() throws Exception {
    SyntheticPeer first = syntheticPeer("integration-echo:1");
    SyntheticPeer second = syntheticPeer("integration-echo:1,integration-echo:10,integration-echo:2");
    SyntheticPeer newer = syntheticPeer("integration-echo:3");
    SyntheticPeer older = syntheticPeer(null);
    GNetDatasetSession session = session();

    List<GNetDatasetSupplier<List<String>, Map<String, String>>> suppliers = client.suppliers(session, ECHO);
    assertThat(suppliers).extracting(supplier -> supplier.peer().getDomainRemoteName())
        .containsExactlyInAnyOrder(first.domain(), second.domain());
    for (var supplier : suppliers) {
      assertThat(client.ask(session, supplier, List.of("a", "b"))).isEqualTo(new Success<>(Map.of("a", "a", "b", "b")));
    }
    assertThat(versionsAsked(first)).containsExactly(1);
    assertThat(versionsAsked(second)).containsExactly(2);
    assertThat(newer.received).isEmpty();
    assertThat(older.received).isEmpty();
  }

  @Test
  @DisplayName("The local switches decide whom this instance asks")
  void switchesOfTheConsumer() throws Exception {
    SyntheticPeer synthetic = syntheticPeer("integration-echo:1");
    synthetic.offer(LOOKUP, "integration-open-echo:1");
    GNet peer = gnetJpaRepository.findByDomainRemoteName(synthetic.domain());
    GNetPublishedStateSync.applyEntities(peer, publishedEntities(synthetic));
    peer = gnetJpaRepository.save(peer);
    GNetDatasetContract<List<String>, EchoAnswerV1> open = new GNetDatasetContract<>(List
        .of(new GNetDatasetReader<>(IntegrationDatasets.OPEN_ECHO, keys -> new EchoQuery(keys, 0), answer -> answer)));

    assertThat(client.suppliers(session(), ECHO)).hasSize(1);
    assertThat(client.suppliers(session(), open)).hasSize(1);

    peer.getEntityByKind(STREAM.getValue()).orElseThrow().getOrCreateConfigEntity().setExchange(false);
    peer.getEntityByKind(LOOKUP.getValue()).orElseThrow().getOrCreateConfigEntity().setExchange(false);
    peer = gnetJpaRepository.save(peer);
    assertThat(client.suppliers(session(), ECHO)).isEmpty();
    assertThat(client.suppliers(session(), open)).hasSize(1);

    peer.getEntityByKind(STREAM.getValue()).orElseThrow().getGnetConfigEntity().setExchange(true);
    peer.getEntityByKind(STREAM.getValue()).orElseThrow().getGnetConfigEntity().setConsumerUsage((byte) 0);
    peer.getEntityByKind(LOOKUP.getValue()).orElseThrow().getGnetConfigEntity().setConsumerUsage((byte) 0);
    gnetJpaRepository.save(peer);
    assertThat(client.suppliers(session(), ECHO)).isEmpty();
    assertThat(client.suppliers(session(), open)).isEmpty();
  }

  @Test
  @DisplayName("A failure is remembered as far as it reaches, and only in the run that saw it")
  void failuresHaveAScope() throws Exception {
    assertFailure("integration-echo:1", GNetCoreMessageCode.GT_NET_ERROR_S, GNetDatasetFailureCodes.NO_GRANT,
        Scope.KIND, false);
    assertFailure("integration-echo:1", GNetCoreMessageCode.GT_NET_ERROR_S, GNetDatasetFailureCodes.UNKNOWN_DATASET,
        Scope.DATASET, false);
    assertFailure("integration-echo:1", GNetCoreMessageCode.GT_NET_ERROR_S, GNetDatasetFailureCodes.REQUESTS_BLOCKED,
        Scope.PEER, false);
    assertFailure("integration-echo:1", GNetCoreMessageCode.GT_NET_DAILY_REQUEST_LIMIT_EXCEEDED_S,
        GNetDatasetFailureCodes.DAILY_LIMIT_EXCEEDED, Scope.PEER, false);
    assertFailure("integration-echo:1", GNetCoreMessageCode.GT_NET_ERROR_S, "SOMETHING_NEW", Scope.QUERY, true);
  }

  @Test
  @DisplayName("A used-up budget prevents the query without sending it")
  void budgetIsCheckedBeforeSending() throws Exception {
    SyntheticPeer synthetic = syntheticPeer("integration-echo:1");
    synthetic.published.setDailyRequestLimit(1);
    GNet peer = gnetJpaRepository.findByDomainRemoteName(synthetic.domain());
    peer.setDailyRequestLimit(1);
    gnetJpaRepository.save(peer);

    GNetDatasetSession session = session();
    assertThat(client.ask(session, onlySupplier(session), List.of("a"))).isInstanceOf(Success.class);
    assertThat(client.ask(session, onlySupplier(session), List.of("a")))
        .isEqualTo(new Failure<>(Scope.PEER, GNetDatasetFailureCodes.DAILY_LIMIT_EXCEEDED));
    assertThat(synthetic.received).hasSize(1);
    assertThat(client.suppliers(session, ECHO)).isEmpty();
  }

  @Test
  @DisplayName("An answer of 1 MiB arrives, a too large one fails without taking the peer offline")
  void sizeOfAnswers() throws Exception {
    SyntheticPeer synthetic = syntheticPeer("integration-echo:1");
    GNetDatasetSession session = session();
    String large = "x".repeat(1024 * 1024);
    synthetic.behaviour = _ -> echoV1(synthetic, List.of(large));
    assertThat(client.ask(session, onlySupplier(session), List.of("a"))).isEqualTo(new Success<>(Map.of(large, large)));

    synthetic.behaviour = _ -> echoV1(synthetic, List.of("x".repeat(protocolLimits.getMaxResponseBytes())));
    assertThat(client.ask(session, onlySupplier(session), List.of("a")))
        .isEqualTo(new Failure<>(Scope.SIZE, GNetDatasetFailureCodes.RESPONSE_TOO_LARGE));
    assertThat(gnetJpaRepository.findByDomainRemoteName(synthetic.domain()).getServerOnline())
        .isEqualTo(GNetServerOnlineStatusTypes.SOS_ONLINE);

    synthetic.behaviour = _ -> echoV1(synthetic, List.of("a"));
    assertThat(client.ask(session, onlySupplier(session), List.of("a"))).isInstanceOf(Success.class);
  }

  @Test
  @DisplayName("Unknown properties are ignored; an answer to another question or without its list is no answer")
  void readsAnswersOfOtherReleases() throws Exception {
    SyntheticPeer synthetic = syntheticPeer("integration-echo:1");
    GNetDatasetSession session = session();
    synthetic.behaviour = _ -> {
      ObjectNode body = objectMapper.valueToTree(new EchoAnswerV1(List.of("a")));
      body.put("addedLater", true);
      return response(synthetic, new GNetDatasetResponseMsg("integration-echo", 1, 1, body));
    };
    assertThat(client.ask(session, onlySupplier(session), List.of("a"))).isInstanceOf(Success.class);

    GNetDatasetResult<Map<String, String>> unreadable = new Failure<>(Scope.QUERY,
        GNetDatasetFailureCodes.UNREADABLE_RESPONSE);
    synthetic.behaviour = _ -> response(synthetic,
        new GNetDatasetResponseMsg("integration-echo", 2, 1, objectMapper.valueToTree(Map.of("values", List.of()))));
    assertThat(client.ask(session, onlySupplier(session), List.of("a"))).isEqualTo(unreadable);
    synthetic.behaviour = _ -> response(synthetic,
        new GNetDatasetResponseMsg("integration-echo", 1, 1, objectMapper.valueToTree(Map.of("other", 1))));
    assertThat(client.ask(session, onlySupplier(session), List.of("a"))).isEqualTo(unreadable);
    synthetic.behaviour = _ -> echoV1(synthetic, List.of());
    assertThat(client.ask(session, onlySupplier(session), List.of("a"))).isEqualTo(new Success<>(Map.of()));
  }

  @Test
  @DisplayName("A peer that does not answer in time does not prevent the query to the next one")
  void slowPeer() throws Exception {
    SyntheticPeer slow = syntheticPeer("integration-echo:1");
    SyntheticPeer other = syntheticPeer("integration-echo:1");
    GNetConfig slowConfig = config(gnetJpaRepository.findByDomainRemoteName(slow.domain()));
    slowConfig.setConnectionTimeout((byte) 5);
    gnetConfigJpaRepository.save(slowConfig);
    slow.behaviour = _ -> {
      try {
        Thread.sleep(Duration.ofSeconds(7));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return echoV1(slow, List.of("a"));
    };
    GNetDatasetSession session = session();
    for (var supplier : client.suppliers(session, ECHO)) {
      GNetDatasetResult<Map<String, String>> result = client.ask(session, supplier, List.of("a"));
      if (supplier.peer().getDomainRemoteName().equals(slow.domain())) {
        assertThat(result).isEqualTo(new Failure<>(Scope.PEER, GNetDatasetFailureCodes.UNREACHABLE));
      } else {
        assertThat(result).isInstanceOf(Success.class);
      }
    }
    assertThat(other.received).hasSize(1);

    GNetDatasetSession expired = new GNetDatasetSession(Duration.ZERO);
    assertThat(client.suppliers(expired, ECHO)).isEmpty();
  }

  @Test
  @DisplayName("A withdrawn dataset or kind is no longer asked for, and the grant survives")
  void withdrawnOffers() throws Exception {
    SyntheticPeer synthetic = syntheticPeer("integration-echo:1");
    synthetic.offer(LOOKUP, null);
    GNetDatasetSession session = session();
    var supplier = onlySupplier(session);

    synthetic.published.getEntityByKind(STREAM.getValue()).orElseThrow().setDatasets(null);
    client.ask(session, supplier, List.of("a"));
    assertThat(client.suppliers(session, ECHO)).isEmpty();
    assertThat(stored(synthetic, STREAM).isAccepting()).isTrue();

    synthetic.published.getGnetEntities().removeIf(entity -> entity.getEntityKindValue() == STREAM.getValue());
    client.ask(session, supplier, List.of("a"));
    assertThat(stored(synthetic, STREAM).getAcceptRequest()).isEqualTo(AcceptRequestTypes.AC_CLOSED);
    assertThat(stored(synthetic, STREAM).getGnetConfigEntity().isExchange()).isTrue();
  }

  @Test
  @DisplayName("An invalid announcement or limit costs the datasets only, and never the save of the peer")
  void invalidPublication() {
    GNet peer = storedPeer("https://gtnet-dataset-a.invalid", true);
    GNetEntityPublicDTO entity = new GNetEntityPublicDTO();
    entity.setEntityKind(STREAM.getValue());
    entity.setAcceptRequest(AcceptRequestTypes.AC_OPEN);
    entity.setServerState(GNetServerStateTypes.SS_OPEN);
    entity.setMaxLimit((short) 5000);
    entity.setDatasets(List.of("integration-echo:1"));
    GNetEntity stored = publish(peer, entity);
    assertThat(stored.getMaxLimit()).isEqualTo((short) 300);
    assertThat(stored.getDatasets()).isNull();

    entity.setMaxLimit(null);
    entity.setDatasets(List.of("integration-echo:2", "integration-echo:1", "integration-echo:2"));
    assertThat(publish(peer, entity).getDatasets()).isEqualTo("integration-echo:1,integration-echo:2");

    for (List<String> invalid : List.of(List.of("integration-echo:1", "Integration:1"), List.of("integration-echo:0"),
        List.of("integration-echo"), Collections.singletonList((String) null))) {
      entity.setDatasets(invalid);
      stored = publish(peer, entity);
      assertThat(stored.getDatasets()).isNull();
      assertThat(stored.isAccepting()).isTrue();
    }
  }

  // ---- own entry

  @Test
  @DisplayName("Saving the own entry keeps the row of an unknown kind and announces the datasets of a new one")
  void savingTheOwnEntry() throws Exception {
    GNet own = gnetJpaRepository.findById(idOwn).orElseThrow();
    GNetEntity unknown = own.getOrCreateEntityByKind(UNKNOWN_KIND);
    unknown.setServerState(GNetServerStateTypes.SS_OPEN);
    unknown.setMaxLimit((short) 123);
    unknown.getOrCreateConfigEntity().setConsumerUsage((byte) 3);
    gnetJpaRepository.save(own);

    // What the editor sends: the known kinds, among them one without a row so far
    ObjectNode edited = objectMapper.valueToTree(gnetJpaRepository.findById(idOwn).orElseThrow());
    edited.withArray("gnetEntities").removeIf(row -> row.get("entityKind").asInt() == UNKNOWN_KIND);
    ObjectNode manual = edited.withArray("gnetEntities").addObject();
    manual.put("entityKind", MANUAL.getValue().intValue()).put("acceptRequest", "AC_OPEN").put("serverState", "SS_OPEN")
        .put("maxLimit", 50);
    gnetJpaRepository.saveOnlyAttributes(objectMapper.treeToValue(edited, GNet.class));

    own = gnetJpaRepository.findById(idOwn).orElseThrow();
    assertThat(own.getEntityByKind(UNKNOWN_KIND).orElseThrow().getMaxLimit()).isEqualTo((short) 123);
    assertThat(own.getEntityByKind(UNKNOWN_KIND).orElseThrow().getGnetConfigEntity().getConsumerUsage())
        .isEqualTo((byte) 3);
    assertThat(own.getEntityByKind(MANUAL.getValue()).orElseThrow().getDatasets())
        .isEqualTo("integration-manual-echo:1");
    assertThat(own.getEntityByKind(STREAM.getValue()).orElseThrow().getDatasets())
        .isEqualTo("integration-echo:1,integration-echo:2");
  }

  @Test
  @DisplayName("A request naming a kind that is opened by hand waits as a whole, in spite of an automatic rule")
  void manualKindIsNeverOpenedAutomatically() {
    GNet peer = storedPeer("https://gtnet-dataset-a.invalid", false);
    GNetMessageAnswer rule = new GNetMessageAnswer();
    rule.setRequestMsgCode(GNetCoreMessageCode.GT_NET_DATA_REQUEST_SEL_RR_C);
    rule.setResponseMsgCode(GNetCoreMessageCode.GT_NET_DATA_REQUEST_ACCEPT_S);
    rule.setPriority((byte) 1);
    rule.setWaitDaysApply((short) 0);
    rule = answerRules.save(rule);
    try {
      JsonNode answer = post(dataRequest(peer, STREAM, MANUAL));
      assertThat(answer.get("messageCode").asInt()).isEqualTo(GNetCoreMessageCode.GT_NET_DEFERRED_S.getValue());
      assertThat(gnetJpaRepository.findById(idOwn).orElseThrow().getEntityByKind(MANUAL.getValue())).isEmpty();
      assertThat(gnetJpaRepository.findById(peer.getIdGNet()).orElseThrow().getEntityByKind(STREAM.getValue())
          .map(GNetEntity::getGnetConfigEntity)).isEmpty();

      answer = post(dataRequest(peer, STREAM));
      assertThat(answer.get("messageCode").asInt())
          .isEqualTo(GNetCoreMessageCode.GT_NET_DATA_REQUEST_ACCEPT_S.getValue());
    } finally {
      answerRules.delete(rule);
    }
  }

  // ---- helpers

  private void assertFailure(String datasets, GNetMessageCode code, String errorMsgCode, Scope scope,
      boolean askedAgain) throws Exception {
    SyntheticPeer synthetic = syntheticPeer(datasets);
    synthetic.behaviour = _ -> synthetic.answer(code, errorMsgCode, null, objectMapper);
    GNetDatasetSession session = session();
    var supplier = client.suppliers(session, ECHO).stream()
        .filter(candidate -> candidate.peer().getDomainRemoteName().equals(synthetic.domain())).findFirst()
        .orElseThrow();
    assertThat(client.ask(session, supplier, List.of("a"))).isEqualTo(new Failure<>(scope, errorMsgCode));
    assertThat(isSupplier(session, synthetic)).isEqualTo(askedAgain);
    assertThat(isSupplier(session(), synthetic)).isTrue();
    assertThat(synthetic.received).hasSize(1);
  }

  private boolean isSupplier(GNetDatasetSession session, SyntheticPeer synthetic) {
    return client.suppliers(session, ECHO).stream()
        .anyMatch(supplier -> supplier.peer().getDomainRemoteName().equals(synthetic.domain()));
  }

  private static GNetDatasetSession session() {
    return new GNetDatasetSession(Duration.ofMinutes(5));
  }

  private GNetDatasetSupplier<List<String>, Map<String, String>> onlySupplier(GNetDatasetSession session) {
    var suppliers = client.suppliers(session, ECHO);
    assertThat(suppliers).hasSize(1);
    return suppliers.getFirst();
  }

  private List<Integer> versionsAsked(SyntheticPeer peer) {
    return peer.received.stream().map(envelope -> envelope.payload.get("version").asInt()).toList();
  }

  private SyntheticPeer syntheticPeer(String datasets) throws Exception {
    SyntheticPeer synthetic = new SyntheticPeer(objectMapper);
    syntheticPeers.add(synthetic);
    synthetic.offer(STREAM, datasets);
    synthetic.behaviour = request -> {
      GNetDatasetQueryMsg query = objectMapper.treeToValue(request.payload, GNetDatasetQueryMsg.class);
      List<String> keys = objectMapper.treeToValue(query.body(), EchoQuery.class).keys();
      return query.version() == 1 ? echoV1(synthetic, keys)
          : response(synthetic, new GNetDatasetResponseMsg(query.dataset(), query.version(), keys.size(),
              objectMapper.valueToTree(new EchoAnswerV2(keys.stream().map(key -> new EchoRow(key, key)).toList()))));
    };
    GNet peer = storedPeer(synthetic.domain(), true);
    GNetPublishedStateSync.applyEntities(peer, publishedEntities(synthetic));
    gnetJpaRepository.save(peer);
    return synthetic;
  }

  private MessageEnvelope echoV1(SyntheticPeer peer, List<String> values) {
    return response(peer, new GNetDatasetResponseMsg("integration-echo", 1, values.size(),
        objectMapper.valueToTree(new EchoAnswerV1(values))));
  }

  private MessageEnvelope response(SyntheticPeer peer, GNetDatasetResponseMsg payload) {
    return peer.answer(GNetCoreMessageCode.GT_NET_DATASET_RESPONSE_S, null, payload, objectMapper);
  }

  private static List<GNetEntityPublicDTO> publishedEntities(SyntheticPeer peer) {
    return peer.published.getGnetEntities().stream().map(GNetEntityPublicDTO::new).toList();
  }

  private GNetEntity stored(SyntheticPeer peer, IExchangeKindType kind) {
    return gnetJpaRepository.findByDomainRemoteName(peer.domain()).getEntityByKind(kind.getValue()).orElseThrow();
  }

  private GNetEntity publish(GNet peer, GNetEntityPublicDTO entity) {
    GNet current = gnetJpaRepository.findById(peer.getIdGNet()).orElseThrow();
    GNetPublishedStateSync.applyEntities(current, List.of(entity));
    return gnetJpaRepository.save(current).getEntityByKind(entity.getEntityKind()).orElseThrow();
  }

  private static GNet newGNet(String domain) {
    GNet gnet = new GNet();
    gnet.setDomainRemoteName(domain);
    gnet.setTimeZone("UTC");
    gnet.setDailyRequestLimit(1000);
    gnet.setServerOnline(GNetServerOnlineStatusTypes.SOS_ONLINE);
    return gnet;
  }

  private static GNetEntity open(GNet gnet, IExchangeKindType kind) {
    GNetEntity entity = gnet.getOrCreateEntityByKind(kind.getValue());
    entity.setAcceptRequest(AcceptRequestTypes.AC_OPEN);
    entity.setServerState(GNetServerStateTypes.SS_OPEN);
    return entity;
  }

  /** A peer with a completed handshake and, if wanted, an agreement for the kind that needs one. */
  private GNet storedPeer(String domain, boolean granted) {
    GNet leftOver = gnetJpaRepository.findByDomainRemoteName(domain);
    if (leftOver != null) {
      gnetJpaRepository.delete(leftOver);
    }
    GNet peer = newGNet(domain);
    if (granted) {
      open(peer, STREAM).getOrCreateConfigEntity().setExchange(true);
    }
    peer = gnetJpaRepository.save(peer);
    createdPeers.add(peer.getIdGNet());
    GNetConfig config = new GNetConfig();
    config.setIdGNet(peer.getIdGNet());
    config.setTokenThis(TOKEN);
    config.setTokenRemote(TOKEN);
    gnetConfigJpaRepository.save(config);
    return gnetJpaRepository.findById(peer.getIdGNet()).orElseThrow();
  }

  private GNetConfig config(GNet peer) {
    return gnetConfigJpaRepository.findById(peer.getIdGNet()).orElseThrow();
  }

  private MessageEnvelope query(GNet peer, String dataset, int version, List<String> keys, int textLength) {
    return MessageEnvelope.forExchange(peer, GNetCoreMessageCode.GT_NET_DATASET_SEL_C.getValue(),
        objectMapper.valueToTree(
            new GNetDatasetQueryMsg(dataset, version, objectMapper.valueToTree(new EchoQuery(keys, textLength)))));
  }

  private MessageEnvelope dataRequest(GNet peer, IntegrationExchangeKindType... kinds) {
    MessageEnvelope envelope = MessageEnvelope.forExchange(peer,
        GNetCoreMessageCode.GT_NET_DATA_REQUEST_SEL_RR_C.getValue(),
        objectMapper.valueToTree(Map.of("entityKinds", List.of(kinds))));
    envelope.idSourceGNetMessage = 100 + kinds.length;
    envelope.gnetMessageParamMap = Map.of();
    return envelope;
  }

  private JsonNode ask(GNet peer, String dataset, int version, List<String> keys, int textLength) {
    return post(query(peer, dataset, version, keys, textLength));
  }

  private String askRaw(GNet peer, int textLength) {
    return postRaw(query(peer, IntegrationDatasets.ECHO_V1.name(), 1, List.of("k"), textLength));
  }

  private JsonNode post(MessageEnvelope envelope) {
    return objectMapper.readTree(postRaw(envelope));
  }

  private String postRaw(MessageEnvelope envelope) {
    byte[] body = restTestClient.post().uri(RequestMappings.GTNET_M2M_MAP)
        .header(GNetM2MResource.AUTHORIZATION_HEADER, TOKEN)
        .contentType(org.springframework.http.MediaType.APPLICATION_JSON).body(envelope).exchange().expectStatus()
        .isOk().expectBody().returnResult().getResponseBody();
    return new String(body, StandardCharsets.UTF_8);
  }

  private List<String> echoed(JsonNode answer) {
    assertThat(answer.get("messageCode").asInt()).as(answer.toString())
        .isEqualTo(GNetCoreMessageCode.GT_NET_DATASET_RESPONSE_S.getValue());
    GNetDatasetResponseMsg payload = objectMapper.treeToValue(answer.get("payload"), GNetDatasetResponseMsg.class);
    return objectMapper.treeToValue(payload.body(), EchoAnswerV1.class).values();
  }

  private static void assertRefused(JsonNode answer, String errorMsgCode) {
    assertThat(answer.get("messageCode").asInt()).isEqualTo(GNetCoreMessageCode.GT_NET_ERROR_S.getValue());
    assertThat(answer.get("errorMsgCode").asString()).isEqualTo(errorMsgCode);
  }
}
