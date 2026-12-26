package grafioschtrader.service;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolation;
import grafiosch.exceptions.DataViolationException;
import grafiosch.exceptions.TaskBackgroundException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.repository.UserJpaRepository;
import grafiosch.security.UserAuthentication;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.dto.SecurityActionHintDtos.RecordRequest;
import grafioschtrader.dto.SecurityActionHintDtos.RecordStart;
import grafioschtrader.dto.SecurityActionHintDtos.RecordingRun;
import grafioschtrader.dto.SecurityActionHintDtos.RecordingRunState;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.instrument.lookup.SuccessorSecurityProposer;
import grafioschtrader.repository.SecurityActionHintJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.service.SecurityActionChainService.Evaluation;
import grafioschtrader.service.SecurityActionHintService.CaseReference;
import grafioschtrader.types.SecurityActionHintState;
import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Records ISIN changes from the cases an administrator has ticked in the work list. The lookup of a successor takes
 * several seconds, so every case becomes a background task of its own: one that fails leaves the others recorded and
 * keeps its reason. Only a case that is ready and continues with an ISIN change qualifies, because its values are
 * complete and undisputed. A further step of the same chain becomes a case of the successor and is not recorded unseen.
 */
@Service
public class SecurityActionHintRecordingService {

  private static final Logger log = LoggerFactory.getLogger(SecurityActionHintRecordingService.class);

  private static final TaskTypeExtended TASK_TYPE = TaskTypeExtended.SECURITY_ACTION_RECORD_ISIN_CHANGE;
  private static final String ENTITY = SecurityActionHint.class.getSimpleName();
  private static final String FAILED_KEY = "gt.security.action.hint.record.failed";
  /** Width of the column with the message key of a failed task. */
  private static final int MAX_MESSAGE_KEY = 40;

  private final SecurityActionHintJpaRepository hints;
  private final SecurityJpaRepository securities;
  private final SecurityActionHintService hintService;
  private final SecurityActionService actionService;
  private final SuccessorSecurityProposer successorProposer;
  private final TaskDataChangeJpaRepository tasks;
  private final UserJpaRepository users;

  public SecurityActionHintRecordingService(SecurityActionHintJpaRepository hints, SecurityJpaRepository securities,
      SecurityActionHintService hintService, SecurityActionService actionService,
      SuccessorSecurityProposer successorProposer, TaskDataChangeJpaRepository tasks, UserJpaRepository users) {
    this.hints = hints;
    this.securities = securities;
    this.hintService = hintService;
    this.actionService = actionService;
    this.successorProposer = successorProposer;
    this.tasks = tasks;
    this.users = users;
  }

  /**
   * The step of a case that can be recorded without a form.
   *
   * @param evaluation the current evaluation of the case
   * @return the next step when the case is ready and it is an ISIN change, empty otherwise
   */
  static Optional<SecurityActionStep> recordableStep(Evaluation evaluation) {
    return evaluation.state() != SecurityActionHintState.READY || evaluation.next().size() != 1 ? Optional.empty()
        : evaluation.next().stream().filter(step -> step.event() == SecurityActionStepEvent.ISIN_CHANGE).findFirst();
  }

  /**
   * Enqueues the recording of the chosen cases. A case that is already waiting or running is not enqueued again.
   *
   * @param requests the cases with the revision and the step the administrator has seen
   * @param user     the administrator
   * @return how many are being recorded and how many have changed and were left out
   */
  public RecordStart start(Collection<RecordRequest> requests, User user) {
    int changed = 0;
    for (RecordRequest request : requests) {
      try {
        hintService.changeLocked(request.idHint(), (security, hint) -> enqueue(security, hint, request, user));
      } catch (ResponseStatusException e) {
        changed++;
      }
    }
    return new RecordStart(requests.size() - changed, changed);
  }

  private void enqueue(Security security, SecurityActionHint hint, RecordRequest request, User user) {
    SecurityActionStep step = recordableStep(hintService.evaluate(hint, security))
        .filter(next -> next.key().equals(request.stepKey()) && Objects.equals(hint.getRevision(), request.revision()))
        .orElseThrow(SecurityActionHintService::changed);
    if (!isPending(request.idHint())) {
      TaskDataChange task = new TaskDataChange(TASK_TYPE, TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(),
          request.idHint(), ENTITY);
      task.setOldValueNumber(user.getIdUser().doubleValue());
      task.setOldValueString(seen(hint, step));
      tasks.save(task);
    }
  }

  private boolean isPending(Integer idHint) {
    return List.of(ProgressStateType.PROG_WAITING, ProgressStateType.PROG_RUNNING).stream()
        .anyMatch(state -> tasks.existsByIdTaskAndEntityAndIdEntityAndProgressStateType(TASK_TYPE.getValue(), ENTITY,
            idHint, state.getValue()));
  }

