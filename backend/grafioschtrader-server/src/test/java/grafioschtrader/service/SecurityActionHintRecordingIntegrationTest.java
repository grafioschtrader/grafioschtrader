package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;

import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.dto.SecurityActionHintDtos.DraftAllotment;
import grafioschtrader.dto.SecurityActionHintDtos.HintRow;
import grafioschtrader.dto.SecurityActionHintDtos.RecordRequest;
import grafioschtrader.dto.SecurityActionHintDtos.RecordStart;
import grafioschtrader.dto.SecurityActionHintDtos.RecordableHint;
import grafioschtrader.dto.SecurityActionHintDtos.RecordableStep;
import grafioschtrader.dto.SecurityActionHintDtos.RecordingRun;
import grafioschtrader.dto.SecurityActionHintDtos.RecordingRunState;
import grafioschtrader.dto.SecurityActionHintDtos.TaxChoice;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.dto.SecurityActionStep.Allotment;
import grafioschtrader.dto.SecurityActionStep.GermanTax;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.Tenant;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.service.SecurityActionHintService.PeerAnswer;
import grafioschtrader.task.exec.SecurityActionHintRecordTask;
import grafioschtrader.types.MergerTaxTreatmentDe;
import grafioschtrader.types.SecurityActionHintReason;
import grafioschtrader.types.SecurityActionHintState;
import grafioschtrader.types.SecurityActionQuestion;
import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpinOffTaxTreatmentDe;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TenantKindType;
import grafioschtrader.types.TransactionType;

/** Recording of several cases in the background, from the choice of the administrator to the saved ISIN change. */
@GTIntegrationTestContext
class SecurityActionHintRecordingIntegrationTest extends SecurityActionHintTestBase {

  private static final byte TASK = TaskTypeExtended.SECURITY_ACTION_RECORD_STEP.getValue();

  @Autowired
  private SecurityActionHintRecordingService recordingService;
  @Autowired
  private SecurityActionHintRecordTask task;
  @Autowired
  private TaskDataChangeJpaRepository tasks;

  private User admin;

  @BeforeEach
  void createAdmin() {
    admin = inTransaction(() -> {
      Tenant tenant = new Tenant("Hint recording", "CHF", 0, TenantKindType.MAIN, false);
      em.persist(tenant);
      User user = new User("hint-recording@test.local", "unused", "Hint recording", "en", 0);
      user.setIdTenant(tenant.getId());
      em.persist(user);
      return user;
    });
    jdbc.update("INSERT INTO user_role (id_user, id_role) SELECT ?, id_role FROM role WHERE rolename = 'ROLE_ADMIN'",
        admin.getIdUser());
  }

  @AfterEach
  void deleteAdmin() {
    for (Security security : List.of(a, b, c, d)) {
      jdbc.update("DELETE FROM transaction WHERE id_securitycurrency = ?", security.getId());
      jdbc.update("UPDATE security SET id_tenant_private = NULL WHERE id_securitycurrency = ?", security.getId());
    }
    jdbc.update("DELETE FROM mail_send_recv WHERE id_user_from = ?", admin.getIdUser());
    jdbc.update("DELETE FROM task_data_change WHERE id_task = ? AND old_value_number = ?", TASK, admin.getIdUser());
    jdbc.update("DELETE FROM security_action WHERE created_by = ?", admin.getIdUser());
    for (String table : List.of("user_entity_change_count", "user_role", "user")) {
      jdbc.update("DELETE FROM " + table + " WHERE id_user = ?", admin.getIdUser());
    }
    jdbc.update("DELETE FROM tenant WHERE id_tenant = ?", admin.getIdTenant());
  }

