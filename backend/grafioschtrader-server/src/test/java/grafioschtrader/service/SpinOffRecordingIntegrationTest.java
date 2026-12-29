package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.apache.commons.validator.routines.checkdigit.ISINCheckDigit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.dto.SpinOffApplyRequestDto;
import grafioschtrader.dto.SpinOffDecisionDto;
import grafioschtrader.dto.SpinOffDecisionDto.Withholding;
import grafioschtrader.dto.SpinOffPreviewDto;
import grafioschtrader.dto.SpinOffPreviewDto.Decision;
import grafioschtrader.dto.SpinOffWithholdingDto;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Cashaccount;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Portfolio;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.Securityaccount;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.entities.Tenant;
import grafioschtrader.entities.TradingPlatformPlan;
import grafioschtrader.entities.Transaction;
import grafioschtrader.instrument.CostBasisMethods;
import grafioschtrader.instrument.SecurityCalcService;
import grafioschtrader.instrument.lookup.SuccessorSecurityProposer;
import grafioschtrader.reports.RealizedGainCalculator;
import grafioschtrader.reportviews.DateTransactionCurrencypairMap;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.HoldCashaccountBalanceJpaRepository;
import grafioschtrader.repository.HoldCashaccountDepositJpaRepository;
import grafioschtrader.repository.HoldSecurityaccountSecurityJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepositoryImpl;
import grafioschtrader.repository.TransactionJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.rest.SecurityActionResource;
import grafioschtrader.task.exec.RebuildHolingAllTenantOrSingleTask;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CostBasisMethod;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.SecurityActionRole;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.types.SpinOffHistoryBasis;
import grafioschtrader.types.SpinOffHistoryBasisOrigin;
import grafioschtrader.types.SpinOffTaxTreatmentDe;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceException;
import tools.jackson.databind.ObjectMapper;

/** Uses the migrated test schema and records each scenario inside a rollback-only test transaction. */
@GTIntegrationTestContext
@Transactional
class SpinOffRecordingIntegrationTest {
  private static final LocalDate EX_DATE = LocalDate.of(2026, 3, 2);

  @Autowired
  private EntityManager em;
  @Autowired
  private SecurityActionResource resource;
  @Autowired
  private SecurityActionJpaRepository actions;
  @Autowired
  private HistoryquoteJpaRepository quotes;
  @Autowired
  private ObjectMapper mapper;
  @Autowired
  private TransactionJpaRepository transactions;
  @Autowired
  private RebuildHolingAllTenantOrSingleTask rebuild;
  @Autowired
  private HoldCashaccountBalanceJpaRepository balance;
  @Autowired
  private HoldCashaccountDepositJpaRepository deposit;
  @Autowired
  private HoldSecurityaccountSecurityJpaRepository holdings;
  @Autowired
  private SecurityCalcService calc;
  @Autowired
  private TaskDataChangeJpaRepository tasks;
  @Autowired
  private SecurityJpaRepository securities;
  @MockitoBean
  private SuccessorSecurityProposer proposer;

  private Security parent;
  private User admin;

