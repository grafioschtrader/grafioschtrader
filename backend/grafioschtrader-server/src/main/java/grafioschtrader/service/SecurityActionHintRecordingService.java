package grafioschtrader.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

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
import grafioschtrader.service.SecurityActionHintService.CaseReference;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Records ISIN changes from the cases an administrator has ticked in the work list. The lookup of a successor takes
 * several seconds, so every case becomes a background task of its own: one that fails leaves the others recorded and
 * keeps its reason. Only a case that is ready and continues with an ISIN change qualifies, because its values are
 * complete and undisputed. The ISIN changes that follow it can be ticked with it: each one becomes a case of the
 * successor once the step before it is recorded, and is then recorded if that case still has the values the
 * administrator has seen.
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
   * What the administrator has seen of a case, short enough for a task: the keys of the steps would not fit. The
   * revision stands for the values of all steps, because every change of the proposal raises it.
   */
  private record Seen(int revision, LocalDate firstStep, int steps) {

    private static Seen parse(String text) {
      String[] parts = text == null ? new String[0] : text.split("\\|");
      if (parts.length != 3) {
        throw SecurityActionHintService.changed();
      }
      return new Seen(Integer.parseInt(parts[0]), LocalDate.parse(parts[1]), Integer.parseInt(parts[2]));
    }

    private String format() {
      return revision + "|" + firstStep + "|" + steps;
    }

    private boolean isStill(SecurityActionHint hint, List<SecurityActionStep> recordable) {
      return hint.getRevision() == revision && recordable.size() >= steps
          && recordable.getFirst().actionDate().equals(firstStep);
    }
  }

  /**
   * Enqueues the recording of the chosen cases. A case that is already waiting or running is not enqueued again.
   *
   * @param requests the cases with the revision and the step the administrator has seen
   * @param user     the administrator
   * @return how many ISIN changes are being recorded and how many were left out with a case that has changed
   */
  public RecordStart start(Collection<RecordRequest> requests, User user) {
    int started = 0;
    int changed = 0;
    for (RecordRequest request : requests) {
      try {
        hintService.changeLocked(request.idHint(), (security, hint) -> {
          List<SecurityActionStep> steps = hintService.recordableSteps(hint, security);
          if (!Objects.equals(hint.getRevision(), request.revision()) || steps.size() < request.steps()
              || !steps.getFirst().key().equals(request.stepKey())) {
            throw SecurityActionHintService.changed();
          }
          enqueue(hint, steps.getFirst(), request.steps(), user);
        });
        started += request.steps();
      } catch (ResponseStatusException e) {
        changed += request.steps();
      }
    }
    return new RecordStart(started, changed);
  }

  private void enqueue(SecurityActionHint hint, SecurityActionStep first, int steps, User user) {
    Integer idHint = hint.getIdSecurityActionHint();
    if (!isPending(idHint)) {
      TaskDataChange task = new TaskDataChange(TASK_TYPE, TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(), idHint,
          ENTITY);
      task.setOldValueNumber(user.getIdUser().doubleValue());
      task.setOldValueString(new Seen(hint.getRevision(), first.actionDate(), steps).format());
      tasks.save(task);
    }
  }

  private boolean isPending(Integer idHint) {
    return List.of(ProgressStateType.PROG_WAITING, ProgressStateType.PROG_RUNNING).stream()
        .anyMatch(state -> tasks.existsByIdTaskAndEntityAndIdEntityAndProgressStateType(TASK_TYPE.getValue(), ENTITY,
            idHint, state.getValue()));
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
   * Records the ISIN change of a case on behalf of the administrator who has chosen it, and enqueues the one that
   * follows when it was chosen as well.
   *
   * @param idHint the case
   * @param idUser the administrator, null for a task that was created by hand
   * @param seen   the revision, the date of the step and the number of steps the administrator has seen
   * @throws TaskBackgroundException with the message key of the cause when nothing was recorded
   */
  public void run(Integer idHint, Integer idUser, String seen) throws TaskBackgroundException {
    User user = idUser == null ? null : users.findById(idUser).orElse(null);
    if (user == null || !UserAccessHelper.isAdmin(user)) {
      throw new TaskBackgroundException(FAILED_KEY, false);
    }
    SecurityContextHolder.getContext().setAuthentication(new UserAuthentication(user));
    try {
      recordStep(idHint, Seen.parse(seen), user);
    } catch (Exception e) {
      log.warn("The ISIN change of case {} was not recorded", idHint, e);
      throw new TaskBackgroundException(messageKeyOf(e), List.of(e.toString()), false);
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  private void recordStep(Integer idHint, Seen seen, User user) throws Exception {
    SecurityActionHint hint = hints.findById(idHint).orElseThrow(SecurityActionHintService::changed);
    Security old = securities.findById(hint.getIdSecuritycurrency()).orElseThrow(SecurityActionHintService::changed);
    List<SecurityActionStep> steps = hintService.recordableSteps(hint, old);
    if (!seen.isStill(hint, steps)) {
      throw SecurityActionHintService.changed();
    }
    SecurityActionStep step = steps.getFirst();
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
    SecurityAction recorded = recordIsinChange(action, new CaseReference(idHint, hint.getRevision(), step.key()), user);
    enqueueNext(recorded.getSecurityNew().getIdSecuritycurrency(), steps.subList(1, seen.steps()), user);
  }

  /**
   * Enqueues the ISIN change that follows a recorded one. The case of the successor may know more than the case it
   * comes from, for example a contradicting ratio or a spin-off in between. It then stays in the work list for a
   * decision.
   *
   * @param idSuccessor the instrument the recorded ISIN change leads to
   * @param chosen      the steps the administrator has chosen beyond the recorded one
   * @param user        the administrator
   */
  private void enqueueNext(Integer idSuccessor, List<SecurityActionStep> chosen, User user) {
    if (chosen.isEmpty()) {
      return;
    }
    try {
      Integer idHint = hints.findByIdSecuritycurrencyIn(List.of(idSuccessor)).stream().findFirst()
          .orElseThrow(SecurityActionHintService::changed).getIdSecurityActionHint();
      hintService.changeLocked(idHint, (security, hint) -> {
        List<SecurityActionStep> steps = hintService.recordableSteps(hint, security);
        if (!startsWith(steps, chosen)) {
          throw SecurityActionHintService.changed();
        }
        enqueue(hint, steps.getFirst(), chosen.size(), user);
      });
    } catch (RuntimeException e) {
      // The step before it is recorded, so its task has succeeded
      log.info("The ISIN change that follows for instrument {} waits for a decision: {}", idSuccessor, e.getMessage());
    }
  }

  private static boolean startsWith(List<SecurityActionStep> steps, List<SecurityActionStep> chosen) {
    return steps.size() >= chosen.size() && IntStream.range(0, chosen.size()).allMatch(i -> {
      SecurityActionStep step = steps.get(i);
      return step.key().equals(chosen.get(i).key()) && step.sameTerms(chosen.get(i))
          && Objects.equals(step.fractionPrice(), chosen.get(i).fractionPrice());
    });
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
