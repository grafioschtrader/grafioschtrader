package grafioschtrader.rest;

import static grafioschtrader.rest.RequestGTMappings.IMPORTTRANSACTIONTEMPLATE_MAP;
import static grafioschtrader.rest.RequestGTMappings.IMPORTTRANSACTION_PLATFORM_MAP;
import static grafioschtrader.rest.RequestGTMappings.TRADINGPLATFORMPLAND_MAP;
import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.zip.ZipInputStream;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestInstance.Lifecycle;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.client.RestTestClient;

import grafiosch.limit.EntityLimitCache;
import grafiosch.rest.RequestMappings;
import grafiosch.types.Language;
import grafioschtrader.entities.ImportTransactionPlatform;
import grafioschtrader.entities.ImportTransactionTemplate;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.types.TemplateCategory;
import grafioschtrader.types.TemplateFormatType;
import grafioschtrader.types.TradingPlatformFeePlan;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Checks that the rights on an import template follow from its template group: the owner of the group writes directly,
 * everybody else without higher privileges submits a data change request, also for a new template. Requires the shared
 * users. Works on its own template groups and removes everything it creates.
 */
@TestInstance(Lifecycle.PER_CLASS)
@DisplayName("Rights on import templates")
class ImportTransactionTemplateResourceTest extends BaseIntegrationTest {

  /** Creator of the template group, a user with limits. */
  private static final String OWNER = RestTestHelper.LIMIT1;
  /** User with limits without rights on the group of the owner. */
  private static final String REQUESTER = RestTestHelper.LIMIT2;
  private static final String BYSTANDER = RestTestHelper.USER;
  /** Previous owner in the test of the owner change. Has shared data only from this test. */
  private static final String FORMER_OWNER = "templateowner";

  private static final String GROUP = "Template rights ";
  private static final String ENTITY = "ImportTransactionTemplate";
  private static final int OPEN = 0;
  private static final int REJECTED = 1;
  private static final int ACCEPTED = 2;
  private static final LocalDate SINCE = LocalDate.of(2020, 1, 1);
  private static final String TEXT = """
      TRANSACTION RECEIPT
      {transType|P|N} Reference: GT-00000000
      Date {date|P} Time {time|P}
      Sample Security Inc ISIN: {isin|P}
      Settlement currency {cac|SL|N}
      Charge CHF {ta|SL|N}
      [END]
      transType=FINANCE_COST|Financing
      dateFormat=dd.MM.yyyy
      timeFormat=HH:mm:ss
      overRuleSeparators=All<'|.>""";
  private static final String BROKEN_TEXT = "No configuration at all";

  @Autowired
  private JdbcTemplate jdbc;

  @Autowired
  private EntityLimitCache entityLimitCache;

  private ImportTransactionPlatform group;
  private ImportTransactionPlatform groupOfRequester;

  @BeforeAll
  void setUp() {
    RestTestHelper.inizializeUserTokens(restTestClient, jwtTokenHandler);
    removeEverything();
    group = createGroup(authenticatedClient(OWNER), "owner");
    groupOfRequester = createGroup(authenticatedClient(REQUESTER), "requester");
  }

  @BeforeEach
  void startWithEmptyGroups() {
    resetDailyLimits();
    removeProposals();
    jdbc.update("DELETE FROM imp_trans_template WHERE id_trans_imp_platform IN (?, ?)", id(group),
        id(groupOfRequester));
  }