  @BeforeEach
  void fixtures() throws Exception {
    admin = new User(1);
    admin.setIdUser(0);
    admin.setLocaleStr("en");
    var authentication = new UsernamePasswordAuthenticationToken("spin-off admin", "",
        List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
    authentication.setDetails(admin);
    SecurityContextHolder.getContext().setAuthentication(authentication);
    parent = equity("Spin-off parent", "CH998765430");
    em.persist(parent);
  }

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void recordsExistingChildAndCorrectsOnlyTheAllocationFieldsWhileApplied() throws Exception {
    Security child = equity("Existing spin-off child", "CH998765431");
    em.persist(child);
    SecurityAction saved = resource.createSecurityAction(request(child), null, null, null).getBody();
    assertThat(saved.getAllotments()).singleElement()
        .satisfies(a -> assertThat(a.getSecurityNew().getId()).isEqualTo(child.getId()));
    assertThat(saved.getSecurityNew()).isNull();
    assertThat(saved.getIsinNew()).isNull();

    application(saved, false);
    application(saved, true);
    SecurityAction correction = mapper.readValue(mapper.writeValueAsString(saved), SecurityAction.class);
    correction.getAllotments().getFirst().setCostAllocation(0.25);
    correction.getAllotments().getFirst().setCostAllocationSource("Issuer notice");
    resource.correctSpinOff(saved.getId(), correction);
    em.flush();
    em.clear();

    SecurityAction updated = actions.findById(saved.getId()).orElseThrow();
    assertThat(updated.getAllotments()).singleElement()
        .satisfies(a -> assertThat(a.getCostAllocation()).isEqualTo(0.25));
    assertThat(updated.getNote()).startsWith("Original note\n")
        .endsWith(": " + child.getIsin() + " allocation 0.2 -> 0.25, source changed");

    SecurityAction ratio = mapper.readValue(mapper.writeValueAsString(updated), SecurityAction.class);
    ratio.getAllotments().getFirst().setToFactor(2);
    assertViolation(() -> resource.correctSpinOff(saved.getId(), ratio), "gt.security.action.immutable");
    correction.setActionDate(EX_DATE.plusDays(1));
    assertViolation(() -> resource.correctSpinOff(saved.getId(), correction), "gt.security.action.immutable");
    assertViolation(() -> resource.applySecurityAction(saved.getId(), null),
        "gt.security.action.spinoff.preview.stale");
  }

  @Test
  void addsAndRemovesTargetsWithoutActiveApplicationAndValidatesTheWholeDistribution() throws Exception {
    Security first = equity("First target", "CH998765438");
    Security second = equity("Second target", "CH998765439");
    em.persist(first);
    em.persist(second);
    SecurityAction saved = resource.createSecurityAction(request(first), null, null, null).getBody();
    application(saved, true);

    SecurityAction added = mapper.readValue(mapper.writeValueAsString(saved), SecurityAction.class);
    added.getAllotments().add(allotment(second, 1, 1, 0.10, SpinOffTaxTreatmentDe.TAXABLE_DISTRIBUTION));
    SecurityAction twoTargets = resource.correctSpinOff(saved.getId(), added);
    em.flush();
    assertThat(twoTargets.getAllotments()).extracting(a -> a.getSecurityNew().getId()).containsExactly(first.getId(),
        second.getId());
    assertThat(twoTargets.getNote()).endsWith(": " + second.getIsin() + " added");

    SecurityAction removed = mapper.readValue(mapper.writeValueAsString(twoTargets), SecurityAction.class);
    removed.getAllotments().removeFirst();
    SecurityAction secondOnly = resource.correctSpinOff(saved.getId(), removed);
    em.flush();
    em.clear();
    assertThat(actions.findById(saved.getId()).orElseThrow().getAllotments()).singleElement()
        .satisfies(a -> assertThat(a.getSecurityNew().getId()).isEqualTo(second.getId()));
    assertThat(secondOnly.getNote()).endsWith(": " + first.getIsin() + " removed");

    // The whole distribution is validated again: 85 % for the target that is left and 20 % for a new one
    SecurityAction tooMuch = mapper.readValue(mapper.writeValueAsString(actions.findById(saved.getId()).orElseThrow()),
        SecurityAction.class);
    tooMuch.getAllotments().getFirst().setCostAllocation(0.85);
    tooMuch.getAllotments().add(allotment(first, 4, 1, 0.20, SpinOffTaxTreatmentDe.COST_SPLIT));
    assertViolation(() -> resource.correctSpinOff(saved.getId(), tooMuch), "gt.security.action.spinoff.allocation.sum");
  }

  @Test
  void rejectsADuplicateTargetAndDeletesTheAllotmentsWithTheAction() throws Exception {
    Security child = equity("Duplicate target", "CH998765440");
    em.persist(child);
    SecurityAction twice = request(child);
    twice.getAllotments().add(allotment(child, 1, 1, 0.10, SpinOffTaxTreatmentDe.COST_SPLIT));
    assertViolation(() -> resource.createSecurityAction(twice, null, null, null),
        "gt.security.action.spinoff.child.duplicate");

    SecurityAction saved = resource.createSecurityAction(request(child), null, null, null).getBody();
    em.flush();
    SecurityActionAllotment copy = allotment(child, 1, 1, 0.10, SpinOffTaxTreatmentDe.COST_SPLIT);
    copy.setSecurityAction(actions.findById(saved.getId()).orElseThrow());
    // The identity insert runs on persist, so the unique key on action and target refuses it there
    assertThatThrownBy(() -> {
      em.persist(copy);
      em.flush();
    }).isInstanceOf(PersistenceException.class);
  }

  @Test
  void deletingTheActionRemovesItsAllotments() throws Exception {
    Security child = equity("Cascaded target", "CH998765441");
    em.persist(child);
    SecurityAction saved = resource.createSecurityAction(request(child), null, null, null).getBody();
    em.flush();
    resource.deleteSecurityAction(saved.getId());
    em.flush();
    assertThat(em.createQuery(
        "SELECT COUNT(a) FROM SecurityActionAllotment a WHERE a.securityAction.idSecurityAction" + " = :id", Long.class)
        .setParameter("id", saved.getId()).getSingleResult()).isZero();
  }

  @Test
  void onlyAnActiveApplicationKeepsTheActionFromBeingDeleted() throws Exception {
    Security child = equity("Reversed target", "CH998765442");
    em.persist(child);
    SecurityAction saved = resource.createSecurityAction(request(child), null, null, null).getBody();
    application(saved, true);
    Integer active = application(saved, false);
    em.flush();
    assertViolation(() -> resource.deleteSecurityAction(saved.getId()), "gt.security.action.has.applications");

    em.find(SecurityActionApplication.class, active).setReversed(true);
    em.flush();
    resource.deleteSecurityAction(saved.getId());
    em.flush();
    em.clear();
    assertThat(actions.findById(saved.getId())).isEmpty();
    assertThat(em.find(SecurityActionApplication.class, active)).isNull();
  }

  @Test
  void refusesAnIsinChangeBeforeASpinOffOfTheOldSecurity() throws Exception {
    Security child = equity("Target of the later spin-off", "CH998765443");
    em.persist(child);
    resource.createSecurityAction(request(child), null, null, null);
    Security successor = equity("Successor before the spin-off", "CH998765444");
    em.persist(successor);
    SecurityAction isinChange = new SecurityAction();
    isinChange.setActionType(SecurityActionType.ISIN_CHANGE);
    isinChange.setSecurityOld(parent);
    isinChange.setIsinOld(parent.getIsin());
    isinChange.setIsinNew(successor.getIsin());
    isinChange.setActionDate(EX_DATE.minusDays(1));
    assertViolation(() -> resource.createSecurityAction(isinChange, null, null, null),
        "gt.security.action.isin.change.later.spinoff");
    // On the ex-date the position of the day before is entitled, so both stay with the old security
    isinChange.setActionDate(EX_DATE);
    assertThat(resource.createSecurityAction(isinChange, null, null, null).getBody().getId()).isNotNull();
  }

  @Test
  void createsTheProposedChildAndRetainsItsEarlySplit() throws Exception {
    Security draft = equity("Child from lookup", "CH998765432");
    when(proposer.proposeSpinOffChild(any(), eq(draft.getIsin()), eq("CHF"), eq(EX_DATE), any()))
        .thenReturn(Optional.of(draft));
    SecurityAction saved = resource.createSecurityAction(request(draft), null, null, null).getBody();
    Security successor = equity("ISIN successor", "CH998765433");
    em.persist(successor);
    SecurityAction isinChange = request(successor);
    isinChange.setActionType(SecurityActionType.ISIN_CHANGE);
    isinChange.setAllotments(List.of());
    isinChange.setSecurityNew(successor);
    isinChange.setIsinNew(successor.getIsin());
    isinChange.setIsinOld(parent.getIsin());
    isinChange.setCreatedBy(admin.getIdUser());
    isinChange.setCreationTime(LocalDateTime.now());
    em.persist(isinChange);
    Security target = saved.getAllotments().getFirst().getSecurityNew();
    em.persist(new Historyquote(target.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, EX_DATE, 48));
    em.persist(new Historyquote(successor.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, EX_DATE, 64));
    em.flush();

    assertThat(em.find(Security.class, target.getId()).getName()).isEqualTo("Child from lookup");
    var importer = new SecuritysplitJpaRepositoryImpl();
    ReflectionTestUtils.setField(importer, "securityActionJpaRepository", actions);
    ReflectionTestUtils.setField(importer, "historyquoteJpaRepository", quotes);
    var childSplit = new Securitysplit(target.getId(), EX_DATE.minusDays(1), 1, 2, CreateType.CONNECTOR_CREATED);
    var successorSplit = new Securitysplit(successor.getId(), EX_DATE.minusDays(1), 1, 2, CreateType.CONNECTOR_CREATED);
    assertThat(ReflectionTestUtils.<List<Securitysplit>>invokeMethod(importer, "removeSplitsOfPredecessor", target,
        List.of(childSplit))).containsExactly(childSplit);
    assertThat(ReflectionTestUtils.<List<Securitysplit>>invokeMethod(importer, "removeSplitsOfPredecessor", successor,
        List.of(successorSplit))).isEmpty();
    assertViolation(() -> resource.createSecurityAction(request(target), null, null, null),
        "gt.security.action.spinoff.duplicate");
  }

  @Test
  void rejectsAnUnresolvedChild() throws Exception {
    Security unknown = equity("Unknown child", "CH998765434");
    assertViolation(() -> resource.createSecurityAction(request(unknown), null, null, null),
        "gt.security.action.spinoff.child.missing");
    assertThat(actions.findAllByOrderByActionDateDesc())
        .noneMatch(a -> a.getSecurityOld().getId().equals(parent.getId()));
  }

  @Test
  void booksRebuildsAndReversesThreeLegsAndProtectsDependentTransactions() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Book");
    booking(account, parent, TransactionType.ACCUMULATE, 60, 50, EX_DATE.minusMonths(8));
    booking(account, parent, TransactionType.ACCUMULATE, 40, 70, EX_DATE.minusMonths(4));
    SecurityAction action = actionWithPrices();
    Integer id = action.getId();
    var preview = resource.previewSpinOff(id);
    assertThat(preview.accounts()).singleElement().satisfies(row -> {
      assertThat(row.parentUnits()).isEqualTo(100);
      assertThat(row.targets()).singleElement().satisfies(t -> assertThat(t.units()).isEqualTo(25));
      assertThat(row.saleAmount() + row.repurchaseAmount() + row.targets().getFirst().amount()).isZero();
      assertThat(row.decision()).isEqualTo(Decision.BOOK);
    });
    var decision = new SpinOffDecisionDto(account.security().getId(), Decision.BOOK, List.of());
    var applied = resource.applySecurityAction(id, book(preview, decision)).getBody();
    assertThat(applied.getBookedAccounts()).isEqualTo(1);
    assertThat(applied.getSkippedAccounts()).isZero();
    assertThat(applied.getSecurityAction().getAppliedCount()).isEqualTo(1);
    List<Transaction> legs = transactions.findByIdSecurityActionApp(applied.getId());
    assertThat(legs).extracting(Transaction::getSecurityActionRole).containsExactlyInAnyOrder(
        SecurityActionRole.SPIN_OFF_SALE, SecurityActionRole.SPIN_OFF_REPURCHASE, SecurityActionRole.SPIN_OFF_CHILD);
    assertThat(legs).allMatch(t -> t.getConnectedIdTransaction() == null);

    em.flush();
    em.clear();
    rebuild.doWork(new TaskDataChange(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT,
        TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(), tenant.getId(), Tenant.class.getSimpleName()));
    em.flush();
    assertThat(balance.countConsistencyDefects(1e-6)).noneMatch(d -> d.getIdTenant().equals(tenant.getId()));
    assertThat(deposit.countConsistencyDefects(1e-6)).noneMatch(d -> d.getIdTenant().equals(tenant.getId()));
    assertThat(holdings.countConsistencyDefects(1e-6)).noneMatch(d -> d.getIdTenant().equals(tenant.getId()));

    resource.reverseSecurityAction(id);
    assertThat(transactions.findByIdSecurityActionApp(applied.getId())).isEmpty();
    var reapplied = resource.applySecurityAction(id, book(resource.previewSpinOff(id), decision)).getBody();
    assertThat(reapplied.getIdTransactionSell()).isNull();
    Security child = action.getAllotments().getFirst().getSecurityNew();
    Transaction parentSale = booking(account, parent, TransactionType.REDUCE, 50, 70, EX_DATE);
    Transaction childSale = booking(account, child, TransactionType.REDUCE, 10, 50, EX_DATE);
    assertThat(realized(tenant, parent, child))
        .containsExactlyInAnyOrderEntriesOf(Map.of(parentSale.getId(), 1500.0, childSale.getId(), 100.0));

    SecurityAction correction = mapper.readValue(mapper.writeValueAsString(actions.findById(id).orElseThrow()),
        SecurityAction.class);
    correction.getAllotments().getFirst().setCostAllocation(0.25);
    resource.correctSpinOff(id, correction);
    assertThat(realized(tenant, parent, child))
        .containsExactlyInAnyOrderEntriesOf(Map.of(parentSale.getId(), 1625.0, childSale.getId(), 0.0));

    assertViolation(() -> resource.applySecurityAction(id, new SpinOffApplyRequestDto("x", List.of(decision))),
        "gt.security.action.already.applied");
    assertViolation(() -> resource.reverseSecurityAction(id), "gt.security.action.spinoff.reverse.blocked");
    Integer saleLeg = transactions.findByIdSecurityActionApp(reapplied.getId()).stream()
        .filter(t -> t.getSecurityActionRole() == SecurityActionRole.SPIN_OFF_SALE).findFirst().orElseThrow().getId();
    assertViolation(() -> transactions.deleteSingleDoubleTransaction(saleLeg), "gt.transaction.spinoff.leg.protected");
    Transaction currentLeg = transactions.findByIdSecurityActionApp(applied.getId()).getFirst();
    assertViolation(() -> transactions.saveOnlyAttributes(currentLeg, currentLeg, Set.of()),
        "gt.transaction.spinoff.leg.protected");
    Transaction backdated = new Transaction(account.security().getId(), account.cash(), parent, -10.0, 1.0, 10.0,
        TransactionType.ACCUMULATE, null, null, null, EX_DATE.minusDays(1).atStartOfDay(), null, null, null, null);
    backdated.setIdTenant(tenant.getId());
    assertViolation(() -> transactions.saveOnlyAttributes(backdated, null, Set.of()),
        "gt.transaction.spinoff.entitlement.changed");
  }

