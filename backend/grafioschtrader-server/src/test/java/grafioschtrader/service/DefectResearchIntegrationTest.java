package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

import grafiosch.common.PropertyAlwaysUpdatable;
import grafiosch.common.PropertySelectiveUpdatableOrWhenNull;
import grafiosch.entities.Role;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafioschtrader.connector.securitysearch.IVenueQuoteProvider;
import grafioschtrader.connector.securitysearch.VenueQuoteResult;
import grafioschtrader.defect.DefectEventVerifier;
import grafioschtrader.defect.DefectField;
import grafioschtrader.defect.DefectResearchBlock;
import grafioschtrader.defect.DefectResearchDetail;
import grafioschtrader.defect.DefectResearchDetail.TakeOver;
import grafioschtrader.defect.DefectResearchService;
import grafioschtrader.defect.InstrumentDefectGroup;
import grafioschtrader.defect.SecurityEndService;
import grafioschtrader.defect.SecuritycurrencyDefectService;
import grafioschtrader.defect.TradingVenueService;
import grafioschtrader.dto.OtherListing;
import grafioschtrader.dto.RecordedSplit;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Tenant;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectResearchJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.research.ResearchTestDoubles;
import grafioschtrader.research.ResearchTestDoubles.FakeModels;
import grafioschtrader.research.ResearchTestDoubles.FakeSearch;
import grafioschtrader.research.SecurityActionSearchGate;
import grafioschtrader.research.WebResearchService;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.rest.SecuritycurrencyDefectResource;
import grafioschtrader.securityaction.research.ResearchStepVerifier;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.DefectResearchOutcome;
import grafioschtrader.types.DefectResearchTakeOver;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.SecurityActionHintReason;
import grafioschtrader.types.SecurityActionHintState;
import grafioschtrader.types.SecuritySearchStatus;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import tools.jackson.databind.ObjectMapper;

/**
 * Rights, start, storage and take-over of the research of a defect against {@code grafioschtrader_t}; only the web and
 * the model are replaced. The security {@code a} has out of date prices and is not held by anyone.
 */
@GTIntegrationTestContext
class DefectResearchIntegrationTest extends SecurityActionHintTestBase {

  private static final LocalDate TODAY = LocalDate.now(ZoneOffset.UTC);
  private static final LocalDate EVENT = TODAY.minusDays(60);
  private static final LocalDate LAST_PRICE = TODAY.minusDays(50);
  private static final String PAGE = "https://example.com/notice";
  /** A valid ISIN no instrument of the test data has. */
  private static final String FREE_ISIN = isin("CH998765490");
  private static final byte TASK = TaskTypeExtended.SECURITY_DEFECT_RESEARCH.getValue();
  private static final String UNCLEAR = "{\"result\":{\"events\":[],\"steps\":[],\"openPoints\":\"No date\","
      + "\"explanation\":\"Probably delisted\"}}";

  @Autowired
  private SecuritycurrencyDefectResource defects;
  @Autowired
  private SecuritycurrencyDefectService defectService;
  @Autowired
  private SecurityEndService securityEndService;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private SecuritysplitJpaRepository splits;
  @Autowired
  private SecurityActionJpaRepository actions;
  @Autowired
  private SecuritycurrencyDefectResearchJpaRepository results;
  @Autowired
  private SecurityActionChainService chain;
  @Autowired
  private DefectEventVerifier eventVerifier;
  @Autowired
  private ResearchStepVerifier stepVerifier;
  @Autowired
  private TaskDataChangeJpaRepository tasks;
  @Autowired
  private UserJpaRepository users;
  @Autowired
  private TenantJpaRepository tenants;
  @Autowired
  private SecurityActionSearchGate searchGate;
  @Autowired
  private ObjectMapper objectMapper;

  private User admin;
  private FakeSearch search;
  private List<IVenueQuoteProvider> providers = List.of();