  @AfterAll
  void removeEverything() {
    removeProposals();
    jdbc.update("DELETE FROM trading_platform_plan WHERE id_trans_imp_platform IN "
        + "(SELECT id_trans_imp_platform FROM imp_trans_platform WHERE name LIKE ?)", GROUP + "%");
    jdbc.update("DELETE t FROM imp_trans_template t JOIN imp_trans_platform p USING (id_trans_imp_platform) "
        + "WHERE p.name LIKE ?", GROUP + "%");
    jdbc.update("DELETE FROM imp_trans_platform WHERE name LIKE ?", GROUP + "%");
    jdbc.update("DELETE ur FROM user_role ur JOIN user u USING (id_user) WHERE u.nickname = ?", FORMER_OWNER);
    jdbc.update("DELETE FROM user WHERE nickname = ?", FORMER_OWNER);
    // The following tests and the browser suite find their full daily limit
    resetDailyLimits();
    // Refused requests count as security breach, which would block the shared users for the following tests
    jdbc.update("UPDATE user SET security_breach_count = 0 WHERE nickname IN (?, ?, ?)", OWNER, REQUESTER, BYSTANDER);
  }

  @Test
  @DisplayName("The owner of the group writes directly and the creator of a template has no rights of its own")
  void rightsFollowTheGroup() {
    ImportTransactionTemplate template = create(OWNER, template("First", SINCE));
    template.setTemplatePurpose("Changed by the owner");
    put(OWNER, template, 200);
    assertThat(purpose(template)).isEqualTo("Changed by the owner");
    assertThat(proposals(OPEN)).isZero();

    jdbc.update("UPDATE imp_trans_template SET created_by = ? WHERE id_trans_imp_template = ?", idUser(REQUESTER),
        template.getId());
    template = stored(template);
    template.setTemplatePurpose("Wish");
    put(REQUESTER, template, 200);
    assertThat(purpose(template)).isEqualTo("Changed by the owner");
    assertThat(proposalsFor(OWNER)).hasSize(1);
    assertThat(proposalsFor(BYSTANDER)).isEmpty();
    delete(REQUESTER, IMPORTTRANSACTIONTEMPLATE_MAP, template.getId(), 401);

    JsonNode proposal = proposalsFor(OWNER).getFirst();
    ImportTransactionTemplate accepted = stored(template);
    accepted.setTemplatePurpose(proposal.path("proposedEntity").path("templatePurpose").asString());
    accepted.setIdProposeRequest(idRequest(proposal));
    put(OWNER, accepted, 200);
    assertThat(purpose(template)).isEqualTo("Wish");
    assertThat(proposals(ACCEPTED)).isEqualTo(1);
  }

  @Test
  @DisplayName("Group, creator and creation time never come from the client")
  void protectedValues() {
    ImportTransactionTemplate template = create(OWNER, template("First", SINCE));
    template.setCreatedBy(idUser(BYSTANDER));
    put(OWNER, template, 200);
    assertThat(jdbc.queryForObject("SELECT created_by FROM imp_trans_template WHERE id_trans_imp_template = ?",
        Integer.class, template.getId())).isEqualTo(idUser(OWNER));

    template = stored(template);
    template.setIdTransactionImportPlatform(id(groupOfRequester));
    put(OWNER, template, 400);
    put(REQUESTER, template, 400);
    assertThat(stored(template).getIdTransactionImportPlatform()).isEqualTo(id(group));

    ImportTransactionPlatform forged = List
        .of(authenticatedClient(OWNER).get().uri(IMPORTTRANSACTION_PLATFORM_MAP).exchange().expectStatus().isOk()
            .expectBody(ImportTransactionPlatform[].class).returnResult().getResponseBody())
        .stream().filter(p -> p.getId().equals(id(group))).findFirst().orElseThrow();
    forged.setCreatedBy(idUser(BYSTANDER));
    authenticatedClient(OWNER).put().uri(IMPORTTRANSACTION_PLATFORM_MAP).body(forged).exchange().expectStatus().isOk();
    assertThat(jdbc.queryForObject("SELECT created_by FROM imp_trans_platform WHERE id_trans_imp_platform = ?",
        Integer.class, id(group))).isEqualTo(idUser(OWNER));
  }