  @Test
  void proposesLinkForOwnBookingsSkipForADoubtfulOneAndRejectsStaleUnits() throws Exception {
    Tenant tenant = testTenant();
    Account manual = account(tenant, "Manual");
    Account imported = account(tenant, "Imported delivery");
    Account simple = account(tenant, "Unrelated purchase");
    Account doubtful = account(tenant, "Almost entitled");
    SecurityAction action = actionWithPrices();
    Security child = action.getAllotments().getFirst().getSecurityNew();
    for (Account account : List.of(manual, imported, simple, doubtful)) {
      booking(account, parent, TransactionType.ACCUMULATE, 100, 58, EX_DATE.minusMonths(4));
    }
    booking(manual, parent, TransactionType.REDUCE, 100, 76, EX_DATE);
    booking(manual, parent, TransactionType.ACCUMULATE, 100, 64, EX_DATE);
    booking(manual, child, TransactionType.ACCUMULATE, 25, 48, EX_DATE);
    booking(imported, child, TransactionType.ACCUMULATE, 25, 48, EX_DATE);
    booking(simple, child, TransactionType.ACCUMULATE, 10, 48, EX_DATE);
    booking(doubtful, child, TransactionType.ACCUMULATE, 24, 48, EX_DATE);
    var preview = resource.previewSpinOff(action.getId());
    assertThat(preview.accounts()).extracting(row -> row.idSecurityaccount() + ":" + row.decision()).containsExactly(
        manual.security().getId() + ":LINK", imported.security().getId() + ":LINK", simple.security().getId() + ":BOOK",
        doubtful.security().getId() + ":SKIP");
    assertThat(preview.accounts()).extracting(row -> row.linked().size()).containsExactly(3, 1, 0, 0);
    assertThat(preview.accounts().get(1).targets()).singleElement().satisfies(t -> assertThat(t.recorded()).isTrue());
    var decisions = List.of(new SpinOffDecisionDto(manual.security().getId(), Decision.SKIP, List.of()),
        new SpinOffDecisionDto(imported.security().getId(), Decision.SKIP, List.of()),
        new SpinOffDecisionDto(simple.security().getId(), Decision.BOOK, List.of()),
        new SpinOffDecisionDto(doubtful.security().getId(), Decision.SKIP, List.of()));
    assertViolation(
        () -> resource.applySecurityAction(action.getId(), new SpinOffApplyRequestDto("outdated", decisions)),
        "gt.security.action.spinoff.preview.stale");
    assertViolation(
        () -> resource.applySecurityAction(action.getId(),
            new SpinOffApplyRequestDto(preview.planVersion(), decisions.subList(0, 2))),
        "gt.security.action.spinoff.preview.stale");
  }

