package grafioschtrader.service;

import static grafioschtrader.research.ResearchTestDoubles.line;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.LimitEntityTransactionException;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.repository.ConnectorApiKeyJpaRepository;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafiosch.types.ProgressStateType;
import grafioschtrader.connector.instrument.IsinRedirectException;
import grafioschtrader.dto.SecurityActionHintDtos.HintDetail;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchOffer;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchRun;
import grafioschtrader.dto.SecurityActionHintDtos.ResearchRunState;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.entities.Tenant;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.TenantAIProviderJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.research.ResearchTestDoubles;
import grafioschtrader.research.ResearchTestDoubles.FakeModels;
import grafioschtrader.research.ResearchTestDoubles.FakeSearch;
import grafioschtrader.research.SecurityActionSearchGate;
import grafioschtrader.research.WebResearchService;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.securityaction.research.ResearchStepVerifier;
import grafioschtrader.securityaction.research.SecurityActionResearchService;
import grafioschtrader.service.SecurityActionHintService.PeerAnswer;
import grafioschtrader.types.AIKeySource;
import grafioschtrader.types.AIRequestPurpose;
import grafioschtrader.types.SecurityActionHintReason;
import grafioschtrader.types.SecurityActionHintState;
import grafioschtrader.types.SecurityActionQuestion;
import grafioschtrader.types.SecurityActionResearchOutcome;
import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.udffill.ai.AIChatModelProvider;
import grafioschtrader.udffill.ai.AIRequestGate;

/** Start, storage and state of a research in the database; only the web and the model are replaced. */
@GTIntegrationTestContext
class SecurityActionResearchIntegrationTest extends SecurityActionHintTestBase {

  private static final Duration TIME = Duration.ofMinutes(20);
  private static final String PAGE = "https://example.com/notice";
  private static final byte TASK = TaskTypeExtended.SECURITY_ACTION_RESEARCH.getValue();

  @Autowired
  private SecurityActionChainService chain;
  @Autowired
  private SecurityJpaRepository securities;
  @Autowired
  private TaskDataChangeJpaRepository tasks;
  @Autowired
  private UserJpaRepository users;
  @Autowired
  private TenantJpaRepository tenants;
  @Autowired
  private SecurityActionSearchGate searchGate;
  @Autowired
  private ResearchStepVerifier verifier;
  @Autowired
  private SecurityActionStepCheck stepCheck;
  @Autowired
  private ConnectorApiKeyJpaRepository keys;
  @Autowired
  private TenantAIProviderJpaRepository tenantProviders;
  @Autowired
  private GlobalparametersService globalparametersService;
  @Autowired
  private AIRequestGate aiRequestGate;
  @Autowired
  private AIChatModelProvider realModels;
  @Autowired
  private SecurityActionResearchService realService;

  private User admin;
  private Integer idHint;

  @BeforeEach
  void createCase() {
    admin = inTransaction(() -> {
      Tenant tenant = new Tenant("Security action research", "CHF", 0, TenantKindType.MAIN, false);
      em.persist(tenant);
      User user = new User("security-action-research@test.local", "unused", "Security action research", "en", 0);
      user.setIdTenant(tenant.getId());
      em.persist(user);
      return user;
    });
    jdbc.update("INSERT INTO user_role (id_user, id_role) SELECT ?, id_role FROM role WHERE rolename = 'ROLE_ADMIN'",
        admin.getIdUser());
    report(c);
    idHint = hintOf(a).getId();
  }

  @AfterEach
  void deleteCase() {
    jdbc.update("DELETE FROM task_data_change WHERE id_task = ? AND id_entity = ?", TASK, idHint);
    for (String table : List.of("ai_request_log", "user_entity_change_count", "user_role", "user")) {
      jdbc.update("DELETE FROM " + table + " WHERE id_user = ?", admin.getIdUser());
    }
    jdbc.update("DELETE FROM tenant WHERE id_tenant = ?", admin.getIdTenant());
  }

  private void report(Security target) {
    hintService.reportRedirect(a, new IsinRedirectException("moved", a.getIsin(), target.getIsin(), 301), (byte) 1,
        SecurityActionHintService.now());
  }