  @Test
  @DisplayName("A faulty template or an occupied key leaves no request behind")
  void faultyRequests() {
    create(OWNER, template("First", SINCE));
    ImportTransactionTemplate second = create(OWNER, template("Second", SINCE.plusYears(1)));

    ImportTransactionTemplate broken = stored(second);
    broken.setTemplateAsTxt(BROKEN_TEXT);
    put(REQUESTER, broken, 400);
    ImportTransactionTemplate occupied = stored(second);
    occupied.setValidSince(SINCE);
    assertThat(put(REQUESTER, occupied, 400)).contains("First");
    post(REQUESTER, template("Third", SINCE), 400);
    ImportTransactionTemplate brokenNew = template("Fourth", SINCE.plusYears(2));
    brokenNew.setTemplateAsTxt(BROKEN_TEXT);
    post(REQUESTER, brokenNew, 400);
    assertThat(proposals(OPEN)).isZero();
  }

  @Test
  @DisplayName("A new template in a foreign group exists only once the owner accepts it")
  void proposeAndAcceptNewTemplate() {
    ImportTransactionTemplate wish = template("New", SINCE);
    wish.setNoteRequestOrReject("Missing so far");
    assertThat(post(REQUESTER, wish, 200).path("idTransactionImportTemplate").isNull()).isTrue();
    assertThat(templates()).isZero();

    JsonNode proposal = proposalsFor(OWNER).getFirst();
    assertThat(proposalsFor(BYSTANDER)).isEmpty();
    assertThat(proposal.path("entity").isNull()).isTrue();
    assertThat(proposal.path("proposeChangeEntity").path("noteRequest").asString()).isEqualTo("Missing so far");
    assertThat(proposal.path("proposedEntity").path("idTransactionImportPlatform").asInt()).isEqualTo(id(group));

    ImportTransactionTemplate decision = template("New", SINCE);
    decision.setIdProposeRequest(idRequest(proposal));
    post(BYSTANDER, decision, 400);
    post(REQUESTER, decision, 400);
    assertThat(templates()).isZero();

    ImportTransactionTemplate other = create(OWNER, template("Other", SINCE.plusYears(1)));
    other.setIdProposeRequest(idRequest(proposal));
    put(OWNER, other, 400);
    decision.setIdProposeRequest(Integer.MAX_VALUE);
    post(OWNER, decision, 400);
    assertThat(proposals(OPEN)).isEqualTo(1);

    decision.setIdProposeRequest(idRequest(proposal));
    ImportTransactionTemplate created = stored(post(OWNER, decision, 200).path("idTransactionImportTemplate").asInt());
    assertThat(created).satisfies(t -> {
      assertThat(t.getTemplatePurpose()).isEqualTo("New");
      assertThat(t.getTemplateAsTxt()).isEqualTo(TEXT);
      assertThat(t.getTemplateCategory()).isEqualTo(TemplateCategory.BUY_SELL_INSTRUMENT);
      assertThat(t.getTemplateFormatType()).isEqualTo(TemplateFormatType.PDF);
      assertThat(t.getTemplateLanguage()).isEqualTo("en");
      assertThat(t.getValidSince()).isEqualTo(SINCE);
    });
    assertThat(proposals(ACCEPTED)).isEqualTo(1);
    post(OWNER, decision, 400);
    assertThat(templates()).isEqualTo(2);
  }

  @Test
  @DisplayName("A request to change a template can not be accepted as a new template")
  void changeIsNoCreation() {
    ImportTransactionTemplate template = create(OWNER, template("First", SINCE));
    ImportTransactionTemplate wish = stored(template);
    wish.setTemplatePurpose("Wish");
    put(REQUESTER, wish, 200);
    ImportTransactionTemplate decision = template("Wish", SINCE.plusYears(1));
    decision.setIdProposeRequest(idRequest(proposalsFor(OWNER).getFirst()));
    post(OWNER, decision, 400);
    assertThat(templates()).isEqualTo(1);
    assertThat(proposals(OPEN)).isEqualTo(1);
  }

