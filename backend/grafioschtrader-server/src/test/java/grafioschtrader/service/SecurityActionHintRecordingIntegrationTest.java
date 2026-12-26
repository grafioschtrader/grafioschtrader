package grafioschtrader.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;

import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ProgressStateType;
import grafioschtrader.dto.SecurityActionHintDtos.Draft;
import grafioschtrader.dto.SecurityActionHintDtos.HintRow;
import grafioschtrader.dto.SecurityActionHintDtos.RecordRequest;
import grafioschtrader.dto.SecurityActionHintDtos.RecordStart;
import grafioschtrader.dto.SecurityActionHintDtos.RecordableHint;
import grafioschtrader.dto.SecurityActionHintDtos.RecordingRun;
import grafioschtrader.dto.SecurityActionHintDtos.RecordingRunState;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.Tenant;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.service.SecurityActionHintService.PeerAnswer;
import grafioschtrader.task.exec.SecurityActionHintRecordTask;
import grafioschtrader.types.SecurityActionHintReason;
import grafioschtrader.types.SecurityActionHintState;
import grafioschtrader.types.SecurityActionQuestion;
import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpinOffTaxTreatmentDe;
import grafioschtrader.types.TaskTypeExtended;
import grafioschtrader.types.TenantKindType;

/** Recording of several cases in the background, from the choice of the administrator to the saved ISIN change. */
@GTIntegrationTestContext
class SecurityActionHintRecordingIntegrationTest extends SecurityActionHintTestBase {

  private static final byte TASK = TaskTypeExtended.SECURITY_ACTION_RECORD_ISIN_CHANGE.getValue();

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
    assertThat(offered.drafts()).extracting(Draft::isinNew).containsExactly(b.getIsin(), c.getIsin());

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
  @DisplayName("A chosen chain is recorded to its end, each step in the background task of its own case")
  void recordsWholeChain() throws Exception {
    peerStates(a, isinChange(a, b, STEP_1, 10, 1), isinChange(b, c, STEP_2, 3, 1),
        isinChange(c, d, LocalDate.now().plusDays(3), 1, 1));
    RecordableHint offered = recordableOf(a);
    assertThat(offered.drafts()).as("the step in the future is not offered").extracting(Draft::isinNew)
        .containsExactly(b.getIsin(), c.getIsin());

    assertThat(recordingService.start(List.of(request(offered, 2)), admin)).isEqualTo(new RecordStart(2, 0));
    task.doWork(tasksOf(a).getFirst());
    authenticate("ROLE_ADMIN");
    assertThat(rowRecording(b)).isEqualTo(new RecordingRun(RecordingRunState.WAITING, null));
    task.doWork(tasksOf(b).getFirst());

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

    task.doWork(tasksOf(a).getFirst());

    assertThat(actionsOf(a)).isEqualTo(1);
    assertThat(tasksOf(b)).isEmpty();
    assertThat(hintOf(b).getState()).isEqualTo(SecurityActionHintState.NEEDS_INPUT);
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
  @DisplayName("Neither a merger nor an ISIN change with contradicting terms is offered")
  void offersOnlyUndisputedIsinChanges() {
    peerStates(a, step(SecurityActionStepEvent.MERGER, STEP_1, a, b.getIsin(), b.getCurrency(), 2, 1, null));
    peerStates(c, isinChange(c, d, STEP_1, 5, 1), isinChange(c, d, STEP_1, 6, 1));
    assertThat(hintOf(a).getState()).isEqualTo(SecurityActionHintState.READY);
    assertThat(hintOf(c).getState()).isEqualTo(SecurityActionHintState.NEEDS_INPUT);
    assertThat(recordableOf(a)).isNull();
    assertThat(recordableOf(c)).isNull();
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
        offered.drafts().getFirst().stepKey(), steps);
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
