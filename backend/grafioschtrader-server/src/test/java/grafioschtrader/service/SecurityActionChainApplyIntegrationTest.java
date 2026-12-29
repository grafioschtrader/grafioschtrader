package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.apache.commons.validator.routines.checkdigit.ISINCheckDigit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.dto.IsinChangeApplyRequestDto;
import grafioschtrader.dto.PendingSecurityActionChainDto;
import grafioschtrader.dto.PendingSecurityActionChainDto.Obstacle;
import grafioschtrader.dto.SecurityActionHintDtos.HintResolution;
import grafioschtrader.dto.SecurityActionHintDtos.ResolutionActor;
import grafioschtrader.dto.SecurityActionProposal;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.dto.SpinOffApplyRequestDto;
import grafioschtrader.dto.SpinOffDecisionDto;
import grafioschtrader.dto.SpinOffPreviewDto;
import grafioschtrader.dto.SpinOffPreviewDto.Decision;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.repository.HoldCashaccountBalanceJpaRepository;
import grafioschtrader.repository.HoldSecurityaccountSecurityJpaRepository;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.rest.SecurityActionResource;
import grafioschtrader.task.exec.RebuildHolingAllTenantOrSingleTask;
import grafioschtrader.tax.germany.GermanTaxReportService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.SecurityActionHintState;
import grafioschtrader.types.SecurityActionQuestion;
import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.SpinOffHistoryBasis;
import grafioschtrader.types.SpinOffHistoryBasisOrigin;
import grafioschtrader.types.SpinOffTaxTreatmentDe;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import tools.jackson.databind.ObjectMapper;

/**
 * The events of General Electric with invented bookings, each scenario inside a rollback-only test transaction: an ISIN
 * change with a reverse split 8 to 1 on 2021-08-02, then two spin-offs of the new security, 3 to 1 on 2023-01-04 and 4
 * to 1 on 2024-04-02. 96 old shares become 12, and deliver 4 shares of the first and 3 of the second target.
 */
@GTIntegrationTestContext
@Transactional
class SecurityActionChainApplyIntegrationTest {
  private static final LocalDate REVERSE_SPLIT = LocalDate.of(2021, 8, 2);
  private static final LocalDate FIRST_SPIN_OFF = LocalDate.of(2023, 1, 4);
  private static final LocalDate SECOND_SPIN_OFF = LocalDate.of(2024, 4, 2);

  @Autowired
  private EntityManager em;
  @Autowired
  private SecurityActionResource resource;
  @Autowired
  private TransactionJpaRepository transactions;
  @Autowired
  private TaskDataChangeJpaRepository tasks;
  @Autowired
  private RebuildHolingAllTenantOrSingleTask rebuild;
  @Autowired
  private HoldCashaccountBalanceJpaRepository balance;
  @Autowired
  private HoldSecurityaccountSecurityJpaRepository holdings;
  @Autowired
  private GermanTaxReportService germanTax;
  @Autowired
  private ObjectMapper mapper;

  private User admin;
  private Security old;
  private Security current;
  private Security health;
  private Security energy;