  @Test
  @DisplayName("The chosen ISIN change is recorded for the administrator, its follow-up step waits for a decision")
  void recordsChosenStepOnly() throws Exception {
    peerStates(a, isinChange(a, b, STEP_1, 10, 1), isinChange(b, c, STEP_2, 1, 1));
    RecordableHint offered = recordableOf(a);
    assertThat(offered.steps()).extracting(step -> step.draft().isinNew()).containsExactly(b.getIsin(), c.getIsin());

    assertThat(recordingService.start(List.of(request(offered)), admin)).isEqualTo(new RecordStart(1, 0));
    // Choosing it twice does not enqueue it twice, and it is not offered while it waits
    recordingService.start(List.of(request(offered)), admin);
    assertThat(tasksOf(a)).hasSize(1);
    assertThat(recordableOf(a)).isNull();
    assertThat(rowRecording(a)).isEqualTo(new RecordingRun(RecordingRunState.WAITING, null));

    SecurityContextHolder.clearContext();
    task.doWork(tasksOf(a).getFirst());

    assertThat(jdbc.queryForMap(
        "SELECT isin_new, action_date, from_factor, to_factor, created_by FROM security_action WHERE isin_old = ?",
        a.getIsin())).containsEntry("isin_new", b.getIsin()).containsEntry("action_date", java.sql.Date.valueOf(STEP_1))
            .containsEntry("from_factor", 10).containsEntry("to_factor", 1)
            .containsEntry("created_by", admin.getIdUser());
    assertThat(hintOf(a).getState()).isEqualTo(SecurityActionHintState.RECORDED);
    assertThat(hintOf(b).getState()).isEqualTo(SecurityActionHintState.READY);
    assertThat(tasksOf(b)).isEmpty();
    assertThat(actionsOf(b)).isZero();
    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();

    // A mere change of the identifier is recorded without a ratio, as the form does it
    authenticate("ROLE_ADMIN");
    recordingService.start(List.of(request(recordableOf(b))), admin);
    task.doWork(tasksOf(b).getFirst());
    assertThat(jdbc.queryForObject(
        "SELECT COUNT(*) FROM security_action WHERE isin_old = ? AND from_factor IS NULL AND to_factor IS NULL",
        Integer.class, b.getIsin())).isEqualTo(1);
  }

  @Test
  @DisplayName("A chosen chain is recorded to its end by one background task")
  void recordsWholeChain() throws Exception {
    peerStates(a, isinChange(a, b, STEP_1, 10, 1), isinChange(b, c, STEP_2, 3, 1),
        isinChange(c, d, LocalDate.now().plusDays(3), 1, 1));
    RecordableHint offered = recordableOf(a);
    assertThat(offered.steps()).as("the step in the future is not offered").extracting(step -> step.draft().isinNew())
        .containsExactly(b.getIsin(), c.getIsin());

    assertThat(recordingService.start(List.of(request(offered, 2)), admin)).isEqualTo(new RecordStart(2, 0));
    assertThat(hintService.readProposal(hintOf(a)).chosen().steps()).hasSize(2);
    task.doWork(tasksOf(a).getFirst());
    assertThat(hintService.readProposal(hintOf(a)).chosen()).as("nothing is left to record").isNull();

    assertThat(jdbc.queryForMap(
        "SELECT isin_new, action_date, from_factor, created_by FROM security_action" + " WHERE isin_old = ?",
        b.getIsin())).containsEntry("isin_new", c.getIsin()).containsEntry("action_date", java.sql.Date.valueOf(STEP_2))
            .containsEntry("from_factor", 3).containsEntry("created_by", admin.getIdUser());
    assertThat(actionsOf(a)).isEqualTo(1);
    assertThat(actionsOf(c)).isZero();
    assertThat(tasksOf(c)).isEmpty();
  }