  /** What the administrator has seen, short enough for the task: the key of the step would not fit. */
  private static String seen(SecurityActionHint hint, SecurityActionStep step) {
    return hint.getRevision() + "|" + step.actionDate();
  }

  /**
   * The state of the latest recording of each case.
   *
   * @param idHints the cases
   * @return the state by case; a case without a recording or with a finished one is missing
   */
  public Map<Integer, RecordingRun> unfinishedRuns(Collection<Integer> idHints) {
    return idHints.isEmpty() ? Map.of()
        : tasks.findLatestPerEntity(TASK_TYPE.getValue(), ENTITY, idHints).stream()
            .filter(task -> task.getProgressStateType() != ProgressStateType.PROG_PROCESSED)
            .collect(Collectors.toMap(TaskDataChange::getIdEntity, SecurityActionHintRecordingService::toRun));
  }

  private static RecordingRun toRun(TaskDataChange task) {
    return switch (task.getProgressStateType()) {
    case PROG_WAITING -> new RecordingRun(RecordingRunState.WAITING, null);
    case PROG_RUNNING -> new RecordingRun(RecordingRunState.RUNNING, null);
    default -> new RecordingRun(RecordingRunState.FAILED,
        task.getFailedMessageCode() == null ? FAILED_KEY : task.getFailedMessageCode());
    };
  }

  /**
   * Records the ISIN change of a case on behalf of the administrator who has chosen it.
   *
   * @param idHint the case
   * @param idUser the administrator, null for a task that was created by hand
   * @param seen   the revision and the date of the step the administrator has seen
   * @throws TaskBackgroundException with the message key of the cause when nothing was recorded
   */
  public void run(Integer idHint, Integer idUser, String seen) throws TaskBackgroundException {
    User user = idUser == null ? null : users.findById(idUser).orElse(null);
    if (user == null || !UserAccessHelper.isAdmin(user)) {
      throw new TaskBackgroundException(FAILED_KEY, false);
    }
    SecurityContextHolder.getContext().setAuthentication(new UserAuthentication(user));
    try {
      recordStep(idHint, seen, user);
    } catch (Exception e) {
      log.warn("The ISIN change of case {} was not recorded", idHint, e);
      throw new TaskBackgroundException(messageKeyOf(e), List.of(e.toString()), false);
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  private void recordStep(Integer idHint, String seen, User user) throws Exception {
    SecurityActionHint hint = hints.findById(idHint).orElseThrow(SecurityActionHintService::changed);
    Security old = securities.findById(hint.getIdSecuritycurrency()).orElseThrow(SecurityActionHintService::changed);
    SecurityActionStep step = recordableStep(hintService.evaluate(hint, old)).filter(s -> seen(hint, s).equals(seen))
        .orElseThrow(SecurityActionHintService::changed);
    SecurityAction action = new SecurityAction();
    action.setActionType(SecurityActionType.ISIN_CHANGE);
    action.setSecurityOld(old);
    action.setIsinOld(old.getIsin());
    action.setIsinNew(step.isinNew());
    action.setActionDate(step.actionDate());
    if (!step.changesOnlyIdentifier()) {
      action.setFromFactor(step.fromFactor());
      action.setToFactor(step.toFactor());
    }
    action.setFractionPrice(step.fractionPrice());
    recordIsinChange(action, new CaseReference(idHint, hint.getRevision(), step.key()), user);
  }

  /**
   * Records an ISIN change. The successor is looked up before the transaction that saves it, because the lookup can
   * take several seconds.
   *
   * @param action    the ISIN change
   * @param reference the case it settles, null without one
   * @param user      the administrator
   * @return the saved ISIN change
   * @throws Exception when the ISIN change is refused or its successor cannot be saved
   */
  public SecurityAction recordIsinChange(SecurityAction action, CaseReference reference, User user) throws Exception {
    Security old = actionService.resolveOldSecurity(action);
    Integer idOld = old.getIdSecuritycurrency();
    Optional<Security> successor = successorProposer.propose(old, action, user.createAndGetJavaLocale());
    return reference == null ? actionService.createSecurityAction(action, idOld, successor)
        : hintService.recordFromCase(reference, idOld,
            () -> actionService.createSecurityAction(action, idOld, successor));
  }

  /** A task keeps only a short message key and no values for it, everything else is told in general terms. */
  private static String messageKeyOf(Exception e) {
    String key = null;
    if (e instanceof ResponseStatusException conflict) {
      key = conflict.getReason();
    } else if (e instanceof DataViolationException violation && !violation.getDataViolation().isEmpty()) {
      DataViolation first = violation.getDataViolation().getFirst();
      key = first.getData() == null ? first.getMessageKey() : null;
    }
    return key == null || key.length() > MAX_MESSAGE_KEY ? FAILED_KEY : key;
  }
}