  @BeforeEach
  void createCase() {
    Integer idUser = inTransaction(() -> {
      Tenant tenant = new Tenant("Defect research", "CHF", 0, TenantKindType.MAIN, false);
      em.persist(tenant);
      User user = new User("defect-research@test.local", "unused", "Defect research", "en", 0);
      user.setIdTenant(tenant.getId());
      em.persist(user);
      return user.getIdUser();
    });
    jdbc.update("INSERT INTO user_role (id_user, id_role) SELECT ?, id_role FROM role WHERE rolename = 'ROLE_ADMIN'",
        idUser);
    admin = inTransaction(() -> {
      User user = users.findById(idUser).orElseThrow();
      user.getRoles().size();
      return user;
    });
    loginAs(admin, Role.ROLE_ADMIN);
    makeStale(a);
  }

  private void makeStale(Security security) {
    jdbc.update(
        "UPDATE securitycurrency SET id_connector_history = 'gt.datafeed.yahoo', url_history_extend = 'TEST.SW' WHERE id_securitycurrency = ?",
        security.getId());
    jdbc.update("INSERT INTO historyquote (id_securitycurrency, date, close, create_type) VALUES (?, ?, 10, ?)",
        security.getId(), LAST_PRICE, HistoryquoteCreateType.CONNECTOR_CREATED.getValue());
  }

  @AfterEach
  void deleteCase() {
    jdbc.update("UPDATE security SET isin = ? WHERE id_securitycurrency = ?", a.getIsin(), a.getId());
    jdbc.update("DELETE FROM transaction WHERE id_securitycurrency = ?", a.getId());
    jdbc.update("DELETE FROM historyquote WHERE id_securitycurrency = ?", a.getId());
    jdbc.update("DELETE FROM securitysplit WHERE id_securitycurrency = ?", a.getId());
    // Security actions refer to the administrator who recorded them
    deleteTestData();
    jdbc.update("DELETE FROM task_data_change WHERE id_task = ? AND old_value_number = ?", TASK, admin.getIdUser());
    for (String table : List.of("ai_request_log", "user_entity_change_count", "user_role", "user")) {
      jdbc.update("DELETE FROM " + table + " WHERE id_user = ?", admin.getIdUser());
    }
    jdbc.update("DELETE FROM tenant WHERE id_tenant = ?", admin.getIdTenant());
  }