  // ---- doubles

  private String page(Security old, Security successor, String date, String ratio) {
    return "<table><tr><td>" + old.getIsin() + "</td><td>" + successor.getIsin() + "</td></tr></table><p>Effective "
        + date + "</p><p>Ratio " + ratio + "</p>";
  }

  private static String answer(Security old, Security successor, LocalDate date, int from, int to) {
    return """
        {"result":{"outcome":"ACTIONS","steps":[{"event":"ISIN_CHANGE","date":"%s","isinOld":"%s","isinNew":"%s",\
        "oldUnits":%d,"newUnits":%d,"sources":[{"source":"S1","ids":[1,1],"date":[2,2],"terms":[3,3]}]}]}}"""
        .formatted(date, old.getIsin(), successor.getIsin(), from, to);
  }

  private static final String UNCLEAR = "{\"result\":{\"outcome\":\"UNCLEAR\",\"steps\":[],\"openPoints\":\"No date\"}}";

  private SecurityActionResearchService service(AIChatModelProvider models, FakeSearch search, String page) {
    return new SecurityActionResearchService(hints, securities, hintService, chain, new WebResearchService(tasks, users,
        tenants, search, searchGate, ResearchTestDoubles.reader(Map.of(PAGE, page)), models), verifier, stepCheck,
        transactionManager);
  }

  private SecurityActionResearchService service(AIChatModelProvider models, String page) {
    return service(models, new FakeSearch(Map.of(a.getIsin(), List.of(PAGE))), page);
  }

  private void run(String page, String answer) throws TaskBackgroundException {
    service(new FakeModels(List.of(_ -> answer)), page).run(idHint, admin.getIdUser(), TIME);
  }

  private HintDetail detail() {
    return resource.getHint(idHint);
  }

  private void peerStates(SecurityActionStep step) {
    hintService.takeOverPeerSteps(a.getId(),
        List.of(new PeerAnswer("one.example", Set.of(a.getIsin()), List.of(step))));
  }

  // ---- storage

  @Test
  @DisplayName("A further research replaces the steps of the first one and leaves those of the peers; it can be discarded")
  void replacesAndDiscards() throws TaskBackgroundException {
    peerStates(isinChange(a, d, STEP_1, 1, 1));
    run(page(a, b, "2024-11-07", "5:1"), answer(a, b, STEP_2, 5, 1));
    assertThat(targets()).containsExactly(d.getIsin(), b.getIsin());
    Integer revision = detail().hint().revision();

    run(page(a, c, "2024-11-07", "10:1"), answer(a, c, STEP_2, 10, 1));
    assertThat(targets()).containsExactly(d.getIsin(), c.getIsin());
    assertThat(detail().hint().revision()).isGreaterThan(revision);
    assertThat(detail().research().outcome()).isEqualTo(SecurityActionResearchOutcome.ACTIONS);
    assertThat(resource.getHints(null, a.getId(), 0, 10).hints().getFirst().researchOutcome())
        .isEqualTo(SecurityActionResearchOutcome.ACTIONS);

    run("<p>nothing</p>", UNCLEAR);
    assertThat(targets()).as("an unclear research keeps the earlier sources").containsExactly(d.getIsin(), c.getIsin());
    assertThat(detail().research().openPoints()).isEqualTo("No date");

    Integer latest = detail().hint().revision();
    assertThatThrownBy(() -> resource.discardResearch(idHint, latest - 1)).isInstanceOf(ResponseStatusException.class);
    HintDetail discarded = resource.discardResearch(idHint, latest);
    assertThat(discarded.steps()).extracting(view -> view.step().isinNew()).containsExactly(d.getIsin());
    assertThat(discarded.research()).isNull();
  }

  private List<String> targets() {
    return detail().steps().stream().map(view -> view.step().isinNew()).toList();
  }