  /**
   * Two targets from one parent of 100 units at 50: A 4:1 at 48 with 20 %, B 1:1 at 10 with 10 % taxed as a
   * distribution. Four legs in one application, the tax withheld on B charges the account, and a later sale of B blocks
   * the reversal.
   */
  @Test
  void booksTwoTargetsWithWithheldTaxAndBlocksTheReversalOnTheSecondTarget() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Two targets");
    booking(account, parent, TransactionType.ACCUMULATE, 100, 50, EX_DATE.minusMonths(4));
    Security a = equity("Target A", "CH998765442");
    Security b = equity("Target B", "CH998765443");
    em.persist(a);
    em.persist(b);
    em.persist(new Historyquote(parent.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, EX_DATE, 64));
    em.persist(new Historyquote(a.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, EX_DATE, 48));
    em.persist(new Historyquote(b.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, EX_DATE, 10));
    SecurityAction request = request(a);
    request.getAllotments().add(allotment(b, 1, 1, 0.10, SpinOffTaxTreatmentDe.TAXABLE_DISTRIBUTION));
    SecurityAction action = resource.createSecurityAction(request, null, null, null).getBody();
    completeParentRefresh();
    Integer id = action.getId();

    SpinOffPreviewDto preview = resource.previewSpinOff(id);
    assertThat(preview.targets()).extracting(SpinOffPreviewDto.Target::idSecuritycurrency).containsExactly(a.getId(),
        b.getId());
    Integer idAccount = account.security().getId();
    assertViolation(
        () -> resource.applySecurityAction(id,
            book(preview, new SpinOffDecisionDto(idAccount, Decision.BOOK, List.of(new Withholding(a.getId(), 5.0))))),
        "gt.security.action.spinoff.withholding.invalid");
    var applied = resource
        .applySecurityAction(id,
            book(preview, new SpinOffDecisionDto(idAccount, Decision.BOOK, List.of(new Withholding(b.getId(), 5.0)))))
        .getBody();