  @Test
  @DisplayName("The owner refuses a new template")
  void rejectNewTemplate() {
    post(REQUESTER, template("New", SINCE), 200);
    assertThat(reject(OWNER, proposalsFor(OWNER).getFirst(), "Not needed")).isEqualTo(200);
    assertThat(templates()).isZero();
    JsonNode own = authenticatedClient(REQUESTER).get().uri(RequestMappings.PROPOSECHANGEENTITY_MAP).exchange()
        .expectStatus().isOk().expectBody(JsonNode.class).returnResult().getResponseBody();
    assertThat(own.toString()).contains("Not needed");
  }

  @Test
  @DisplayName("The limit of the accepting user counts and a refused acceptance can be repeated")
  void ownerAtLimit() {
    ImportTransactionTemplate obstacle = create(OWNER, template("Obstacle", SINCE));
    post(REQUESTER, template("New", SINCE.plusYears(1)), 200);
    ImportTransactionTemplate decision = template("New", SINCE.plusYears(1));
    decision.setIdProposeRequest(idRequest(proposalsFor(OWNER).getFirst()));
    Integer owned = jdbc.queryForObject("SELECT COUNT(*) FROM imp_trans_template WHERE created_by = ?", Integer.class,
        idUser(OWNER));
    jdbc.update("""
        INSERT INTO entity_limit (limit_type, entity_name, owner_scope, id_user, limit_value, created_by,
          last_modified_by, version)
        SELECT limit_type, entity_name, owner_scope, ?, ?, 0, 0, 0 FROM entity_limit
        WHERE limit_type = 0 AND entity_name = ? AND id_user IS NULL AND id_role IS NULL""", idUser(OWNER), owned,
        ENTITY);
    entityLimitCache.evictUser(idUser(OWNER));
    try {
      post(OWNER, decision, 401);
      assertThat(proposals(OPEN)).isEqualTo(1);
      delete(OWNER, IMPORTTRANSACTIONTEMPLATE_MAP, obstacle.getId(), 204);
      post(OWNER, decision, 200);
      assertThat(proposals(ACCEPTED)).isEqualTo(1);
    } finally {
      removeLimitsOfOwner();
    }
  }

  @Test
  @DisplayName("Of two simultaneous decisions on a request exactly one counts")
  void simultaneousDecisions() throws Exception {
    for (int i = 0; i < 4; i++) {
      startWithEmptyGroups();
      ImportTransactionTemplate template = create(OWNER, template("First", SINCE));
      ImportTransactionTemplate wish = stored(template);
      wish.setTemplatePurpose("Wish");
      put(REQUESTER, wish, 200);
      JsonNode change = proposalsFor(OWNER).getFirst();
      wish.setIdProposeRequest(idRequest(change));
      List<Integer> status = together(() -> status(authenticatedClient(OWNER).put(), wish),
          () -> reject(OWNER, change, "No"));
      assertThat(status).as("change").containsExactlyInAnyOrder(200, 400);
      boolean accepted = status.getFirst() == 200;
      assertThat(purpose(template)).isEqualTo(accepted ? "Wish" : "First");
      assertThat(proposals(accepted ? ACCEPTED : REJECTED)).isEqualTo(1);

      ImportTransactionTemplate creation = template("New", SINCE.plusYears(1));
      post(REQUESTER, creation, 200);
      JsonNode proposal = proposalsFor(OWNER).getFirst();
      creation.setIdProposeRequest(idRequest(proposal));
      status = together(() -> status(authenticatedClient(OWNER).post(), creation),
          () -> reject(OWNER, proposal, "No"));
      assertThat(status).as("creation").containsExactlyInAnyOrder(200, 400);
      assertThat(templates()).isEqualTo(status.getFirst() == 200 ? 2 : 1);
    }
  }