  @Test
  @DisplayName("A chain stops at a step for which the case of the successor knows other terms than were seen")
  void chainStopsAtContradiction() throws Exception {
    peerStates(b, isinChange(b, c, STEP_2, 4, 1));
    hintService.takeOverPeerSteps(a.getId(), List.of(new PeerAnswer("other.example", Set.of(a.getIsin()),
        List.of(isinChange(a, b, STEP_1, 10, 1), isinChange(b, c, STEP_2, 3, 1)))));
    recordingService.start(List.of(request(recordableOf(a), 2)), admin);

    assertRefused(a, "gt.security.action.hint.changed");

    assertThat(actionsOf(a)).isEqualTo(1);
    assertThat(actionsOf(b)).isZero();
    assertThat(hintOf(b).getState()).isEqualTo(SecurityActionHintState.NEEDS_INPUT);
    authenticate("ROLE_ADMIN");
    assertThat(rowRecording(b)).as("the reason is told where the run has stopped")
        .isEqualTo(new RecordingRun(RecordingRunState.FAILED, "gt.security.action.hint.changed"));
  }

  @Test
  @DisplayName("A spin-off recorded after the ISIN change blocks it until the spin-off is deleted")
  void laterSpinOffBlocks() {
    Integer idSpinOff = spinOff(a, d, STEP_2);
    peerStates(a, isinChange(a, b, STEP_1, 8, 1));

    assertThat(recordableOf(a)).isNull();
    assertThat(hintOf(a).getState()).isEqualTo(SecurityActionHintState.NEEDS_INPUT);
    assertThat(resource.getHint(hintOf(a).getId()).questions()).containsExactly(SecurityActionQuestion.LATER_SPIN_OFF);
    assertThat(rowOf(a).blockingSpinOff()).isEqualTo(STEP_2);

    resource.deleteSecurityAction(idSpinOff);
    assertThat(rowOf(a).blockingSpinOff()).isNull();
    assertThat(recordableOf(a)).isNotNull();

    // On the day of the ISIN change the position of the day before is entitled, so the spin-off stays where it is
    spinOff(a, d, STEP_1);
    assertThat(recordableOf(a)).isNotNull();
  }

  private Integer spinOff(Security parent, Security child, LocalDate exDate) {
    return inTransaction(() -> {
      SecurityAction action = new SecurityAction();
      action.setActionType(SecurityActionType.SPIN_OFF);
      action.setSecurityOld(em.find(Security.class, parent.getId()));
      action.setIsinOld(parent.getIsin());
      action.setActionDate(exDate);
      action.setCreatedBy(admin.getIdUser());
      action.setCreationTime(LocalDateTime.now());
      SecurityActionAllotment allotment = new SecurityActionAllotment();
      allotment.setSecurityNew(em.find(Security.class, child.getId()));
      allotment.setIsinNew(child.getIsin());
      allotment.setFromFactor(3);
      allotment.setToFactor(1);
      allotment.setCostAllocation(0.2);
      allotment.setTaxTreatmentDe(SpinOffTaxTreatmentDe.UNDETERMINED);
      action.addAllotment(allotment);
      em.persist(action);
      return action.getIdSecurityAction();
    });
  }

  @Test
  @DisplayName("A case that has changed since it was seen is left out, before as well as after it was enqueued")
  void changedCaseIsNotRecorded() {
    peerStates(a, isinChange(a, b, STEP_1, 10, 1));
    peerStates(c, isinChange(c, d, STEP_1, 5, 1));
    RecordRequest seenA = request(recordableOf(a));
    RecordRequest seenC = request(recordableOf(c));
    hintService.decide(seenC.idHint(), seenC.revision(), SecurityActionHintReason.WRONG_HINT);

    assertThat(recordingService.start(List.of(seenA, seenC), admin)).isEqualTo(new RecordStart(1, 1));
    assertThat(tasksOf(c)).isEmpty();

    // Another peer contradicts the ratio while the case waits for its turn
    hintService.takeOverPeerSteps(a.getId(),
        List.of(new PeerAnswer("other.example", Set.of(a.getIsin()), List.of(isinChange(a, b, STEP_1, 20, 1)))));
    TaskDataChange waiting = tasksOf(a).getFirst();
    assertThatThrownBy(() -> task.doWork(waiting)).isInstanceOfSatisfying(TaskBackgroundException.class,
        e -> assertThat(e.getErrorMessagesKey()).isEqualTo("gt.security.action.hint.changed"));
    assertThat(actionsOf(a) + actionsOf(c)).isZero();

    waiting.setProgressStateType(ProgressStateType.PROG_FAILED);
    waiting.setFailedMessageCode("gt.security.action.hint.changed");
    tasks.save(waiting);
    authenticate("ROLE_ADMIN");
    assertThat(rowRecording(a))
        .isEqualTo(new RecordingRun(RecordingRunState.FAILED, "gt.security.action.hint.changed"));
  }