  @BeforeEach
  void fixtures() throws Exception {
    admin = new User(1);
    admin.setIdUser(0);
    admin.setLocaleStr("en");
    var authentication = new UsernamePasswordAuthenticationToken("chain admin", "",
        List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
    authentication.setDetails(admin);
    SecurityContextHolder.getContext().setAuthentication(authentication);
    old = equity("Conglomerate old", "CH998765600");
    current = equity("Conglomerate", "CH998765601");
    health = equity("Health", "CH998765602");
    energy = equity("Energy", "CH998765603");
    quote(old, REVERSE_SPLIT, 13);
    quote(current, FIRST_SPIN_OFF, 60);
    quote(health, FIRST_SPIN_OFF, 57);
    quote(current, SECOND_SPIN_OFF, 140);
    quote(energy, SECOND_SPIN_OFF, 132);
  }

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Three steps one after the other: 96 old shares become 12, 4 and 3, with one rebuild of the holdings")
  void appliesTheWholeChain() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Chain");
    booking(account, old, TransactionType.ACCUMULATE, 96, 10, REVERSE_SPLIT.minusYears(1));
    SecurityAction change = isinChange(old, current, REVERSE_SPLIT, 8, 1);
    SecurityAction first = spinOff(health, FIRST_SPIN_OFF, 3);
    SecurityAction second = spinOff(energy, SECOND_SPIN_OFF, 4);

    assertThat(resource.getPendingChains()).singleElement()
        .satisfies(chain -> assertThat(chain.steps()).extracting(PendingSecurityActionChainDto.Step::idSecurityAction)
            .containsExactly(change.getId(), first.getId(), second.getId()));
    applyIsinChange(change);
    assertThat(pendingSteps()).containsExactly(first.getId(), second.getId());
    assertThat(resource.getPendingChains().getFirst().steps().getFirst().obstacle())
        .as("the second spin-off has no price basis yet").isEqualTo(Obstacle.SECURITY_ACTION_OBSTACLE_HISTORY_BASIS);
    determineHistory(second);
    assertThat(resource.getPendingChains().getFirst().steps()).allMatch(step -> step.obstacle() == null);

    applySpinOff(first, Map.of(account, Decision.BOOK));
    applySpinOff(second, Map.of(account, Decision.BOOK));
    assertThat(resource.getPendingChains()).isEmpty();
    assertThat(rebuildTasks(tenant)).as("three steps, one rebuild").isEqualTo(1);
    rebuildHoldings(tenant);
    assertThat(openHoldings(tenant)).isEqualTo(Map.of("Conglomerate", 12.0, "Health", 4.0, "Energy", 3.0));
    assertThat(balance.countConsistencyDefects(1e-6)).noneMatch(d -> d.getIdTenant().equals(tenant.getId()));
    assertThat(holdings.countConsistencyDefects(1e-6)).noneMatch(d -> d.getIdTenant().equals(tenant.getId()));

    for (SecurityAction action : List.of(second, first, change)) {
      resource.reverseSecurityAction(action.getId());
    }
    assertThat(pendingSteps()).containsExactly(change.getId(), first.getId(), second.getId());
    assertThat(transactionsOf(tenant)).singleElement().satisfies(t -> assertThat(t.getUnits()).isEqualTo(96));
  }

  @Test
  @DisplayName("A rebuild that already runs does not count, because it may have missed the step")
  void aRunningRebuildIsNotPostponed() throws Exception {
    Tenant tenant = testTenant();
    booking(account(tenant, "Running"), old, TransactionType.ACCUMULATE, 96, 10, REVERSE_SPLIT.minusYears(1));
    TaskDataChange running = new TaskDataChange(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT,
        TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(), tenant.getId(), Tenant.class.getSimpleName());
    running.setProgressStateType(ProgressStateType.PROG_RUNNING);
    tasks.save(running);
    applyIsinChange(isinChange(old, current, REVERSE_SPLIT, 8, 1));
    assertThat(rebuildTasks(tenant)).isEqualTo(1);
  }

  @Test
  @DisplayName("Two spin-offs of one parent form one chain, an unrelated ISIN change another")
  void dividesOpenActionsIntoChains() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Chains");
    Security other = equity("Unrelated", "CH998765604");
    Security successor = equity("Unrelated new", "CH998765605");
    booking(account, current, TransactionType.ACCUMULATE, 12, 60, REVERSE_SPLIT.plusYears(1));
    booking(account, other, TransactionType.ACCUMULATE, 5, 60, REVERSE_SPLIT.plusYears(1));
    SecurityAction second = spinOff(energy, SECOND_SPIN_OFF, 4);
    SecurityAction first = spinOff(health, FIRST_SPIN_OFF, 3);
    SecurityAction unrelated = isinChange(other, successor, FIRST_SPIN_OFF.plusMonths(1), null, null);