  @Test
  @DisplayName("Of two requests with the same key only one can be accepted, also at the same time")
  void sameKeyTwice() throws Exception {
    for (int i = 0; i < 4; i++) {
      startWithEmptyGroups();
      ImportTransactionTemplate first = template("From requester", SINCE);
      ImportTransactionTemplate second = template("From bystander", SINCE);
      post(REQUESTER, first, 200);
      first.setIdProposeRequest(idRequest(proposalsFor(OWNER).getFirst()));
      post(BYSTANDER, second, 200);
      second.setIdProposeRequest(proposalsFor(OWNER).stream().map(this::idRequest)
          .filter(id -> !id.equals(first.getIdProposeRequest())).findFirst().orElseThrow());
      assertThat(together(() -> status(authenticatedClient(OWNER).post(), first),
          () -> status(authenticatedClient(OWNER).post(), second))).containsExactlyInAnyOrder(200, 400);
      assertThat(templates()).isEqualTo(1);
      assertThat(proposals(OPEN)).isEqualTo(1);
      assertThat(proposals(ACCEPTED)).isEqualTo(1);
    }
  }

  @Test
  @DisplayName("An open request goes to the new owner of the group")
  void ownerChange() {
    RestTestClient formerOwner = registerFormerOwner();
    int idFormerOwner = idUser(FORMER_OWNER);
    ImportTransactionPlatform moved = createGroup(formerOwner, "moved");
    ImportTransactionTemplate wish = template("New", SINCE);
    wish.setIdTransactionImportPlatform(id(moved));
    post(REQUESTER, wish, 200);
    JsonNode proposal = proposalsFor(formerOwner).getFirst();

    authenticatedClient(RestTestHelper.ADMIN).patch()
        .uri(RequestMappings.USERADMIN_MAP + "/" + idFormerOwner + "/" + idUser(OWNER)).exchange().expectStatus()
        .isOk();

    assertThat(proposalsFor(formerOwner)).isEmpty();
    assertThat(proposalsFor(OWNER)).hasSize(1);
    wish.setIdProposeRequest(idRequest(proposal));
    assertThat(status(formerOwner.post(), wish)).isEqualTo(400);
    assertThat(reject(formerOwner, proposal, "No")).isNotEqualTo(200);
    assertThat(proposals(OPEN)).isEqualTo(1);
    post(OWNER, wish, 200);
    assertThat(proposals(ACCEPTED)).isEqualTo(1);
  }

  @Test
  @DisplayName("Upload into a foreign group submits requests and repeats none of them")
  void uploadIntoForeignGroup() {
    ImportTransactionTemplate existing = create(OWNER, template("Existing", SINCE));
    create(OWNER, template("Same", SINCE.plusYears(1)));
    var files = Map.of(fileName(SINCE), withPurpose("Improved"), fileName(SINCE.plusYears(1)), withPurpose("Same"),
        fileName(SINCE.plusYears(2)), withPurpose("New"));

    assertThat(upload(REQUESTER, files)).isEqualTo(Map.of("proposedNew", 1, "proposedUpdated", 1, "unchanged", 1));
    assertThat(purpose(existing)).isEqualTo("Existing");
    assertThat(templates()).isEqualTo(2);
    assertThat(proposalsFor(OWNER)).anySatisfy(p -> {
      assertThat(p.path("entity").path("idTransactionImportTemplate").asInt()).isEqualTo(existing.getId());
      assertThat(p.path("proposeChangeEntity").path("noteRequest").asString()).isEqualTo(fileName(SINCE));
    });

    assertThat(upload(REQUESTER, files)).isEqualTo(Map.of("unchanged", 3));
    assertThat(proposals(OPEN)).isEqualTo(2);
  }