  @Test
  @DisplayName("A fraction price that is stated after the choice ends the run, although it contradicts nothing")
  void laterFractionPriceStops() {
    peerStates(a, isinChange(a, b, STEP_1, 10, 1));
    recordingService.start(List.of(request(recordableOf(a))), admin);
    SecurityActionStep terms = isinChange(a, b, STEP_1, 10, 1);
    hintService.takeOverPeerSteps(a.getId(),
        List.of(new PeerAnswer("other.example", Set.of(a.getIsin()),
            List.of(new SecurityActionStep(terms.event(), STEP_1, terms.isinOld(), terms.currencyOld(), terms.isinNew(),
                terms.currencyNew(), 10, 1, 12.5, null, List.of(), List.of())))));
    assertThat(hintOf(a).getState()).isEqualTo(SecurityActionHintState.READY);
    assertRefused(a, "gt.security.action.hint.changed");
    assertThat(actionsOf(a)).isZero();
  }

  @Test
  @DisplayName("A task in the format of an earlier version records its ISIN changes and nothing else")
  void taskOfEarlierVersion() throws Exception {
    peerStates(a, isinChange(a, b, STEP_1, 10, 1), spinOffStep(b, STEP_2, target(c, 4, 1, 0.2)));
    TaskDataChange old = new TaskDataChange(TaskTypeExtended.SECURITY_ACTION_RECORD_STEP,
        TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(), hintOf(a).getId(), "SecurityActionHint");
    old.setOldValueNumber(admin.getIdUser().doubleValue());
    old.setOldValueString(hintOf(a).getRevision() + "|" + STEP_1 + "|2");
    assertThatThrownBy(() -> task.doWork(old)).isInstanceOf(TaskBackgroundException.class);
    assertThat(actionsOf(a)).isZero();
    old.setOldValueString(hintOf(a).getRevision() + "|" + STEP_1 + "|1");
    task.doWork(old);
    assertThat(actionsOf(a)).isEqualTo(1);
    assertThat(actionsOf(b)).isZero();
  }

  @Test
  @DisplayName("Two spin-offs of a successor are recorded with it; after a failure a new run records only the rest")
  void recordsSpinOffsOfSuccessor() throws Exception {
    Integer idHolder = holder(a, STEP_1.minusYears(1));
    peerStates(a, isinChange(a, b, STEP_1, 8, 1), spinOffStep(b, STEP_2, target(c, 3, 1, 0.2)),
        spinOffStep(b, STEP_3, target(d, 4, 1, 0.3)));
    RecordableHint offered = recordableOf(a);
    assertThat(offered.steps()).extracting(step -> step.draft().actionType())
        .containsExactly(SecurityActionType.ISIN_CHANGE, SecurityActionType.SPIN_OFF, SecurityActionType.SPIN_OFF);
    assertThat(offered.steps()).extracting(RecordableStep::holders).containsExactly(1, 1, 1);
    assertThat(offered.steps()).extracting(RecordableStep::concerned).containsExactly(1, null, null);
    assertThat(offered.steps()).extracting(RecordableStep::provisional).containsExactly(false, true, true);

    // The target of the second spin-off cannot be used when its turn comes
    recordingService.start(List.of(withTaxes(offered, c, d)), admin);
    change(d, security -> security.setIdTenantPrivate(admin.getIdTenant()));
    assertThatThrownBy(() -> task.doWork(tasksOf(a).getFirst())).isInstanceOf(TaskBackgroundException.class);
    assertThat(actionsOf(a)).isEqualTo(1);
    assertThat(actionsOf(b)).isEqualTo(1);
    assertThat(messagesTo(idHolder)).singleElement().asString().contains(b.getIsin(), c.getIsin())
        .doesNotContain(d.getIsin());

    change(d, security -> security.setIdTenantPrivate(null));
    authenticate("ROLE_ADMIN");
    assertThat(rowRecording(b).state()).isEqualTo(RecordingRunState.FAILED);
    recordingService.start(List.of(withTaxes(recordableOf(b), d)), admin);
    task.doWork(tasksOf(b).getFirst());
    assertThat(actionsOf(b)).isEqualTo(2);
    assertThat(messagesTo(idHolder)).hasSize(2).last().asString().contains(d.getIsin()).doesNotContain(c.getIsin());
  }