    assertThat(resource.getPendingChains())
        .extracting(chain -> chain.steps().stream().map(PendingSecurityActionChainDto.Step::idSecurityAction).toList())
        .containsExactly(List.of(first.getId(), second.getId()), List.of(unrelated.getId()));
  }

  @Test
  @DisplayName("Book, link and skip in three accounts; purchases of 9 or 11 do not match an entitlement of 10")
  void decidesPerAccount() throws Exception {
    Tenant tenant = testTenant();
    Account book = account(tenant, "Book");
    Account link = account(tenant, "Link");
    Account skip = account(tenant, "Skip");
    Account more = account(tenant, "More");
    for (Account account : List.of(book, link, skip, more)) {
      booking(account, current, TransactionType.ACCUMULATE, 30, 60, FIRST_SPIN_OFF.minusYears(1));
    }
    Transaction own = booking(link, health, TransactionType.ACCUMULATE, 10, 57, FIRST_SPIN_OFF.plusDays(2));
    Transaction less = booking(skip, health, TransactionType.ACCUMULATE, 9, 57, FIRST_SPIN_OFF.plusDays(2));
    booking(more, health, TransactionType.ACCUMULATE, 11, 57, FIRST_SPIN_OFF.plusDays(2));
    SecurityAction action = spinOff(health, FIRST_SPIN_OFF, 3);

    SpinOffPreviewDto preview = resource.previewSpinOff(action.getId());
    assertThat(preview.accounts()).extracting(SpinOffPreviewDto.Account::decision).containsExactly(Decision.BOOK,
        Decision.LINK, Decision.SKIP, Decision.SKIP);
    assertThat(preview.accounts().get(1).linked()).extracting(SpinOffPreviewDto.Candidate::idTransaction)
        .containsExactly(own.getId());
    assertViolation(
        () -> applySpinOff(action,
            Map.of(book, Decision.BOOK, link, Decision.LINK, skip, Decision.LINK, more, Decision.SKIP)),
        "gt.security.action.spinoff.link.invalid");
    SecurityActionApplication applied = applySpinOff(action,
        Map.of(book, Decision.BOOK, link, Decision.LINK, skip, Decision.SKIP, more, Decision.SKIP));
    assertThat(applied.getBookedAccounts()).isEqualTo(2);
    assertThat(applied.getSkippedAccounts()).isEqualTo(2);
    em.flush();
    em.clear();
    assertThat(transactions.findByIdSecurityActionApp(applied.getId())).hasSize(4);
    assertThat(em.find(Transaction.class, own.getId())).satisfies(t -> {
      assertThat(t.getIdSecurityActionApp()).isEqualTo(applied.getId());
      assertThat(t.getSecurityActionRole()).isNull();
      assertThat(t.getCashaccountAmount()).isEqualTo(-570);
    });
    assertThat(em.find(Transaction.class, less.getId()).getIdSecurityActionApp()).isNull();
  }

  @Test
  @DisplayName("Linked bookings keep amounts and tax, stay after the reversal and can be linked again")
  void linkedBookingsStayWhatTheyAre() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Own spin-off");
    booking(account, current, TransactionType.ACCUMULATE, 30, 40, FIRST_SPIN_OFF.minusYears(1));
    Transaction sale = booking(account, current, TransactionType.REDUCE, 30, 79, FIRST_SPIN_OFF);
    Transaction repurchase = booking(account, current, TransactionType.ACCUMULATE, 30, 60, FIRST_SPIN_OFF);
    Transaction purchase = booking(account, health, TransactionType.ACCUMULATE, 10, 57, FIRST_SPIN_OFF);
    booking(account, health, TransactionType.REDUCE, 4, 70, FIRST_SPIN_OFF.plusMonths(3));
    SecurityAction action = spinOff(health, FIRST_SPIN_OFF, 3);
    String taxBefore = germanTaxReport(tenant);
    assertThat(taxBefore).as("the report contains the own sales").contains("Conglomerate");

    for (int round = 0; round < 2; round++) {
      assertThat(resource.previewSpinOff(action.getId()).accounts()).singleElement().satisfies(row -> {
        assertThat(row.decision()).isEqualTo(Decision.LINK);
        assertThat(row.linked()).extracting(SpinOffPreviewDto.Candidate::idTransaction)
            .containsExactlyInAnyOrder(sale.getId(), repurchase.getId(), purchase.getId());
      });
      SecurityActionApplication applied = applySpinOff(action, Map.of(account, Decision.LINK));
      assertThat(transactions.findByIdSecurityActionApp(applied.getId())).hasSize(3);
      assertThat(germanTaxReport(tenant)).isEqualTo(taxBefore);
      resource.reverseSecurityAction(action.getId());
      assertThat(transactionsOf(tenant)).hasSize(5).allMatch(t -> t.getIdSecurityActionApp() == null);
    }
    assertThat(em.find(Transaction.class, sale.getId()).getCashaccountAmount()).isEqualTo(2370);
  }

  @Test
  @DisplayName("A link to a spin-off survives applying and reversing a later ISIN change of the target")
  void aLinkSurvivesALaterIsinChange() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Later change");
    booking(account, current, TransactionType.ACCUMULATE, 30, 40, FIRST_SPIN_OFF.minusYears(1));
    // Entered by the bank after the target had changed its ISIN already
    Transaction purchase = booking(account, health, TransactionType.ACCUMULATE, 10, 57, FIRST_SPIN_OFF.plusDays(8));
    SecurityAction spinOff = spinOff(health, FIRST_SPIN_OFF, 3);
    quote(health, FIRST_SPIN_OFF.plusDays(5), 58);
    SecurityAction change = isinChange(health, energy, FIRST_SPIN_OFF.plusDays(5), null, null);
    SecurityActionApplication linked = applySpinOff(spinOff, Map.of(account, Decision.LINK));

    applyIsinChange(change);
    em.flush();
    em.clear();
    assertThat(em.find(Transaction.class, purchase.getId())).satisfies(t -> {
      assertThat(t.getSecurity().getId()).isEqualTo(energy.getId());
      assertThat(t.getIdSecurityActionApp()).isEqualTo(linked.getId());
    });
    assertViolation(() -> resource.reverseSecurityAction(spinOff.getId()),
        "gt.security.action.spinoff.reverse.blocked.action");
    resource.reverseSecurityAction(change.getId());
    em.flush();
    em.clear();
    assertThat(em.find(Transaction.class, purchase.getId())).satisfies(t -> {
      assertThat(t.getSecurity().getId()).isEqualTo(health.getId());
      assertThat(t.getIdSecurityActionApp()).isEqualTo(linked.getId());
    });
    resource.reverseSecurityAction(spinOff.getId());
    assertThat(transactionsOf(tenant)).hasSize(2).allMatch(t -> t.getIdSecurityActionApp() == null);
  }

  @Test
  @DisplayName("Spin-offs recorded for the old security: the plan follows every step until the right chain is applied")
  void plansTheResolution() throws Exception {
    quote(old, FIRST_SPIN_OFF, 60);
    Securitysplit reverseSplit = new Securitysplit(old.getId(), REVERSE_SPLIT, 8, 1, CreateType.CONNECTOR_CREATED);
    reverseSplit.setCreateModifyTime(LocalDateTime.now());
    em.persist(reverseSplit);
    SecurityAction wrongFirst = spinOff(old, health, FIRST_SPIN_OFF, 3);
    SecurityAction wrongSecond = spinOff(old, energy, SECOND_SPIN_OFF, 4);
    determineHistory(wrongSecond);
    Tenant blocked = testTenant();
    Account blockedAccount = account(blocked, "Later booking");
    booking(blockedAccount, old, TransactionType.ACCUMULATE, 96, 10, REVERSE_SPLIT.minusYears(1));
    applySpinOff(wrongFirst, Map.of(blockedAccount, Decision.BOOK));
    Transaction later = booking(blockedAccount, health, TransactionType.REDUCE, 1, 70, FIRST_SPIN_OFF.plusMonths(3));
    Tenant free = testTenant();
    Account freeAccount = account(free, "Free");
    booking(freeAccount, old, TransactionType.ACCUMULATE, 96, 10, REVERSE_SPLIT.minusYears(1));
    applySpinOff(wrongFirst, Map.of(freeAccount, Decision.BOOK));
    SecurityActionApplication simulation = simulationApplication(wrongFirst, free);
    em.flush();
    em.createNativeQuery("UPDATE security_action SET applied_count = 7 WHERE id_security_action = ?1")
        .setParameter(1, wrongFirst.getId()).executeUpdate();

    SecurityActionStep change = new SecurityActionStep(SecurityActionStepEvent.ISIN_CHANGE, REVERSE_SPLIT,
        old.getIsin(), "EUR", current.getIsin(), "EUR", 8, 1, null, null, List.of(), List.of("peer.example"));
    SecurityActionHint hint = new SecurityActionHint(old, LocalDateTime.now());
    hint.seen(SecurityActionHint.SOURCE_GTNET, LocalDateTime.now());
    hint.setState(SecurityActionHintState.READY);
    storeProposal(hint, change);
    HintResolution before = resolution(hint);
    assertThat(before.questions()).containsExactly(SecurityActionQuestion.LATER_SPIN_OFF);
    assertThat(before.hint().needsResolution()).as("the stored state is outdated").isTrue();
    assertThat(progress(before)).containsExactly("REVERSE open", "DELETE open", "RECORD open 0/3",
        "PRICE_BASIS open 0/2", "APPLY open");
    assertThat(before.steps().getFirst()).satisfies(step -> {
      assertThat(step.clients()).as("counted from the applications, not from the applied count").isEqualTo(2);
      assertThat(step.simulations()).isEqualTo(1);
      assertThat(step.obstacles()).as("the later sale").isEqualTo(1);
    });
    assertThat(before.steps().get(2).actions()).as("the spin-offs belong to the new security")
        .extracting(SecurityActionStep::isinOld).containsExactly(old.getIsin(), current.getIsin(), current.getIsin());

    em.remove(em.find(Transaction.class, later.getId()));
    em.remove(em.find(SecurityActionApplication.class, simulation.getId()));
    for (Tenant tenant : List.of(blocked, free)) {
      admin.setIdTenant(tenant.getId());
      resource.reverseSecurityAction(wrongFirst.getId());
    }
    assertThat(progress(resolution(hint))).startsWith("REVERSE done", "DELETE open", "RECORD open 0/3");

    storeProposal(hint, change, reportedSpinOff(health, FIRST_SPIN_OFF, 3),
        reportedSpinOff(energy, SECOND_SPIN_OFF, 4));
    resource.deleteSecurityAction(wrongFirst.getId());
    resource.deleteSecurityAction(wrongSecond.getId());
    completeParentRefresh();
    HintResolution deleted = resolution(hint);
    assertThat(progress(deleted)).startsWith("REVERSE done", "DELETE done", "RECORD open 0/3");
    assertThat(deleted.hint().state()).isEqualTo(SecurityActionHintState.READY);
    assertThat(deleted.questions()).isEmpty();
    assertThat(resource.getRecordableHints()).as("the dialog records the whole chain at once")
        .filteredOn(row -> row.hint().idSecurityActionHint().equals(hint.getId())).singleElement()
        .satisfies(row -> assertThat(row.steps()).hasSize(3));

    SecurityAction isinChange = isinChange(old, current, REVERSE_SPLIT, null, null);
    assertThat(progress(resolution(hint))).startsWith("REVERSE done", "DELETE done", "RECORD open 1/3");
    SecurityAction first = spinOff(health, FIRST_SPIN_OFF, 3);
    SecurityAction second = spinOff(energy, SECOND_SPIN_OFF, 4);
    HintResolution recorded = resolution(hint);
    assertThat(progress(recorded)).containsExactly("REVERSE done", "DELETE done", "RECORD done 3/3",
        "PRICE_BASIS open 0/2", "APPLY open");
    assertThat(recorded.steps().get(3).actor()).isEqualTo(ResolutionActor.RESOLUTION_BY_ADMINISTRATOR);
    determineHistory(first);
    determineHistory(second);
    assertThat(progress(resolution(hint))).endsWith("PRICE_BASIS done 2/2", "APPLY open");

    assertThat(resolution(hint).steps().getLast().clients()).isEqualTo(2);
    applyChain(free, freeAccount, isinChange, first, second);
    assertThat(resolution(hint).steps().getLast().clients()).isEqualTo(1);
    applyChain(blocked, blockedAccount, isinChange, first, second);
    assertThat(progress(resolution(hint))).allMatch(step -> step.contains(" done"));
    rebuildHoldings(free);
    assertThat(openHoldings(free)).as("the stored split is applied once")
        .isEqualTo(Map.of("Conglomerate", 12.0, "Health", 4.0, "Energy", 3.0));
  }

  private void applyChain(Tenant tenant, Account account, SecurityAction change, SecurityAction... spinOffs) {
    admin.setIdTenant(tenant.getId());
    applyIsinChange(change);
    for (SecurityAction spinOff : spinOffs) {
      applySpinOff(spinOff, Map.of(account, Decision.BOOK));
    }
  }

  private HintResolution resolution(SecurityActionHint hint) {
    em.flush();
    em.clear();
    return resource.getHintResolution(hint.getId());
  }

  /** The steps as "kind state completed/total". */
  private static List<String> progress(HintResolution resolution) {
    return resolution.steps().stream().map(step -> step.kind().name().substring("RESOLUTION_".length())
        + (step.done() ? " done" : " open") + (step.total() == null ? "" : " " + step.completed() + "/" + step.total()))
        .toList();
  }

  private void storeProposal(SecurityActionHint hint, SecurityActionStep... steps) {
    hint.setResultJson(mapper.writeValueAsString(SecurityActionProposal.EMPTY.withSteps(List.of(steps))));
    if (hint.getId() == null) {
      em.persist(hint);
    } else {
      em.merge(hint);
    }
    em.flush();
  }

  private SecurityActionStep reportedSpinOff(Security target, LocalDate date, int fromFactor) {
    return new SecurityActionStep(SecurityActionStepEvent.SPIN_OFF, date, current.getIsin(), "EUR", null, null, null,
        null, null, null,
        List.of(new SecurityActionStep.Allotment(target.getIsin(), "EUR", fromFactor, 1, 0.2,
            List.of(new SecurityActionStep.GermanTax("peer.example", SpinOffTaxTreatmentDe.COST_SPLIT, null)))),
        List.of("peer.example"));
  }

  private SecurityActionApplication simulationApplication(SecurityAction action, Tenant parent) {
    Tenant environment = new Tenant("Simulation", "EUR", 0, TenantKindType.SIMULATION_COPY, false);
    environment.setIdParentTenant(parent.getId());
    em.persist(environment);
    SecurityActionApplication application = new SecurityActionApplication();
    application.setSecurityAction(em.getReference(SecurityAction.class, action.getId()));
    application.setIdTenant(environment.getId());
    application.setAppliedTime(LocalDateTime.now());
    em.persist(application);
    return application;
  }

  private List<Integer> pendingSteps() {
    return resource.getPendingChains().stream().flatMap(chain -> chain.steps().stream())
        .map(PendingSecurityActionChainDto.Step::idSecurityAction).toList();
  }

  private void applyIsinChange(SecurityAction action) {
    resource.applyIsinChange(action.getId(),
        new IsinChangeApplyRequestDto(resource.previewIsinChange(action.getId()).planVersion()));
  }

  private SecurityActionApplication applySpinOff(SecurityAction action, Map<Account, Decision> decisions) {
    return resource
        .applySecurityAction(action.getId(),
            new SpinOffApplyRequestDto(resource.previewSpinOff(action.getId()).planVersion(),
                decisions.entrySet().stream()
                    .map(e -> new SpinOffDecisionDto(e.getKey().security().getId(), e.getValue(), List.of())).toList()))
        .getBody();
  }

  private SecurityAction isinChange(Security from, Security to, LocalDate date, Integer fromFactor, Integer toFactor)
      throws Exception {
    SecurityAction request = new SecurityAction();
    request.setActionType(SecurityActionType.ISIN_CHANGE);
    request.setSecurityOld(from);
    request.setIsinOld(from.getIsin());
    request.setIsinNew(to.getIsin());
    request.setActionDate(date);
    request.setFromFactor(fromFactor);
    request.setToFactor(toFactor);
    return saved(request);
  }

  private SecurityAction spinOff(Security target, LocalDate date, int fromFactor) throws Exception {
    return spinOff(current, target, date, fromFactor);
  }

  private SecurityAction spinOff(Security parent, Security target, LocalDate date, int fromFactor) throws Exception {
    SecurityActionAllotment allotment = new SecurityActionAllotment();
    allotment.setSecurityNew(target);
    allotment.setIsinNew(target.getIsin());
    allotment.setFromFactor(fromFactor);
    allotment.setToFactor(1);
    allotment.setCostAllocation(0.2);
    allotment.setTaxTreatmentDe(SpinOffTaxTreatmentDe.COST_SPLIT);
    SecurityAction request = new SecurityAction();
    request.setActionType(SecurityActionType.SPIN_OFF);
    request.setSecurityOld(parent);
    request.setActionDate(date);
    request.getAllotments().add(allotment);
    return saved(request);
  }

  private SecurityAction saved(SecurityAction request) throws Exception {
    SecurityAction saved = resource.createSecurityAction(request, null, null, null).getBody();
    completeParentRefresh();
    return saved;
  }

  private void determineHistory(SecurityAction action) throws Exception {
    SecurityAction setting = mapper.readValue(mapper.writeValueAsString(action), SecurityAction.class);
    setting.setHistoryBasisOrigin(SpinOffHistoryBasisOrigin.ADMINISTRATOR);
    setting.setHistoryBasis(SpinOffHistoryBasis.UNADJUSTED);
    resource.correctSpinOff(action.getId(), setting);
    completeParentRefresh();
  }

  /** Stands in for the parent refresh, which needs the data providers. */
  private void completeParentRefresh() {
    em.flush();
    tasks.removeByIdTaskAndProgressStateType(TaskTypeExtended.SPIN_OFF_PARENT_REFRESH.getValue(),
        ProgressStateType.PROG_WAITING.getValue());
  }

  private String germanTaxReport(Tenant tenant) {
    em.flush();
    em.clear();
    return mapper.writeValueAsString(germanTax.getReport(tenant.getId(), FIRST_SPIN_OFF.getYear()));
  }

  private long rebuildTasks(Tenant tenant) {
    em.flush();
    em.clear();
    return tasks.findAll().stream()
        .filter(task -> task.getIdTask() == TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT
            && tenant.getId().equals(task.getIdEntity())
            && task.getProgressStateType() == ProgressStateType.PROG_WAITING)
        .count();
  }

  private void rebuildHoldings(Tenant tenant) {
    em.flush();
    em.clear();
    rebuild.doWork(new TaskDataChange(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT,
        TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(), tenant.getId(), Tenant.class.getSimpleName()));
    em.flush();
  }

  private Map<String, Double> openHoldings(Tenant tenant) {
    List<?> rows = em.createNativeQuery("""
        SELECT s.name, h.holdings FROM hold_securityaccount_security h
        JOIN security s ON s.id_securitycurrency = h.id_securitycurrency
        WHERE h.id_tenant = ?1 AND h.to_hold_date IS NULL AND h.holdings <> 0""").setParameter(1, tenant.getId())
        .getResultList();
    return rows.stream().map(Object[].class::cast)
        .collect(Collectors.toMap(r -> (String) r[0], r -> ((Number) r[1]).doubleValue()));
  }

  private List<Transaction> transactionsOf(Tenant tenant) {
    em.flush();
    em.clear();
    return em.createQuery("SELECT t FROM Transaction t WHERE t.idTenant = ?1", Transaction.class)
        .setParameter(1, tenant.getId()).getResultList();
  }

  private void quote(Security security, LocalDate date, double close) {
    em.persist(new Historyquote(security.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, date, close));
  }

  private Tenant testTenant() {
    Tenant tenant = new Tenant("Chain bookings", "EUR", 0, TenantKindType.MAIN, false);
    tenant.setCountry("DE");
    em.persist(tenant);
    admin.setIdTenant(tenant.getId());
    return tenant;
  }

  private record Account(Securityaccount security, Cashaccount cash) {
  }

  private Account account(Tenant tenant, String name) {
    Portfolio portfolio = new Portfolio(tenant.getId(), name, "EUR");
    em.persist(portfolio);
    Cashaccount cash = new Cashaccount(name + " EUR", 0.0, "EUR", portfolio);
    cash.setIdTenant(tenant.getId());
    cash.setBorrowingRate(0.0);
    em.persist(cash);
    Securityaccount security = new Securityaccount(name, portfolio);
    security.setIdTenant(tenant.getId());
    security.setTradingPlatformPlan(em.createQuery("SELECT p FROM TradingPlatformPlan p", TradingPlatformPlan.class)
        .setMaxResults(1).getSingleResult());
    em.persist(security);
    return new Account(security, cash);
  }

  private Transaction booking(Account account, Security security, TransactionType type, double units, double price,
      LocalDate date) {
    double amount = units * price * (type == TransactionType.REDUCE ? 1 : -1);
    Transaction t = new Transaction(account.security().getId(), account.cash(), security, amount, units, price, type,
        null, null, null, date.atTime(type == TransactionType.REDUCE ? 9 : 10, 0), null, null, null, null);
    t.setIdTenant(account.security().getIdTenant());
    em.persist(t);
    return t;
  }

  private Security equity(String name, String isinBase) throws Exception {
    Assetclass assetClass = em.createQuery("""
        SELECT a FROM Assetclass a WHERE a.categoryType = :type AND a.specialInvestmentInstrument = :instrument
        ORDER BY a.idAssetClass
        """, Assetclass.class).setParameter("type", AssetclassType.EQUITIES.getValue())
        .setParameter("instrument", SpecialInvestmentInstruments.DIRECT_INVESTMENT.getValue()).setMaxResults(1)
        .getSingleResult();
    Stockexchange exchange = em
        .createQuery("SELECT s FROM Stockexchange s ORDER BY s.idStockexchange", Stockexchange.class).setMaxResults(1)
        .getSingleResult();
    Security security = new Security(name, "EUR", assetClass, exchange, REVERSE_SPLIT.minusYears(5),
        SECOND_SPIN_OFF.plusYears(50), null, "CONGL", isinBase + new ISINCheckDigit().calculate(isinBase));
    security.setLeverageFactor(1);
    security.setCreatedBy(0);
    em.persist(security);
    return security;
  }

  private static void assertViolation(org.assertj.core.api.ThrowableAssert.ThrowingCallable action, String key) {
    assertThatThrownBy(action).isInstanceOfSatisfying(DataViolationException.class,
        e -> assertThat(e.getDataViolation().getFirst().getMessageKey()).isEqualTo(key));
  }
}
