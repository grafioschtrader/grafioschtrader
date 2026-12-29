package grafioschtrader.connector.instrument.generic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.LimitEntityTransactionException;
import grafiosch.repository.UserJpaRepository;
import grafiosch.service.EntityLimitService;
import grafioschtrader.config.LimitKeyConfig;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.repository.GenericConnectorDefJpaRepository;
import grafioschtrader.rest.BaseIntegrationTest;

/** What remains in the database when a draft is saved, and which drafts are refused. */
@TestInstance(Lifecycle.PER_CLASS)
class ConnectorDraftServiceTest extends BaseIntegrationTest {

  private static final String SHORT_ID = "draftsaved";
  private static final String DRAFT = """
      {"shortId": "draftsaved", "readableName": "Saved draft", "domainUrl": "https://api.example.com/",
       "description": {"de": " Kurse ", "en": "Prices"}, "supportedCategories": ["EQUITIES"],
       "httpHeaders": [{"name": "X-Client", "value": "gt"}],
       "endpoints": [{"feedSupport": "FS_HISTORY", "instrumentType": "SECURITY", "urlTemplate": "h/{ticker}",
       "responseFormat": "JSON", "jsonDataStructure": "ARRAY_OF_OBJECTS", "options": ["SKIP_WEEKEND_DATA"],
       "fieldMappings": [{"targetField": "date", "source": "d"}, {"targetField": "close", "source": "c"}]}]}""";

  @Autowired
  private ConnectorDraftService service;
  @Autowired
  private ConnectorDraftCheckService checkService;
  @Autowired
  private GenericConnectorDefJpaRepository connectorDefs;
  @Autowired
  private GenericFeedConnectorFactory factory;
  @Autowired
  private UserJpaRepository users;
  @Autowired
  private EntityLimitService entityLimits;
  @Autowired
  private JdbcTemplate jdbcTemplate;

  private User user;

  @BeforeAll
  void setUp() {
    user = users
        .findById(jdbcTemplate.queryForObject("SELECT id_user FROM user WHERE nickname = 'alledit'", Integer.class))
        .orElseThrow();
    signIn();
    removeConnector();
  }

  @AfterEach
  void cleanUp() {
    removeConnector();
    removeLimits();
  }