  @Test
  @DisplayName("Every target of a spin-off keeps the tax treatment that was chosen for it, and none may be missing")
  void taxTreatmentPerTarget() throws Exception {
    peerStates(a, spinOffStep(a, STEP_1, target(b, 1, 1, 0.1), target(c, 1, 1, 0.2), target(d, 20, 1, 0.3)));
    RecordableHint offered = recordableOf(a);
    String key = offered.steps().getFirst().draft().stepKey();
    List<TaxChoice> chosen = List.of(tax(key, b, SpinOffTaxTreatmentDe.TAXABLE_DISTRIBUTION, null),
        tax(key, c, SpinOffTaxTreatmentDe.COST_SPLIT, 0.25), tax(key, d, SpinOffTaxTreatmentDe.COST_SPLIT, null));
    assertThatThrownBy(() -> recordingService.start(List.of(withTaxes(offered, chosen.subList(0, 2))), admin))
        .isInstanceOf(DataViolationException.class);
    assertThat(tasksOf(a)).isEmpty();

    recordingService.start(List.of(withTaxes(offered, chosen)), admin);
    task.doWork(tasksOf(a).getFirst());
    assertThat(jdbc.query(
        """
            SELECT l.isin_new, l.tax_treatment_de, l.cost_allocation_de FROM security_action_allotment l
            JOIN security_action s ON s.id_security_action = l.id_security_action WHERE s.isin_old = ? ORDER BY l.isin_new""",
        (row, _) -> row.getString(1) + " " + row.getInt(2) + " " + row.getObject(3), a.getIsin()))
            .containsExactly(b.getIsin() + " 2 null", c.getIsin() + " 1 0.25", d.getIsin() + " 1 null");
  }

  @Test
  @DisplayName("Peers that agree on a tax treatment fill it in, two that differ leave it to the administrator")
  void taxTreatmentOfPeers() {
    hintService.takeOverPeerSteps(a.getId(),
        List.of(stating("one.example", SpinOffTaxTreatmentDe.COST_SPLIT, SpinOffTaxTreatmentDe.COST_SPLIT),
            stating("two.example", SpinOffTaxTreatmentDe.COST_SPLIT, SpinOffTaxTreatmentDe.TAXABLE_DISTRIBUTION),
            stating("silent.example", null, null)));
    assertThat(hintOf(a).getState()).as("another assessment does not contradict the terms")
        .isEqualTo(SecurityActionHintState.READY);
    assertThat(recordableOf(a).steps().getFirst().draft().allotments()).extracting(DraftAllotment::taxTreatmentDe)
        .containsExactly(SpinOffTaxTreatmentDe.COST_SPLIT, null);

    // The later answer of an instance replaces its earlier one
    hintService.takeOverPeerSteps(a.getId(),
        List.of(stating("two.example", SpinOffTaxTreatmentDe.COST_SPLIT, SpinOffTaxTreatmentDe.COST_SPLIT)));
    assertThat(recordableOf(a).steps().getFirst().draft().allotments()).extracting(DraftAllotment::taxTreatmentDe)
        .containsOnly(SpinOffTaxTreatmentDe.COST_SPLIT);
  }