  @Test
  @DisplayName("Peer and source state the same step once; a new answer of the peer does not remove the proved one")
  void combinesWithPeers() throws TaskBackgroundException {
    peerStates(isinChange(a, c, STEP_2, 5, 1));
    run(page(a, c, "2024-11-07", "5:1"), answer(a, c, STEP_2, 5, 1));
    assertThat(detail().steps()).singleElement().satisfies(view -> {
      assertThat(view.step().origins()).containsExactly("one.example");
      assertThat(view.step().evidence()).hasSize(1);
    });
    assertThat(detail().hint().state()).isEqualTo(SecurityActionHintState.READY);
    hintService.takeOverPeerSteps(a.getId(), List.of(new PeerAnswer("one.example", Set.of(a.getIsin()), List.of())));
    assertThat(detail().steps()).singleElement().satisfies(view -> {
      assertThat(view.step().origins()).isEmpty();
      assertThat(view.step().evidence()).hasSize(1);
    });
  }

  @Test
  @DisplayName("A proved step that cannot be reached is a gap; a peer that adds the step before it closes the gap")
  void gap() throws TaskBackgroundException {
    run(page(b, c, "2026-11-19", "2:1"), answer(b, c, STEP_3, 2, 1));
    assertThat(detail().questions()).contains(SecurityActionQuestion.GAP);
    peerStates(isinChange(a, b, STEP_2, 5, 1));
    assertThat(targets()).containsExactly(b.getIsin(), c.getIsin());
    assertThat(detail().questions()).doesNotContain(SecurityActionQuestion.GAP);
    assertThat(detail().hint().state()).isEqualTo(SecurityActionHintState.READY);
  }

  @Test
  @DisplayName("A merger with cash and a ratio but without a known successor is not offered as a takeover in cash")
  void mixedMergerWithoutSuccessor() {
    peerStates(step(SecurityActionStepEvent.MERGER, STEP_2, a, null, null, 1, 2, 3.5));
    assertThat(detail().hint().state()).isEqualTo(SecurityActionHintState.NEEDS_INPUT);
    assertThat(detail().questions()).contains(SecurityActionQuestion.TERM_MISSING);
  }

  // ---- changes during a run

  @Test
  @DisplayName("A dismissal and a new target end a run without a result; steps a peer adds meanwhile are kept")
  void changesDuringARun() throws TaskBackgroundException {
    String page = page(a, b, "2024-11-07", "5:1");
    peerStates(isinChange(a, d, STEP_1, 1, 1));
    service(during(() -> peerStates(isinChange(a, d, STEP_1, 2, 1)), a, b), page).run(idHint, admin.getIdUser(), TIME);
    assertThat(detail().steps()).extracting(view -> view.step().isinNew() + view.step().fromFactor())
        .containsExactly(d.getIsin() + 2, b.getIsin() + 5);

    assertChanged(during(() -> report(d), a, c), page);
    assertThat(targets()).containsExactly(d.getIsin(), b.getIsin());

    FakeModels asking = new FakeModels(List.of(_ -> {
      hintService.decide(idHint, detail().hint().revision(), SecurityActionHintReason.WRONG_HINT);
      return "{\"request\":{\"search\":{\"identifiers\":[\"" + a.getIsin() + "\"],\"event\":\"SPLIT\"}}}";
    }));
    FakeSearch search = new FakeSearch(Map.of());
    assertThatThrownBy(() -> service(asking, search, page).run(idHint, admin.getIdUser(), TIME)).isInstanceOfSatisfying(
        TaskBackgroundException.class,
        e -> assertThat(e.getErrorMessagesKey()).isEqualTo("gt.security.action.research.changed"));
    assertThat(search.queries).as("no paid call after the dismissal").hasSize(1);
    assertThat(asking.prompts).hasSize(1);
  }

  private FakeModels during(Runnable change, Security old, Security successor) {
    return new FakeModels(List.of(prompt -> {
      change.run();
      assertThat(line(prompt, "S1", "Effective")).isEqualTo(2);
      return answer(old, successor, STEP_2, 5, 1);
    }));
  }