  @Test
  @DisplayName("A faulty file does not stop the upload")
  void uploadWithFaultyFiles() {
    assertThat(upload(OWNER,
        Map.of(fileName(SINCE), withPurpose("A"), fileName(SINCE.plusYears(1)), BROKEN_TEXT + "\ntemplatePurpose=B",
            fileName(SINCE.plusYears(2)), withPurpose("C"), "unknown-pdf-20200101-en.tmpl", withPurpose("D"),
            "buy_sell_instrument.tmpl", withPurpose("E"))))
                .isEqualTo(Map.of("successNew", 2, "contentError", 1, "fileNameError", 2));
    assertThat(templates()).isEqualTo(2);
  }

  @Test
  @DisplayName("An exported template is recognized as unchanged, also with an exhausted daily limit")
  void uploadOfExport() throws IOException {
    create(OWNER, template("First", SINCE));
    byte[] zip = authenticatedClient(OWNER).get().uri(IMPORTTRANSACTIONTEMPLATE_MAP + "/exportalltemplates/" + id(group))
        .exchange().expectStatus().isOk().expectBody(byte[].class).returnResult().getResponseBody();
    try (var in = new ZipInputStream(new ByteArrayInputStream(zip))) {
      String name = in.getNextEntry().getName();
      String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      jdbc.update("""
          INSERT INTO entity_limit (limit_type, entity_name, id_user, limit_value, created_by, last_modified_by,
            version) VALUES (1, ?, ?, 1, 0, 0, 0)""", ENTITY, idUser(OWNER));
      entityLimitCache.evictUser(idUser(OWNER));
      // Creating the template used the only operation of the day
      post(OWNER, template("Second", SINCE.plusYears(1)), 400);
      String unix = text.replace("\r\n", "\n");
      assertThat(upload(OWNER, Map.of(name, unix))).isEqualTo(Map.of("unchanged", 1));
      assertThat(upload(OWNER, Map.of(name, unix.replace("\n", "\r\n")))).isEqualTo(Map.of("unchanged", 1));
    } finally {
      removeLimitsOfOwner();
    }
  }

  @Test
  @DisplayName("Requests for new templates disappear with their group, unless the group stays")
  void deleteGroup() {
    ImportTransactionPlatform deletable = createGroup(authenticatedClient(OWNER), "deletable");
    ImportTransactionTemplate wish = template("New", SINCE);
    wish.setIdTransactionImportPlatform(id(deletable));
    post(REQUESTER, wish, 200);

    TradingPlatformPlan plan = new TradingPlatformPlan();
    plan.setTransactionFeePlan(TradingPlatformFeePlan.getTradingPlatformFeePlan((byte) 0));
    plan.setImportTransactionPlatform(deletable);
    plan.setPlatformPlanNameByLanguage(GROUP, Language.GERMAN);
    plan.setPlatformPlanNameByLanguage(GROUP, Language.ENGLISH);
    TradingPlatformPlan created = authenticatedClient(RestTestHelper.ADMIN).post().uri(TRADINGPLATFORMPLAND_MAP)
        .body(plan).exchange().expectStatus().isOk().expectBody(TradingPlatformPlan.class).returnResult()
        .getResponseBody();
    delete(OWNER, IMPORTTRANSACTION_PLATFORM_MAP, id(deletable), 400);
    assertThat(proposals(OPEN)).isEqualTo(1);

    delete(RestTestHelper.ADMIN, TRADINGPLATFORMPLAND_MAP, created.getId(), 204);
    delete(OWNER, IMPORTTRANSACTION_PLATFORM_MAP, id(deletable), 204);
    assertThat(proposals(OPEN)).isZero();
    post(REQUESTER, wish, 404);
  }

  // Requests
  private ImportTransactionTemplate template(String purpose, LocalDate validSince) {
    var template = new ImportTransactionTemplate(TemplateCategory.BUY_SELL_INSTRUMENT, TemplateFormatType.PDF, "en");
    template.setIdTransactionImportPlatform(id(group));
    template.setTemplatePurpose(purpose);
    template.setTemplateAsTxt(TEXT);
    template.setValidSince(validSince);
    return template;
  }