  private PeerAnswer stating(String domain, SpinOffTaxTreatmentDe first, SpinOffTaxTreatmentDe second) {
    return new PeerAnswer(domain, Set.of(a.getIsin()),
        List.of(spinOffStep(a, STEP_1, stated(target(b, 1, 1, 0.1), first), stated(target(c, 1, 1, 0.2), second))));
  }

  private static Allotment stated(Allotment target, SpinOffTaxTreatmentDe treatment) {
    return new Allotment(target.isinNew(), target.currencyNew(), target.fromFactor(), target.toFactor(),
        target.costAllocation(), treatment == null ? List.of() : List.of(new GermanTax(null, treatment, null)));
  }

  @Test
  @DisplayName("A merger with shares and cash continues at its successor, one in cash only ends the chain")
  void recordsMergers() throws Exception {
    peerStates(a, step(SecurityActionStepEvent.MERGER, STEP_1, a, b.getIsin(), b.getCurrency(), 1250, 97, 26.79),
        step(SecurityActionStepEvent.MERGER, STEP_2, b, null, null, null, null, 29.4));
    RecordableHint offered = recordableOf(a);
    recordingService.start(List.of(request(offered, 2)), admin);
    task.doWork(tasksOf(a).getFirst());
    assertThat(jdbc.queryForMap("""
        SELECT from_factor, to_factor, cash_amount, merger_tax_treatment_de FROM security_action
        WHERE isin_old = ?""", a.getIsin())).containsEntry("from_factor", 1250).containsEntry("to_factor", 97)
        .containsEntry("cash_amount", 26.79)
        .satisfies(row -> assertThat(((Number) row.get("merger_tax_treatment_de")).byteValue())
            .isEqualTo(MergerTaxTreatmentDe.UNDETERMINED.getValue()));
    assertThat(jdbc.queryForMap(
        "SELECT isin_new, cash_amount, merger_tax_treatment_de FROM security_action WHERE isin_old = ?", b.getIsin()))
            .containsEntry("isin_new", null).containsEntry("cash_amount", 29.4)
            .containsEntry("merger_tax_treatment_de", null);
  }

  @Test
  @DisplayName("Neither contradicting terms, a split nor a private successor is offered")
  void offersOnlyUndisputedSteps() {
    peerStates(c, isinChange(c, d, STEP_1, 5, 1), isinChange(c, d, STEP_1, 6, 1));
    assertThat(hintOf(c).getState()).isEqualTo(SecurityActionHintState.NEEDS_INPUT);
    assertThat(recordableOf(c)).isNull();

    peerStates(a, isinChange(a, b, STEP_1, 5, 1),
        step(SecurityActionStepEvent.SPLIT, STEP_2, b, null, null, 1, 2, null));
    assertThat(recordableOf(a).steps()).hasSize(1);
    change(b, security -> security.setIdTenantPrivate(admin.getIdTenant()));
    assertThat(recordableOf(a)).isNull();
  }

  private void assertRefused(Security security, String messageKey) {
    assertThatThrownBy(() -> task.doWork(tasksOf(security).getFirst())).isInstanceOfSatisfying(
        TaskBackgroundException.class, e -> assertThat(e.getErrorMessagesKey()).isEqualTo(messageKey));
  }

  private static SecurityActionStep spinOffStep(Security parent, LocalDate exDate, Allotment... targets) {
    return step(SecurityActionStepEvent.SPIN_OFF, exDate, parent, null, null, null, null, null, targets);
  }

  private static Allotment target(Security child, int from, int to, double share) {
    return new Allotment(child.getIsin(), child.getCurrency(), from, to, share);
  }