    List<Transaction> legs = transactions.findByIdSecurityActionApp(applied.getId());
    assertThat(legs).hasSize(4);
    assertThat(legs.stream().mapToDouble(Transaction::getCashaccountAmount).sum()).isEqualTo(-5.0, within(1e-9));
    Transaction legB = legs.stream().filter(t -> t.getSecurity().getId().equals(b.getId())).findFirst().orElseThrow();
    assertThat(legB.getCashaccountAmount()).isEqualTo(-1005.0);
    assertThat(legB.getTaxCost()).isEqualTo(5.0);

    resource.correctSpinOffWithholding(id, List.of(new SpinOffWithholdingDto(legB.getId(), 0.0)));
    em.flush();
    em.clear();
    Transaction corrected = em.find(Transaction.class, legB.getId());
    assertThat(corrected.getCashaccountAmount()).isEqualTo(-1000.0);
    assertThat(corrected.getTaxCost()).isNull();

    booking(account, b, TransactionType.REDUCE, 100, 11, EX_DATE.plusDays(3));
    assertThatThrownBy(() -> resource.reverseSecurityAction(id)).isInstanceOfSatisfying(DataViolationException.class,
        e -> {
          assertThat(e.getDataViolation().getFirst().getMessageKey())
              .isEqualTo("gt.security.action.spinoff.reverse.blocked");
          assertThat(e.getDataViolation().getFirst().getData()).contains("Target B");
        });
  }

  @Test
  void refusesToBookWhenOneTargetHasNoPriceAndLeavesNoLeg() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "Missing target price");
    booking(account, parent, TransactionType.ACCUMULATE, 100, 50, EX_DATE.minusMonths(4));
    SecurityAction action = actionWithPrices();
    Security unpriced = equity("Target without price", "CH998765444");
    em.persist(unpriced);
    SecurityAction twoTargets = mapper.readValue(mapper.writeValueAsString(action), SecurityAction.class);
    twoTargets.getAllotments().add(allotment(unpriced, 1, 1, 0.10, SpinOffTaxTreatmentDe.COST_SPLIT));
    resource.correctSpinOff(action.getId(), twoTargets);
    completeParentRefresh();

    assertViolation(() -> resource.previewSpinOff(action.getId()), "gt.security.action.spinoff.no.child.price");
    assertThat(transactions.findByIdTenantAndIdSecurity(tenant.getId(), parent.getId()))
        .noneMatch(t -> t.getSecurityActionRole() != null);
  }

  private static SpinOffApplyRequestDto book(SpinOffPreviewDto preview, SpinOffDecisionDto... decisions) {
    return new SpinOffApplyRequestDto(preview.planVersion(), List.of(decisions));
  }

  private Tenant testTenant() {
    Tenant tenant = new Tenant("Spin-off bookings", "CHF", 0, TenantKindType.MAIN, false);
    em.persist(tenant);
    admin.setIdTenant(tenant.getId());
    return tenant;
  }

  private record Account(Securityaccount security, Cashaccount cash) {
  }

  private Account account(Tenant tenant, String name) {
    Portfolio portfolio = new Portfolio(tenant.getId(), name, "CHF");
    em.persist(portfolio);
    Cashaccount cash = new Cashaccount(name + " CHF", 0.0, "CHF", portfolio);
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

  private SecurityAction actionWithPrices() throws Exception {
    Security child = equity("Child in spin-off account", "CH998765435");
    em.persist(child);
    em.persist(new Historyquote(parent.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, EX_DATE, 64));
    em.persist(new Historyquote(child.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, EX_DATE, 48));
    SecurityAction saved = resource.createSecurityAction(request(child), null, null, null).getBody();
    assertViolation(() -> resource.previewSpinOff(saved.getId()), "gt.security.action.spinoff.refresh.pending");
    completeParentRefresh();
    return saved;
  }

  /** Stands in for the parent refresh, which needs the data providers; the action keeps its undetermined basis. */
  private void completeParentRefresh() {
    tasks.removeByIdTaskAndProgressStateType(TaskTypeExtended.SPIN_OFF_PARENT_REFRESH.getValue(),
        ProgressStateType.PROG_WAITING.getValue());
  }

  private boolean refreshWaiting() {
    return tasks.existsByIdTaskAndIdEntityAndProgressStateType(TaskTypeExtended.SPIN_OFF_PARENT_REFRESH.getValue(),
        parent.getId(), ProgressStateType.PROG_WAITING.getValue());
  }

  @Test
  void dropsTheProviderSplitOfARecordedSpinOffAndRestoresItAfterTheDeletion() throws Exception {
    Security child = equity("Child of a provider split", "CH998765436");
    em.persist(child);
    SecurityAction saved = resource.createSecurityAction(request(child), null, null, null).getBody();
    assertThat(refreshWaiting()).isTrue();
    assertThat(saved.getHistoryBasis()).isEqualTo(SpinOffHistoryBasis.UNDETERMINED);
    completeParentRefresh();

    var importer = new SecuritysplitJpaRepositoryImpl();
    ReflectionTestUtils.setField(importer, "securityActionJpaRepository", actions);
    var providerSplit = new Securitysplit(parent.getId(), EX_DATE, 1000, 1281, CreateType.CONNECTOR_CREATED);
    var stockDividend = new Securitysplit(parent.getId(), EX_DATE.minusDays(20), 100, 101,
        CreateType.CONNECTOR_CREATED);
    var nextDay = new Securitysplit(parent.getId(), EX_DATE.plusDays(1), 3, 2, CreateType.CONNECTOR_CREATED);
    assertThat(ReflectionTestUtils.<List<Securitysplit>>invokeMethod(importer, "removeSplitsOfSpinOffs", parent,
        List.of(stockDividend, providerSplit, nextDay))).containsExactly(stockDividend, nextDay);
    em.flush();
    assertThat(actions.findById(saved.getId()).orElseThrow().getProviderSplitFactor()).isEqualTo(1.281);

    resource.deleteSecurityAction(saved.getId());
    assertThat(refreshWaiting()).isTrue();
    assertThat(ReflectionTestUtils.<List<Securitysplit>>invokeMethod(importer, "removeSplitsOfSpinOffs", parent,
        List.of(stockDividend, providerSplit))).containsExactly(stockDividend, providerSplit);
  }

  @Test
  void refusesPricingWhileALaterSpinOffHasNoHistoryBasisAndAcceptsTheAdministratorsSetting() throws Exception {
    Tenant tenant = testTenant();
    Account account = account(tenant, "History basis");
    booking(account, parent, TransactionType.ACCUMULATE, 300, 50, EX_DATE.minusMonths(4));
    Securitysplit realSplit = new Securitysplit(parent.getId(), EX_DATE, 1, 2, CreateType.ADD_MODIFIED_USER);
    realSplit.setCreateModifyTime(LocalDateTime.now());
    em.persist(realSplit);
    SecurityAction first = actionWithPrices();
    assertThat(resource.previewSpinOff(first.getId()).accounts()).singleElement()
        .satisfies(row -> assertThat(row.parentUnits()).isEqualTo(600));

    Security laterChild = equity("Later spin-off child", "CH998765437");
    em.persist(laterChild);
    SecurityAction laterRequest = request(laterChild);
    laterRequest.setActionDate(EX_DATE.plusDays(30));
    SecurityAction later = resource.createSecurityAction(laterRequest, null, null, null).getBody();
    completeParentRefresh();
    assertViolation(() -> resource.previewSpinOff(first.getId()), "gt.security.action.spinoff.history.undetermined");

    SecurityAction setting = mapper.readValue(mapper.writeValueAsString(later), SecurityAction.class);
    setting.setHistoryBasisOrigin(SpinOffHistoryBasisOrigin.ADMINISTRATOR);
    setting.setHistoryBasis(SpinOffHistoryBasis.ADJUSTED);
    setting.setHistoryFactor(1.0);
    assertViolation(() -> resource.correctSpinOff(later.getId(), setting), "gt.security.action.spinoff.history.factor");
    setting.setHistoryFactor(1.25);
    SecurityAction corrected = resource.correctSpinOff(later.getId(), setting);
    assertThat(corrected.getHistoryBasisOrigin()).isEqualTo(SpinOffHistoryBasisOrigin.ADMINISTRATOR);
    assertThat(corrected.isHistoryBasisApplied()).isFalse();
    assertThat(corrected.getNote()).endsWith(": history UNDETERMINED -> ADJUSTED 1.25");
    assertThat(refreshWaiting()).isTrue();
    completeParentRefresh();
    assertThat(resource.previewSpinOff(first.getId()).accounts()).hasSize(1);

    List<Historyquote> peerQuotes = List.of(
        new Historyquote(parent.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, EX_DATE.plusDays(29), 60),
        new Historyquote(parent.getId(), HistoryquoteCreateType.CONNECTOR_CREATED, EX_DATE.plusDays(30), 50));
    assertThat(securities.acceptPeerHistoryquotes(parent, peerQuotes)).extracting(Historyquote::getDate)
        .containsExactly(EX_DATE.plusDays(30));
  }

  private Transaction booking(Account account, Security security, TransactionType type, double units, double price,
      LocalDate date) {
    double amount = units * price * (type == TransactionType.REDUCE ? 1 : -1);
    Transaction t = new Transaction(account.security().getId(), account.cash(), security, amount, units, price, type,
        null, null, null, date.atStartOfDay(), null, null, null, null);
    t.setIdTenant(account.security().getIdTenant());
    em.persist(t);
    return t;
  }

  private Map<Integer, Double> realized(Tenant tenant, Security parent, Security child) {
    LocalDate until = EX_DATE.plusDays(1);
    var market = new DateTransactionCurrencypairMap("CHF", until, List.of(), List.of(), true);
    var calculator = new RealizedGainCalculator(calc, "CHF", new HashMap<>(Map.of("CHF", 2)), 2);
    var ledger = Map.of(parent, transactions.findByIdTenantAndIdSecurity(tenant.getId(), parent.getId()), child,
        transactions.findByIdTenantAndIdSecurity(tenant.getId(), child.getId()));
    var report = calculator.calculate(ledger, Map.of(), until, market, CostBasisMethods.all(CostBasisMethod.FIFO),
        false, null);
    Map<Integer, Double> results = new HashMap<>();
    report.years.forEach(year -> year.positions.forEach(sale -> results.put(sale.idTransaction, sale.gainLoss)));
    return results;
  }

  private Integer application(SecurityAction action, boolean reversed) {
    Tenant tenant = new Tenant(reversed ? "Spin-off reversed" : "Spin-off active", "CHF", 0, TenantKindType.MAIN,
        false);
    em.persist(tenant);
    SecurityActionApplication application = new SecurityActionApplication();
    application.setSecurityAction(action);
    application.setIdTenant(tenant.getId());
    application.setAppliedTime(EX_DATE.atStartOfDay());
    application.setReversed(reversed);
    em.persist(application);
    return application.getId();
  }

  private SecurityAction request(Security child) {
    SecurityAction action = new SecurityAction();
    action.setActionType(SecurityActionType.SPIN_OFF);
    action.setSecurityOld(parent);
    action.setActionDate(EX_DATE);
    action.getAllotments().add(allotment(child, 4, 1, 0.20, SpinOffTaxTreatmentDe.COST_SPLIT));
    action.setNote("Original note");
    return action;
  }

  private static SecurityActionAllotment allotment(Security child, int from, int to, double allocation,
      SpinOffTaxTreatmentDe treatment) {
    SecurityActionAllotment allotment = new SecurityActionAllotment();
    allotment.setSecurityNew(child);
    allotment.setIsinNew(child.getIsin());
    allotment.setFromFactor(from);
    allotment.setToFactor(to);
    allotment.setCostAllocation(allocation);
    allotment.setTaxTreatmentDe(treatment);
    return allotment;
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
    String isin = isinBase + new ISINCheckDigit().calculate(isinBase);
    Security security = new Security(name, "CHF", assetClass, exchange, EX_DATE.minusYears(1), EX_DATE.plusYears(50),
        null, "SPIN", isin);
    security.setLeverageFactor(1);
    security.setCreatedBy(0);
    return security;
  }

  private static void assertViolation(org.assertj.core.api.ThrowableAssert.ThrowingCallable action, String key) {
    assertThatThrownBy(action).isInstanceOfSatisfying(DataViolationException.class,
        e -> assertThat(e.getDataViolation().getFirst().getMessageKey()).isEqualTo(key));
  }
}