  private ImportTransactionPlatform createGroup(RestTestClient client, String name) {
    var platform = new ImportTransactionPlatform();
    platform.setName(GROUP + name);
    return client.post().uri(IMPORTTRANSACTION_PLATFORM_MAP).body(platform).exchange().expectStatus().isOk()
        .expectBody(ImportTransactionPlatform.class).returnResult().getResponseBody();
  }

  private ImportTransactionTemplate create(String user, ImportTransactionTemplate template) {
    return stored(post(user, template, 200).path("idTransactionImportTemplate").asInt());
  }

  private JsonNode post(String user, ImportTransactionTemplate template, int status) {
    return authenticatedClient(user).post().uri(IMPORTTRANSACTIONTEMPLATE_MAP).body(template).exchange().expectStatus()
        .isEqualTo(status).expectBody(JsonNode.class).returnResult().getResponseBody();
  }

  private String put(String user, ImportTransactionTemplate template, int status) {
    return authenticatedClient(user).put().uri(IMPORTTRANSACTIONTEMPLATE_MAP).body(template).exchange().expectStatus()
        .isEqualTo(status).expectBody(String.class).returnResult().getResponseBody();
  }

  private int status(RestTestClient.RequestBodyUriSpec request, ImportTransactionTemplate template) {
    return request.uri(IMPORTTRANSACTIONTEMPLATE_MAP).body(template).exchange().returnResult(String.class).getStatus()
        .value();
  }

  private void delete(String user, String path, Integer id, int status) {
    authenticatedClient(user).delete().uri(path + "/" + id).exchange().expectStatus().isEqualTo(status);
  }

  private int reject(String user, JsonNode proposal, String note) {
    return reject(authenticatedClient(user), proposal, note);
  }

  private int reject(RestTestClient client, JsonNode proposal, String note) {
    var request = ((ObjectNode) proposal.path("proposeChangeEntity").deepCopy())
        .put("dataChangeState", "REJECT").put("noteAcceptReject", note);
    return client.put().uri(RequestMappings.PROPOSECHANGEENTITY_MAP).body(request).exchange()
        .returnResult(String.class).getStatus().value();
  }

  private List<JsonNode> proposalsFor(String user) {
    return proposalsFor(authenticatedClient(user));
  }

  private List<JsonNode> proposalsFor(RestTestClient client) {
    return client.get().uri(RequestMappings.PROPOSECHANGEENTITY_MAP + "/withentity").exchange().expectStatus().isOk()
        .expectBody(JsonNode.class).returnResult().getResponseBody().valueStream()
        .filter(p -> ENTITY.equals(p.path("proposeChangeEntity").path("entity").asString())).toList();
  }

  private Integer idRequest(JsonNode proposal) {
    return proposal.path("proposeChangeEntity").path("idProposeRequest").asInt();
  }