  private static TaxChoice tax(String stepKey, Security child, SpinOffTaxTreatmentDe treatment, Double share) {
    return new TaxChoice(stepKey, child.getIsin(), child.getCurrency(), treatment, share);
  }

  /** Chooses all steps, with an undetermined tax treatment for these targets. */
  private static RecordRequest withTaxes(RecordableHint offered, Security... targets) {
    return withTaxes(offered, offered.steps().stream().map(RecordableStep::draft).flatMap(draft -> Arrays
        .stream(targets).map(child -> tax(draft.stepKey(), child, SpinOffTaxTreatmentDe.UNDETERMINED, null))).toList());
  }

  private static RecordRequest withTaxes(RecordableHint offered, List<TaxChoice> taxes) {
    return new RecordRequest(offered.hint().idSecurityActionHint(), offered.hint().revision(),
        offered.steps().getFirst().draft().stepKey(), offered.steps().size(), taxes);
  }

  /** Lets a tenant of the test data hold 96 units, which the deletion of the instrument removes again. */
  private Integer holder(Security security, LocalDate since) {
    Map<String, Object> account = jdbc.queryForMap("""
        SELECT p.id_tenant, u.id_user, s.id_securitycash_account id_security_account,
          (SELECT MIN(c.id_securitycash_account) FROM securitycashaccount c
           WHERE c.id_portfolio = p.id_portfolio AND c.dtype = 'C') id_cash_account
        FROM securitycashaccount s JOIN portfolio p ON p.id_portfolio = s.id_portfolio
        JOIN user u ON u.id_tenant = p.id_tenant WHERE s.dtype = 'S' ORDER BY s.id_securitycash_account LIMIT 1""");
    jdbc.update("""
        INSERT INTO transaction (id_cash_account, id_security_account, id_securitycurrency, id_tenant, units,
          transaction_time, tt_date, quotation, transaction_type, cashaccount_amount)
        VALUES (?, ?, ?, ?, 96, ?, ?, 10, ?, -960)""", account.get("id_cash_account"),
        account.get("id_security_account"), security.getId(), account.get("id_tenant"), since.atTime(10, 0), since,
        TransactionType.ACCUMULATE.getValue());
    return (Integer) account.get("id_user");
  }

  private List<String> messagesTo(Integer idUser) {
    return jdbc.queryForList("""
        SELECT message FROM mail_send_recv WHERE id_user_from = ? AND id_user_to = ? AND send_recv = 'R'
        ORDER BY id_mail_send_recv""", String.class, admin.getIdUser(), idUser);
  }

  private void peerStates(Security security, SecurityActionStep... steps) {
    hintService.takeOverPeerSteps(security.getId(),
        List.of(new PeerAnswer("peer.example", Set.of(security.getIsin()), Arrays.asList(steps))));
  }

  private RecordableHint recordableOf(Security security) {
    return resource.getRecordableHints().stream()
        .filter(offered -> offered.hint().idSecuritycurrency().equals(security.getId())).findFirst().orElse(null);
  }

  private static RecordRequest request(RecordableHint offered) {
    return request(offered, 1);
  }

  private static RecordRequest request(RecordableHint offered, int steps) {
    return new RecordRequest(offered.hint().idSecurityActionHint(), offered.hint().revision(),
        offered.steps().getFirst().draft().stepKey(), steps, List.of());
  }

  private HintRow rowOf(Security security) {
    return resource.getHints(null, security.getId(), 0, 10).hints().getFirst();
  }

  private RecordingRun rowRecording(Security security) {
    return rowOf(security).recording();
  }

  private List<TaskDataChange> tasksOf(Security security) {
    Integer idHint = hintOf(security).getId();
    return tasks.findAll().stream().filter(t -> t.getTaskAsId() == TASK && idHint.equals(t.getIdEntity())).toList();
  }

  private int actionsOf(Security security) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM security_action WHERE isin_old = ?", Integer.class,
        security.getIsin());
  }
}