  private void assertChanged(FakeModels models, String page) {
    assertThatThrownBy(() -> service(models, page).run(idHint, admin.getIdUser(), TIME)).isInstanceOfSatisfying(
        TaskBackgroundException.class,
        e -> assertThat(e.getErrorMessagesKey()).isEqualTo("gt.security.action.research.changed"));
  }

  // ---- start and state

  @Test
  @DisplayName("Two parallel starts enqueue one run; an outdated or settled case is refused")
  void startsOnce() throws Exception {
    SecurityActionResearchService service = service(new FakeModels(List.of(_ -> UNCLEAR)), "");
    Integer revision = detail().hint().revision();
    inParallel(2, () -> {
      service.start(idHint, revision, admin);
      return true;
    });
    assertThat(researchTasks()).singleElement()
        .satisfies(task -> assertThat(task.getOldValueNumber().intValue()).isEqualTo(admin.getIdUser()));

    assertConflict(() -> service.start(idHint, revision - 1, admin));
    hintService.decide(idHint, revision, SecurityActionHintReason.WRONG_HINT);
    assertConflict(() -> service.start(idHint, hintOf(a).getRevision(), admin));
  }

  private static void assertConflict(org.assertj.core.api.ThrowableAssert.ThrowingCallable start) {
    assertThatThrownBy(start).isInstanceOfSatisfying(ResponseStatusException.class,
        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT));
  }

  private List<TaskDataChange> researchTasks() {
    return tasks.findByIdTaskIn(List.of(TASK)).stream().filter(task -> idHint.equals(task.getIdEntity())).toList();
  }

  @Test
  @DisplayName("A run the restart of the server has ended shows as failed, and a new one can be started")
  void restartDuringARun() {
    saveTask(ProgressStateType.PROG_RUNNING, null);
    assertThat(detail().hint().research()).isEqualTo(new ResearchRun(ResearchRunState.RUNNING, null));
    TaskDataChange stopped = researchTasks().getFirst();
    stopped.setProgressStateType(ProgressStateType.PROG_ZOMBIE_CLEANED);
    tasks.save(stopped);
    assertThat(detail().hint().research())
        .isEqualTo(new ResearchRun(ResearchRunState.FAILED, "gt.security.action.research.aborted"));

    service(new FakeModels(List.of(_ -> UNCLEAR)), "").start(idHint, detail().hint().revision(), admin);
    assertThat(researchTasks()).hasSize(2);
    // The latest task counts, and a finished one leaves its outcome to the proposal
    saveTask(ProgressStateType.PROG_FAILED, "gt.security.action.research.budget");
    assertThat(resource.getHints(null, a.getId(), 0, 10).hints().getFirst().research().messageKey())
        .isEqualTo("gt.security.action.research.budget");
    saveTask(ProgressStateType.PROG_PROCESSED, null);
    assertThat(detail().hint().research()).isNull();
  }

  private void saveTask(ProgressStateType state, String message) {
    TaskDataChange task = new TaskDataChange(TaskTypeExtended.SECURITY_ACTION_RESEARCH,
        grafiosch.types.TaskDataExecPriority.PRIO_NORMAL, java.time.LocalDateTime.now().plusYears(1), idHint,
        SecurityActionHint.class.getSimpleName());
    task.setProgressStateType(state);
    task.setFailedMessageCode(message);
    tasks.save(task);
  }

  @Test
  @DisplayName("Without a provider of the own tenant or a key of the search service no research starts")
  void notPossible() {
    ResearchOffer withoutProvider = service(realModels, "").offer(admin);
    assertThat(withoutProvider.possible()).isFalse();
    assertThat(withoutProvider.reasonKey()).isEqualTo("gt.security.action.research.no.provider");
    FakeSearch noKey = new FakeSearch(Map.of()) {
      @Override
      public boolean isConfigured() {
        return false;
      }
    };
    assertThat(service(new FakeModels(List.of()), noKey, "").offer(admin).reasonKey())
        .isEqualTo("gt.security.action.research.no.search.key");
    assertThatThrownBy(() -> realService.start(idHint, detail().hint().revision(), admin))
        .isInstanceOf(DataViolationException.class);
    ResearchOffer offer = service(new FakeModels(List.of()), "").offer(admin);
    assertThat(offer.possible()).isTrue();
    assertThat(offer.payingTenant()).isEqualTo("Security action research");
  }

  // ---- budgets

  @Test
  @DisplayName("Parallel searches do not exceed the daily budget")
  void searchBudget() throws Exception {
    Integer limit = jdbc.queryForObject(
        "SELECT MIN(limit_value) FROM entity_limit WHERE entity_name = 'SecurityActionSearch'", Integer.class);
    jdbc.update("""
        INSERT INTO user_entity_change_count (id_user, date, entity_name, count_insert, count_update, count_delete)
        VALUES (?, ?, 'SecurityActionSearch', ?, 0, 0)""", admin.getIdUser(), LocalDate.now(), limit - 1);
    List<Boolean> granted = inParallel(4, () -> {
      try {
        searchGate.reserve(admin);
        return true;
      } catch (LimitEntityTransactionException _) {
        return false;
      }
    });
    assertThat(granted).containsOnlyOnce(true);
    assertThatThrownBy(() -> run("", UNCLEAR)).isInstanceOfSatisfying(TaskBackgroundException.class,
        e -> assertThat(e.getErrorMessagesKey()).isEqualTo("gt.security.action.research.budget"));
  }

  @Test
  @DisplayName("When the first provider fails and the second answers, every call has one reservation")
  void reservationsMatchCalls() throws TaskBackgroundException {
    List<String> calls = new ArrayList<>();
    AIChatModelProvider models = new AIChatModelProvider(keys, globalparametersService, aiRequestGate, tenantProviders,
        "http://localhost:11434") {
      @Override
      public List<AIProviderChoice> getProviders(User user, AIRequestPurpose purpose) {
        return List.of(new AIProviderChoice("ollama", "first", AIKeySource.TENANT, 0, 987_651, null, 4000),
            new AIProviderChoice("ollama", "second", AIKeySource.TENANT, 0, 987_652, null, 4000));
      }

      @Override
      protected ChatModel getChatModel(AIProviderChoice choice) {
        return new ChatModel() {
          @Override
          public ChatResponse call(Prompt prompt) {
            calls.add(choice.model());
            if (choice.model().equals("first")) {
              throw new IllegalStateException("not reachable");
            }
            return new ChatResponse(List.of(new Generation(new AssistantMessage(calls.size() < 6
                ? "{\"request\":{\"search\":{\"identifiers\":[\"" + a.getIsin() + "\"],\"event\":\"SPLIT\"}}}"
                : UNCLEAR))));
          }
        };
      }
    };
    SecurityActionResearchService service = service(models, "");
    service.run(idHint, admin.getIdUser(), TIME);
    assertThat(calls).hasSize(6).hasSizeLessThanOrEqualTo(service.offer(admin).maxModelCalls());
    assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ai_request_log WHERE id_user = ? AND purpose = 4",
        Integer.class, admin.getIdUser())).isEqualTo(6);
    assertThat(detail().research().model()).contains("second");
  }

  @Test
  @DisplayName("A user who is no administrator any more pays nothing")
  void formerAdministrator() {
    jdbc.update("DELETE FROM user_role WHERE id_user = ?", admin.getIdUser());
    FakeSearch search = new FakeSearch(Map.of());
    assertThatThrownBy(
        () -> service(new FakeModels(List.of(_ -> UNCLEAR)), search, "").run(idHint, admin.getIdUser(), TIME))
            .isInstanceOf(TaskBackgroundException.class);
    assertThat(search.queries).isEmpty();
  }

  private static <T> List<T> inParallel(int count, Callable<T> work) throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    List<Future<T>> futures = new ArrayList<>();
    try (var executor = Executors.newFixedThreadPool(count)) {
      for (int i = 0; i < count; i++) {
        futures.add(executor.submit(() -> {
          start.await();
          return work.call();
        }));
      }
      start.countDown();
    }
    List<T> results = new ArrayList<>();
    for (Future<T> future : futures) {
      results.add(future.get());
    }
    return results;
  }
}