  /** Uploads files into the group of the owner and returns the counters that are not zero. */
  private Map<String, Integer> upload(String user, Map<String, String> files) {
    var parts = new MultipartBodyBuilder();
    files.forEach((name, text) -> parts.part("file", text.getBytes(StandardCharsets.UTF_8)).filename(name)
        .contentType(MediaType.TEXT_PLAIN));
    return authenticatedClient(user).post()
        .uri(IMPORTTRANSACTIONTEMPLATE_MAP + "/uploadtemplatefiles/" + id(group))
        .contentType(MediaType.MULTIPART_FORM_DATA).body(parts.build()).exchange().expectStatus().isOk()
        .expectBody(JsonNode.class).returnResult().getResponseBody().properties().stream()
        .filter(e -> e.getValue().asInt() != 0)
        .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().asInt()));
  }

  private static String fileName(LocalDate validSince) {
    return "buy_sell_instrument-pdf-" + validSince.toString().replace("-", "") + "-en.tmpl";
  }

  private static String withPurpose(String purpose) {
    return TEXT + "\ntemplatePurpose=" + purpose;
  }

  /** Runs both requests at the same moment and returns their results in the order of the arguments. */
  private static List<Integer> together(Callable<Integer> first, Callable<Integer> second) throws Exception {
    var barrier = new CyclicBarrier(2);
    try (var executor = Executors.newFixedThreadPool(2)) {
      Future<Integer> a = executor.submit(() -> {
        barrier.await();
        return first.call();
      });
      Future<Integer> b = executor.submit(() -> {
        barrier.await();
        return second.call();
      });
      return List.of(a.get(), b.get());
    }
  }

  // Database
  /** Copies a user with limits, so that the transfer moves nothing but the data of this test. */
  private RestTestClient registerFormerOwner() {
    var user = RestTestHelper.getUserByNickname(OWNER);
    String email = FORMER_OWNER + "@example.com";
    jdbc.update("""
        INSERT INTO user (id_tenant, nickname, email, password, locale, timezone_offset, enabled, created_by,
          last_modified_by, version)
        SELECT id_tenant, ?, ?, password, locale, timezone_offset, 1, 0, 0, 0 FROM user WHERE nickname = ?""",
        FORMER_OWNER, email, OWNER);
    jdbc.update("INSERT INTO user_role (id_user, id_role) SELECT ?, id_role FROM user_role WHERE id_user = ?",
        idUser(FORMER_OWNER), idUser(OWNER));
    String token = restTestClient.post().uri("/api/login")
        .body(Map.of("email", email, "password", user.password, "timezoneOffset", user.timezoneOffset)).exchange()
        .expectStatus().isOk().expectBody(String.class).returnResult().getResponseHeaders().getFirst("x-auth-token");
    return restTestClient.mutate().defaultHeader("x-auth-token", token).build();
  }

  private ImportTransactionTemplate stored(ImportTransactionTemplate template) {
    return stored(template.getId());
  }

  private ImportTransactionTemplate stored(Integer idTemplate) {
    return List
        .of(authenticatedClient(OWNER).get()
            .uri(IMPORTTRANSACTIONTEMPLATE_MAP + "/importtransactionplatform/" + id(group) + "?excludeTemplate=false")
            .exchange().expectStatus().isOk().expectBody(ImportTransactionTemplate[].class).returnResult()
            .getResponseBody())
        .stream().filter(t -> t.getId().equals(idTemplate)).findFirst().orElseThrow();
  }

  private String purpose(ImportTransactionTemplate template) {
    return stored(template).getTemplatePurpose();
  }

  private Integer id(ImportTransactionPlatform platform) {
    return platform.getIdTransactionImportPlatform();
  }

  private Integer idUser(String nickname) {
    return jdbc.queryForObject("SELECT id_user FROM user WHERE nickname = ?", Integer.class, nickname);
  }

  private int templates() {
    return jdbc.queryForObject("SELECT COUNT(*) FROM imp_trans_template WHERE id_trans_imp_platform = ?",
        Integer.class, id(group));
  }

  private int proposals(int state) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM propose_request WHERE entity = ? AND data_change_state = ?",
        Integer.class, ENTITY, state);
  }

  private void removeLimitsOfOwner() {
    jdbc.update("DELETE FROM entity_limit WHERE entity_name = ? AND id_user = ?", ENTITY, idUser(OWNER));
    entityLimitCache.evictUser(idUser(OWNER));
  }

  private void removeProposals() {
    jdbc.update("DELETE FROM propose_request WHERE entity = ?", ENTITY);
  }

  private void resetDailyLimits() {
    jdbc.update("DELETE FROM user_entity_change_count WHERE entity_name IN (?, 'ImportTransactionPlatform') "
        + "AND id_user IN (SELECT id_user FROM user WHERE nickname IN (?, ?, ?))", ENTITY, OWNER, REQUESTER, BYSTANDER);
  }
}