  @AfterAll
  void tearDown() {
    jdbcTemplate.update(
        "DELETE FROM user_entity_change_count WHERE id_user = ? AND entity_name = ? AND date = CURDATE()",
        user.getIdUser(), GenericConnectorDef.class.getSimpleName());
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("A saved draft is complete, inactive, private to this installation and belongs to the user")
  void savedDraft() throws Exception {
    int changes = changesOfToday();

    Integer id = service.save(draft(Map.of()), user).getIdGenericConnector();

    GenericConnectorDef stored = connectorDefs.findById(id).orElseThrow();
    assertThat(stored.isActivated()).isFalse();
    assertThat(stored.isGtNetSendAllowed()).isFalse();
    assertThat(stored.getCreatedBy()).isEqualTo(user.getIdUser());
    assertThat(stored.getDescriptionNLS().getMap()).containsEntry("de", "Kurse").containsEntry("en", "Prices");
    assertThat(stored.getHttpHeaders()).singleElement()
        .satisfies(header -> assertThat(header.getHeaderValue()).isEqualTo("gt"));
    assertThat(stored.getEndpoints()).singleElement().satisfies(endpoint -> {
      assertThat(endpoint.getUrlTemplate()).isEqualTo("h/{ticker}");
      assertThat(endpoint.isEverUsedSuccessfully()).isFalse();
      assertThat(endpoint.getEndpointOptions()).hasSize(1);
      assertThat(endpoint.getFieldMappings()).hasSize(2);
    });
    assertThat(changesOfToday()).isEqualTo(changes + 1);

    factory.reload();
    assertThat(factory.getRegisteredConnectors()).extracting(IFeedConnector::getShortID).doesNotContain(SHORT_ID);
  }

  @Test
  @DisplayName("A short id in use, a reserved one and a missing text are refused with the path")
  void refusedDrafts() throws Exception {
    assertRefused("shortId", Map.of("shortId", "finnhub"));
    Map<String, Object> withoutName = new HashMap<>();
    withoutName.put("readableName", null);
    assertRefused("readableName", withoutName);
    assertRefused("description.de", Map.of("description", Map.of("en", "Prices")));
    assertRefused("description.en", Map.of("description", Map.of("de", "Kurse", "en", "  ")));
    assertThat(connectorDefs.findByShortId(SHORT_ID)).isEmpty();

    service.save(draft(Map.of()), user);
    assertRefused("shortId", Map.of());
  }

  @Test
  @DisplayName("Two requests for the same short id at the same time leave one connector and one readable refusal")
  void sameShortIdAtTheSameTime() {
    CyclicBarrier start = new CyclicBarrier(2);
    List<CompletableFuture<Throwable>> requests = new ArrayList<>();
    for (int i = 0; i < 2; i++) {
      requests.add(CompletableFuture.supplyAsync(() -> {
        signIn();
        try {
          start.await();
          service.save(draft(Map.of()), user);
          return null;
        } catch (Throwable e) {
          return e;
        } finally {
          SecurityContextHolder.clearContext();
        }
      }));
    }

    List<Throwable> failures = requests.stream().map(CompletableFuture::join).filter(e -> e != null).toList();

    assertThat(failures).singleElement().isInstanceOfSatisfying(ConnectorDraftException.class,
        e -> assertThat(e.getMessageKey()).isEqualTo("gt.connector.draft.short.id.exists"));
    assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM generic_connector_def WHERE short_id = ?",
        Integer.class, SHORT_ID)).isEqualTo(1);
  }

  @Test
  @DisplayName("The limits of connectors and of changes per day apply, the used up checks of the day do not")
  void limits() throws Exception {
    setLimit(0, GenericConnectorDef.class.getSimpleName());
    assertThatThrownBy(() -> service.save(draft(Map.of()), user)).isInstanceOfSatisfying(DataViolationException.class,
        e -> assertThat(e.getDataViolation().getFirst().getMessageKey())
            .isEqualTo("gt.connector.draft.max.connectors"));

    removeLimits();
    setLimit(1, GenericConnectorDef.class.getSimpleName());
    assertThatThrownBy(() -> service.save(draft(Map.of()), user)).isInstanceOf(LimitEntityTransactionException.class);
    assertThat(connectorDefs.findByShortId(SHORT_ID)).isEmpty();

    removeLimits();
    setLimit(2, LimitKeyConfig.ENTITY_NAME_CONNECTOR_DRAFT_CHECK);
    assertThat(service.save(draft(Map.of()), user).getIdGenericConnector()).isPositive();
  }

  @Test
  @DisplayName("A changed draft replaces the stored connector, and only the GTNet setting survives")
  void changedDraft() throws Exception {
    Integer id = service.save(draft(Map.of()), user).getIdGenericConnector();
    jdbcTemplate.update("UPDATE generic_connector_def SET gt_net_send_allowed = 1 WHERE id_generic_connector = ?", id);
    Integer idHistory = connectorDefs.findById(id).orElseThrow().getEndpoints().getFirst().getIdEndpoint();
    int updates = countOfToday("count_update");
    Map<String, Object> changes = ConnectorDraftValidatorTest.map("""
        {"readableName": "Changed draft", "description": {"de": "Neu", "en": "New"}, "httpHeaders": [],
         "endpoints": [{"feedSupport": "FS_INTRA", "instrumentType": "SECURITY", "urlTemplate": "q/{ticker}",
         "responseFormat": "JSON", "jsonDataStructure": "SINGLE_OBJECT",
         "fieldMappings": [{"targetField": "last", "source": "l"}]},
         {"feedSupport": "FS_HISTORY", "instrumentType": "SECURITY", "urlTemplate": "bars/{ticker}/{fromYear}",
         "responseFormat": "JSON", "jsonDataStructure": "ARRAY_OF_OBJECTS",
         "fieldMappings": [{"targetField": "date", "source": "t"}, {"targetField": "close", "source": "c"},
         {"targetField": "open", "source": "o"}]}]}""");

    service.update(draft(changes), user);

    GenericConnectorDef stored = connectorDefs.findById(id).orElseThrow();
    assertThat(stored.getReadableName()).isEqualTo("Changed draft");
    assertThat(stored.isActivated()).isFalse();
    assertThat(stored.isGtNetSendAllowed()).isTrue();
    assertThat(stored.getCreatedBy()).isEqualTo(user.getIdUser());
    assertThat(stored.getDescriptionNLS().getMap()).containsEntry("de", "Neu").containsEntry("en", "New");
    assertThat(stored.getHttpHeaders()).isEmpty();
    assertThat(stored.getEndpoints()).hasSize(2);
    assertThat(stored.getEndpoints().getFirst()).satisfies(history -> {
      assertThat(history.getIdEndpoint()).isEqualTo(idHistory);
      assertThat(history.getUrlTemplate()).isEqualTo("bars/{ticker}/{fromYear}");
      assertThat(history.getEndpointOptions()).isEmpty();
      assertThat(history.getFieldMappings()).extracting(mapping -> mapping.getSourceExpression())
          .containsExactlyInAnyOrder("t", "c", "o");
    });
    assertThat(countOfToday("count_update")).isEqualTo(updates + 1);

    ConnectorDraft read = service.read(SHORT_ID, user);
    service.update(read, user);
    assertThat(service.read(SHORT_ID, user)).isEqualTo(read);

    service.update(draft(Map.of()), user);
    assertThat(connectorDefs.findById(id).orElseThrow().getEndpoints()).singleElement()
        .satisfies(history -> assertThat(history.getFieldMappings()).hasSize(2));
  }

  @Test
  @DisplayName("Only an inactive connector of the user that never delivered a price can be read and changed")
  void unchangeableConnectors() throws Exception {
    assertUnchangeable("not.found");
    Integer id = service.save(draft(Map.of()), user).getIdGenericConnector();

    jdbcTemplate.update("UPDATE generic_connector_def SET activated = 1 WHERE id_generic_connector = ?", id);
    assertUnchangeable("in.use");
    jdbcTemplate.update("UPDATE generic_connector_def SET activated = 0 WHERE id_generic_connector = ?", id);
    jdbcTemplate
        .update("UPDATE generic_connector_endpoint SET ever_used_successfully = 1 WHERE id_generic_connector = ?", id);
    assertUnchangeable("in.use");
    jdbcTemplate
        .update("UPDATE generic_connector_endpoint SET ever_used_successfully = 0 WHERE id_generic_connector = ?", id);
    jdbcTemplate
        .update("UPDATE generic_connector_http_header SET header_name = 'Cookie' WHERE id_generic_connector = ?", id);
    assertUnchangeable("other.settings");
    jdbcTemplate
        .update("UPDATE generic_connector_http_header SET header_name = 'X-Client' WHERE id_generic_connector = ?", id);
    jdbcTemplate.update("UPDATE generic_connector_def SET created_by = ? WHERE id_generic_connector = ?",
        user.getIdUser() + 1, id);
    assertUnchangeable("not.own");
    jdbcTemplate.update("UPDATE generic_connector_def SET created_by = ? WHERE id_generic_connector = ?",
        user.getIdUser(), id);

    ConnectorDraftException otherDomain = catchThrowableOfType(ConnectorDraftException.class,
        () -> service.update(draft(Map.of("domainUrl", "https://other.example.com/")), user));
    assertThat(otherDomain.getPath()).isEqualTo("domainUrl");
    assertThat(connectorDefs.findById(id).orElseThrow().getReadableName()).isEqualTo("Saved draft");
  }

  @Test
  @DisplayName("A change can be checked under the short id of the own draft, not under that of an activated connector")
  void checkOfAChange() throws Exception {
    Integer id = service.save(draft(Map.of()), user).getIdGenericConnector();
    ConnectorTestCase none = new ConnectorTestCase(null, null, null);
    assertThat(checkService.check(draft(Map.of()), none, user)).isNotNull();

    jdbcTemplate.update("UPDATE generic_connector_def SET activated = 1 WHERE id_generic_connector = ?", id);
    assertThat(
        catchThrowableOfType(ConnectorDraftException.class, () -> checkService.check(draft(Map.of()), none, user))
            .getMessageKey()).isEqualTo("gt.connector.draft.short.id.exists");
  }

  // ------------------------------------------------ Helpers ----------------------------------------------

  private static ConnectorDraft draft(Map<String, Object> changes) {
    Map<String, Object> draft = new HashMap<>(ConnectorDraftValidatorTest.map(DRAFT));
    draft.putAll(changes);
    return ConnectorDraftReader.readDraft(draft);
  }

  private void assertRefused(String path, Map<String, Object> changes) {
    ConnectorDraftException refusal = catchThrowableOfType(ConnectorDraftException.class,
        () -> service.save(draft(changes), user));
    assertThat(refusal).as(path).isNotNull();
    assertThat(refusal.getPath()).isEqualTo(path);
  }

  /** Neither reading nor changing is possible, whatever the draft contains. */
  private void assertUnchangeable(String messageKey) {
    assertThat(catchThrowableOfType(ConnectorDraftException.class, () -> service.read(SHORT_ID, user)).getMessageKey())
        .isEqualTo("gt.connector.draft." + messageKey);
    assertThat(catchThrowableOfType(ConnectorDraftException.class,
        () -> service.update(draft(Map.of("readableName", "Other")), user)).getMessageKey())
            .isEqualTo("gt.connector.draft." + messageKey);
  }

  private void signIn() {
    UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(user.getUsername(),
        null, user.getAuthorities());
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  /** A limit of zero for the user of this class. */
  private void setLimit(int limitType, String entityName) {
    jdbcTemplate.update("""
        INSERT INTO entity_limit (limit_type, entity_name, owner_scope, id_user, limit_value, created_by,
          last_modified_by, last_modified_time, version) VALUES (?, ?, ?, ?, 0, 0, 0, CURRENT_TIMESTAMP, 0)""",
        limitType, entityName, limitType == 0 ? ownerScopeOfConnectors() : null, user.getIdUser());
    entityLimits.evictUser(user.getIdUser());
  }

  private void removeLimits() {
    jdbcTemplate.update("DELETE FROM entity_limit WHERE id_user = ? AND entity_name IN (?, ?)", user.getIdUser(),
        GenericConnectorDef.class.getSimpleName(), LimitKeyConfig.ENTITY_NAME_CONNECTOR_DRAFT_CHECK);
    entityLimits.evictUser(user.getIdUser());
  }

  private Integer ownerScopeOfConnectors() {
    return (int) LimitKeyConfig.KEY_GENERIC_CONNECTOR_DEF.ownerScope().getValue();
  }

  private int changesOfToday() {
    return countOfToday("count_insert");
  }

  private int countOfToday(String column) {
    return jdbcTemplate.queryForObject("""
        SELECT COALESCE(SUM(%s), 0) FROM user_entity_change_count WHERE id_user = ? AND date = CURDATE()
        AND entity_name = 'GenericConnectorDef'""".formatted(column), Integer.class, user.getIdUser());
  }

  private void removeConnector() {
    connectorDefs.findByShortId(SHORT_ID).ifPresent(connectorDefs::delete);
  }
}