  private static void loginAs(User user, String role) {
    var authentication = new UsernamePasswordAuthenticationToken("defect research", "",
        List.of(new SimpleGrantedAuthority(role)));
    authentication.setDetails(user);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  // ---- doubles

  private DefectResearchService service(FakeModels models, String page, ObjectMapper mapper) {
    search = new FakeSearch(Map.of(a.getIsin(), List.of(PAGE)));
    var web = new WebResearchService(tasks, users, tenants, search, searchGate,
        ResearchTestDoubles.reader(Map.of(PAGE, page)), models);
    return new DefectResearchService(defectService, securityEndService,
        new TradingVenueService(defectService, providers, null, null), securities, splits, actions, hints, results,
        hintService, chain, web, eventVerifier, stepVerifier, mapper, transactionManager);
  }

  private DefectResearchService service(FakeModels models) {
    return service(models, delisting(), objectMapper);
  }

  private void run(String answer, String page) throws TaskBackgroundException {
    run(service(new FakeModels(List.of(_ -> answer)), page, objectMapper));
  }

  /** Runs like the background task, in which nobody is logged in. */
  private void run(DefectResearchService service) throws TaskBackgroundException {
    var context = SecurityContextHolder.getContext();
    SecurityContextHolder.clearContext();
    try {
      service.run(a.getId(), admin.getIdUser(), Duration.ofMinutes(20));
    } finally {
      SecurityContextHolder.setContext(context);
    }
  }

  private String delisting() {
    return "<p>" + a.getIsin() + "</p><p>" + EVENT + "</p><p>The shares are delisted, ratio 5:1</p><p>" + a.getIsin()
        + " becomes " + b.getIsin() + "</p>";
  }

  private static String delisted() {
    return """
        {"event":"DELISTED","date":"%s","dateKind":"LAST_TRADING_DAY","sources":[{"source":"S1","ids":[1,1],\
        "date":[2,2],"terms":[3,3]}]}""".formatted(EVENT);
  }

  private String isinChange() {
    return """
        {"event":"ISIN_CHANGE","date":"%s","isinOld":"%s","isinNew":"%s","oldUnits":5,"newUnits":1,\
        "sources":[{"source":"S1","ids":[4,4],"date":[2,2],"terms":[3,3]}]}""".formatted(EVENT, a.getIsin(),
        b.getIsin());
  }

  private static String result(String events, String steps) {
    return "{\"result\":{\"events\":[" + events + "],\"steps\":[" + steps + "],\"openPoints\":\"\"}}";
  }

  private DefectResearchDetail detail() {
    return defects.getResearch(a.getId()).getBody();
  }

  private InstrumentDefectGroup group(Security security) {
    return defects.getByIdSecuritycurrency(security.getId()).getBody();
  }

  // ---- rights and start

  @Test
  @DisplayName("Only an administrator starts, reads and discards a research and sees its state")
  void onlyAdministrators() throws TaskBackgroundException {
    run(result(delisted(), ""), delisting());
    assertThat(group(a).getResearchable()).isTrue();
    assertThat(group(a).getResearchBlock()).isNull();
    assertThat(group(a).getResearch().outcome()).isEqualTo(DefectResearchOutcome.EVENTS);
    assertThat(defects.getAll().getBody().groups).filteredOn(group -> a.getId().equals(group.idSecuritycurrency))
        .singleElement().satisfies(group -> {
          assertThat(group.getResearchable()).isTrue();
          assertThat(group.getResearch().outcome()).isEqualTo(DefectResearchOutcome.EVENTS);
        });

    User user = new User(1);
    user.setIdUser(1);
    user.setLocaleStr("en");
    user.setIdTenant(admin.getIdTenant());
    user.setRoles(List.of(new Role(Role.ROLE_USER)));
    loginAs(user, Role.ROLE_USER);
    Integer id = a.getId();
    assertThatThrownBy(() -> defects.getResearchOffer()).isInstanceOf(AccessDeniedException.class);
    assertThatThrownBy(() -> defects.startResearch(id)).isInstanceOf(AccessDeniedException.class);
    assertThatThrownBy(() -> defects.getResearch(id)).isInstanceOf(AccessDeniedException.class);
    assertThatThrownBy(() -> defects.discardResearch(id)).isInstanceOf(AccessDeniedException.class);
    assertThat(objectMapper.writeValueAsString(group(a))).doesNotContain("research");
  }

  @Test
  @DisplayName("Refused without a search: no defect, private, currency pair, an open hint and a recorded successor")
  void refused() {
    FakeModels models = new FakeModels(List.of(_ -> UNCLEAR));
    DefectResearchService service = service(models);
    // Without both price connectors the security would be defective
    jdbc.update("""
        UPDATE securitycurrency SET id_connector_history = 'gt.datafeed.yahoo', url_history_extend = 'TEST.SW',
        id_connector_intra = 'gt.datafeed.yahoo', url_intra_extend = 'TEST.SW' WHERE id_securitycurrency = ?""",
        b.getId());
    assertRefused(service, b.getId());

    Integer pair = jdbc.queryForObject("SELECT MIN(id_securitycurrency) FROM currencypair", Integer.class);
    assertRefused(service, pair);

    jdbc.update("UPDATE security SET id_tenant_private = ? WHERE id_securitycurrency = ?", admin.getIdTenant(),
        a.getId());
    assertRefused(service, a.getId());
    assertThat(group(a).getResearchable()).isFalse();
    assertThat(group(a).getResearchBlock()).isEqualTo(DefectResearchBlock.NOT_PUBLIC_ISIN);
    jdbc.update("UPDATE security SET id_tenant_private = NULL WHERE id_securitycurrency = ?", a.getId());

    hintService.reportReverseSplit(a.getId(), a.getIsin(), null, SecurityActionHintService.now());
    assertThat(group(a).getResearchBlock()).as("a reverse split does not explain missing prices").isNull();
    hintService.takeOverPeerSteps(a.getId(), List.of(new SecurityActionHintService.PeerAnswer("one.example",
        Set.of(a.getIsin()), List.of(isinChange(a, b, EVENT, 5, 1)))));
    assertRefused(service, a.getId());
    assertThat(group(a).getResearchable()).isFalse();
    assertThat(group(a).getResearchBlock()).isEqualTo(DefectResearchBlock.OPEN_HINT);
    hintService.decide(hintOf(a).getId(), hintOf(a).getRevision(), SecurityActionHintReason.WRONG_HINT);
    service.start(a.getId(), admin);

    record(a, b, EVENT, 5, 1);
    assertRefused(service, a.getId());
    assertThat(group(a).getResearchBlock()).isEqualTo(DefectResearchBlock.ACTION_RECORDED);
    assertThatThrownBy(() -> run(service)).isInstanceOf(TaskBackgroundException.class);
    assertThat(search.queries).isEmpty();
    assertThat(models.prompts).isEmpty();
  }

  private void assertRefused(DefectResearchService service, Integer id) {
    assertThatThrownBy(() -> service.start(id, admin)).isInstanceOf(DataViolationException.class);
  }

  @Test
  @DisplayName("Two parallel starts enqueue one run; a run without an administrator searches nothing")
  void startsOnce() throws Exception {
    DefectResearchService service = service(new FakeModels(List.of(_ -> UNCLEAR)));
    CountDownLatch ready = new CountDownLatch(2);
    try (var executor = Executors.newFixedThreadPool(2)) {
      List<Future<?>> starts = java.util.stream.Stream.of(1, 2).<Future<?>>map(_ -> executor.submit(() -> {
        ready.countDown();
        ready.await();
        service.start(a.getId(), admin);
        return null;
      })).toList();
      for (Future<?> start : starts) {
        start.get();
      }
    }
    assertThat(tasks.findByIdTaskIn(List.of(TASK))).filteredOn(task -> a.getId().equals(task.getIdEntity())).hasSize(1);
    assertThat(group(a).getResearch().state()).isNotNull();

    Integer id = a.getId();
    assertThatThrownBy(() -> defects.discardResearch(id)).isInstanceOfSatisfying(ResponseStatusException.class,
        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
    assertThatThrownBy(() -> service.run(id, null, Duration.ofMinutes(20))).isInstanceOfSatisfying(
        TaskBackgroundException.class,
        e -> assertThat(e.getErrorMessagesKey()).isEqualTo("gt.security.action.research.aborted"));
    assertThat(search.queries).isEmpty();
  }

  // ---- storage

  @Test
  @DisplayName("A change of ISIN, exchange or URL extension during the run stores nothing")
  void changedDuringTheRun() {
    for (String change : List.of("UPDATE security SET isin = '" + FREE_ISIN + "' WHERE id_securitycurrency = ?", """
        UPDATE security SET id_stockexchange = (SELECT MAX(id_stockexchange) FROM stockexchange)
        WHERE id_securitycurrency = ?""",
        "UPDATE securitycurrency SET url_history_extend = 'OTHER' WHERE id_securitycurrency = ?")) {
      FakeModels models = new FakeModels(List.of(_ -> {
        jdbc.update(change, a.getId());
        return result(delisted(), isinChange());
      }));
      assertThatThrownBy(() -> run(service(models))).as(change).isInstanceOfSatisfying(TaskBackgroundException.class,
          e -> assertThat(e.getErrorMessagesKey()).isEqualTo("gt.defect.research.changed"));
      assertThat(results.findByIdSecuritycurrency(a.getId())).isEmpty();
      assertThat(hintOf(a)).isNull();
      jdbc.update("UPDATE security SET isin = ? WHERE id_securitycurrency = ?", a.getIsin(), a.getId());
    }
  }

  @Test
  @DisplayName("Hint and result are stored together or not at all")
  void bothOrNeither() throws TaskBackgroundException {
    ObjectMapper failing = new ObjectMapper() {
      private static final long serialVersionUID = 1L;

      @Override
      public String writeValueAsString(Object value) {
        assertThat(hints.existsByIdSecuritycurrency(a.getId())).as("the hint is written before").isTrue();
        throw new IllegalStateException("cannot be written");
      }
    };
    String answer = result(delisted(), isinChange());
    assertThatThrownBy(() -> run(service(new FakeModels(List.of(_ -> answer)), delisting(), failing)))
        .hasMessageContaining("cannot be written");
    assertThat(hintOf(a)).isNull();
    assertThat(results.findByIdSecuritycurrency(a.getId())).isEmpty();

    run(answer, delisting());
    assertThat(hintOf(a)).satisfies(hint -> {
      assertThat(hint.getState()).isEqualTo(SecurityActionHintState.READY);
      assertThat(hint.getSources() & SecurityActionHint.SOURCE_RESEARCH).isNotZero();
    });
    assertThat(detail().finding().outcome()).isEqualTo(DefectResearchOutcome.ACTIONS);
    assertThat(detail().finding().events()).hasSize(1);
    assertThat(detail().takeOvers()).as("the action settles the end").containsExactly(NONE);
    assertThat(group(a).getResearchable()).isFalse();
    assertThat(group(a).getResearchBlock()).isEqualTo(DefectResearchBlock.OPEN_HINT);
  }

  private static final TakeOver NONE = new TakeOver(null, null, false, null, null);

  @Test
  @DisplayName("Steps of a dismissed hint that are already known do not open it again")
  void dismissedHint() throws TaskBackgroundException {
    run(result("", isinChange()), delisting());
    hintService.decide(hintOf(a).getId(), hintOf(a).getRevision(), SecurityActionHintReason.WRONG_HINT);
    run(result("", isinChange()), delisting());
    assertThat(hintOf(a).getState()).isEqualTo(SecurityActionHintState.DISMISSED);
    assertThat(detail().finding().outcome()).isEqualTo(DefectResearchOutcome.ACTIONS);
    assertThat(detail().unclear().outcome()).isEqualTo(DefectResearchOutcome.UNCLEAR);
  }

  @Test
  @DisplayName("An unclear and a failed research keep the earlier finding; discarding keeps the defects")
  void keepsFinding() throws TaskBackgroundException {
    run(result(delisted(), ""), delisting());
    DefectResearchDetail first = detail();
    run(UNCLEAR, "<p>nothing</p>");
    assertThat(detail().finding()).isEqualTo(first.finding());
    assertThat(detail().unclear().openPoints()).isEqualTo("No date");
    assertThat(detail().unclear().explanation()).isEqualTo("Probably delisted");
    assertThat(first.finding().explanation()).isNull();
    assertThatThrownBy(() -> run("no answer", "<p>nothing</p>")).isInstanceOf(TaskBackgroundException.class);
    assertThat(detail().finding()).isEqualTo(first.finding());
    assertThat(group(a).getResearch().outcome()).isEqualTo(DefectResearchOutcome.EVENTS);

    jdbc.update("""
        INSERT INTO securitycurrency_defect (id_securitycurrency, field, detected_time)
        VALUES (?, 'product_link', UTC_TIMESTAMP())""", a.getId());
    defects.discardResearch(a.getId());
    assertThat(defects.getResearch(a.getId()).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM securitycurrency_defect WHERE id_securitycurrency = ?",
        Integer.class, a.getId())).isEqualTo(1);
  }

  @Test
  @DisplayName("Another ISIN at a data provider is stored with the recorded reverse split, also without any finding")
  void otherListing() throws TaskBackgroundException {
    OtherListing listing = new OtherListing("onvista", b.getIsin(), "NEW", "New name", "https://www.onvista.de/x");
    providers = List.of(new IVenueQuoteProvider() {
      @Override
      public String getProviderId() {
        return listing.provider();
      }

      @Override
      public VenueQuoteResult venueQuotes(String isin, String preferredMic) {
        return new VenueQuoteResult(getProviderId(), SecuritySearchStatus.NO_MATCH, List.of(), listing);
      }
    });
    LocalDate date = TODAY.minusDays(200);
    saveSplit(date.minusYears(1), 1, 4);
    saveSplit(date, 10, 1);

    FakeModels models = new FakeModels(List.of(_ -> UNCLEAR));
    run(service(models, "<p>nothing</p>", objectMapper));
    assertThat(models.prompts.getFirst()).contains(date + ": 10 old units to 1 new", "ISIN " + b.getIsin());
    assertThat(detail().unclear().outcome()).isEqualTo(DefectResearchOutcome.UNCLEAR);
    assertThat(detail().unclear().otherListing()).isEqualTo(listing);
    assertThat(detail().unclear().reverseSplit()).isEqualTo(new RecordedSplit(date, 10, 1));
    assertThat(group(a).getResearchable()).as("the statement of a provider opens no hint").isTrue();
  }

  private void saveSplit(LocalDate date, int oldUnits, int newUnits) {
    Securitysplit split = new Securitysplit(a.getId(), date, oldUnits, newUnits, CreateType.CONNECTOR_CREATED);
    split.setCreateModifyTime(LocalDateTime.now());
    splits.save(split);
  }

  // ---- take-over and save

  @Test
  @DisplayName("A security nobody needs gets an end after its last price, a held one becomes one without prices")
  void takeOver() throws TaskBackgroundException {
    run(result(delisted(), ""), delisting());
    assertThat(detail().takeOvers())
        .containsExactly(new TakeOver(DefectResearchTakeOver.ACTIVE_TO_DATE, LAST_PRICE, true, null, null));

    book(TransactionType.ACCUMULATE, LAST_PRICE.minusDays(20));
    assertThat(detail().takeOvers()).containsExactly(
        new TakeOver(DefectResearchTakeOver.NO_PRICE_DATA, null, false, EVENT.plusDays(1), LAST_PRICE.plusDays(1)));

    LocalDate sold = LAST_PRICE.plusDays(5);
    book(TransactionType.REDUCE, sold);
    assertThat(detail().takeOvers()).extracting(TakeOver::activeToDate).containsExactly(sold);
  }

  private void book(TransactionType type, LocalDate date) {
    jdbc.update("""
        INSERT INTO transaction (id_cash_account, id_security_account, id_securitycurrency, id_tenant, units,
          transaction_time, tt_date, quotation, transaction_type, cashaccount_amount)
        SELECT id_cash_account, id_security_account, ?, id_tenant, 10, ?, ?, 10, ?, 0 FROM transaction
        WHERE id_security_account IS NOT NULL ORDER BY id_transaction LIMIT 1""", a.getId(), date.atTime(10, 0), date,
        type.getValue());
  }

  @Test
  @DisplayName("Saving an end in the past, another connector or another ISIN deletes the result")
  void deletedAfterSave() throws Exception {
    run(result(delisted(), ""), delisting());
    resolveAfterSave(Set.of());
    assertThat(results.findByIdSecuritycurrency(a.getId())).as("nothing relevant changed").isPresent();
    resolveAfterSave(Set.of(DefectField.ID_CONNECTOR_INTRA));
    assertThat(results.findByIdSecuritycurrency(a.getId())).as("intraday prices").isPresent();
    resolveAfterSave(Set.of(DefectField.ID_CONNECTOR_HISTORY));
    assertThat(results.findByIdSecuritycurrency(a.getId())).isEmpty();

    run(result(delisted(), ""), delisting());
    jdbc.update("UPDATE security SET isin = '" + FREE_ISIN + "' WHERE id_securitycurrency = ?", a.getId());
    resolveAfterSave(Set.of());
    assertThat(results.findByIdSecuritycurrency(a.getId())).isEmpty();
    jdbc.update("UPDATE security SET isin = ? WHERE id_securitycurrency = ?", a.getIsin(), a.getId());

    run(result(delisted(), ""), delisting());
    Security edited = inTransaction(() -> securities.findById(a.getId()).orElseThrow());
    edited.setActiveToDate(LAST_PRICE);
    securities.saveOnlyAttributes(edited, securities.findById(a.getId()).orElseThrow(),
        Set.of(PropertySelectiveUpdatableOrWhenNull.class, PropertyAlwaysUpdatable.class));
    assertThat(results.findByIdSecuritycurrency(a.getId())).isEmpty();
  }

  private void resolveAfterSave(Set<DefectField> changedConnectors) {
    inTransaction(() -> {
      defectService.resolveAfterSave(em.find(Security.class, a.getId()), changedConnectors);
      return null;
    });
  }
}
