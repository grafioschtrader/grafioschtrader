package grafioschtrader.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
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
import grafioschtrader.dto.SecurityActionProposal.Choice;
import grafioschtrader.dto.SecurityActionProposal.ChosenStep;
import grafioschtrader.dto.SecurityActionProposal.ChosenTax;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.repository.SecurityActionHintJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.service.SecurityActionChainService.Evaluation;
import grafioschtrader.service.SecurityActionHintService.CaseReference;
import grafioschtrader.service.SecurityActionNotifier.RecordedNotice;
import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Records security actions from the cases an administrator has ticked in the work list. Only steps whose values are
 * complete and undisputed qualify, see {@link SecurityActionChainService#consecutiveSteps}. The confirmed terms are
 * stored with the case. One background task per case records its chosen steps one after the other, each in a
 * transaction of its own, because the lookup of a successor takes several seconds. Before each step the statements of
 * the sources are compared with the confirmed terms, and any difference ends the run. The steps before it stay
 * recorded, the reason is kept with the case of the instrument where the run stopped, and a new run continues there.
 */
@Service
public class SecurityActionHintRecordingService {

  private static final Logger log = LoggerFactory.getLogger(SecurityActionHintRecordingService.class);

  private static final TaskTypeExtended TASK_TYPE = TaskTypeExtended.SECURITY_ACTION_RECORD_STEP;
  private static final String ENTITY = SecurityActionHint.class.getSimpleName();
  private static final String FAILED_KEY = "gt.security.action.hint.record.failed";
  /** Width of the column with the message key of a failed task. */
  private static final int MAX_MESSAGE_KEY = 40;

  private final SecurityActionHintJpaRepository hints;
  private final SecurityJpaRepository securities;
  private final SecurityActionHintService hintService;
  private final SecurityActionChainService chain;
  private final SecurityActionRecorder recorder;
  private final SecurityActionNotifier notifier;
  private final TaskDataChangeJpaRepository tasks;
  private final UserJpaRepository users;

  public SecurityActionHintRecordingService(SecurityActionHintJpaRepository hints, SecurityJpaRepository securities,
      SecurityActionHintService hintService, SecurityActionChainService chain, SecurityActionRecorder recorder,
      SecurityActionNotifier notifier, TaskDataChangeJpaRepository tasks, UserJpaRepository users) {
    this.hints = hints;
    this.securities = securities;
    this.hintService = hintService;
    this.chain = chain;
    this.recorder = recorder;
    this.notifier = notifier;
    this.tasks = tasks;
    this.users = users;
  }

  // ---- choice

  /**
   * Stores the chosen steps with their cases and enqueues the recording. Nothing is enqueued when a chosen spin-off
   * lacks the tax treatment of a target. A case that is already waiting or running keeps its choice.
   *
   * @param requests the cases with the revision and the steps the administrator has seen
   * @param user     the administrator
   * @return how many steps are being recorded and how many were left out with a case that has changed
   * @throws DataViolationException when the distribution of a chosen spin-off is incomplete
   */
  public RecordStart start(Collection<RecordRequest> requests, User user) {
    for (RecordRequest request : requests) {
      hints.findById(request.idHint())
          .ifPresent(hint -> choose(hint, securities.findById(hint.getIdSecuritycurrency()).orElseThrow(), request)
              .ifPresent(SecurityActionHintRecordingService::requireDistribution));
    }
    int started = 0;
    int changed = 0;
    for (RecordRequest request : requests) {
      try {
        hintService.changeLocked(request.idHint(), (security, hint) -> {
          Choice choice = choose(hint, security, request).orElseThrow(SecurityActionHintService::changed);
          requireDistribution(choice);
          if (!isPending(hint.getIdSecurityActionHint())) {
            hintService.storeChoice(hint, choice);
            enqueue(hint, user);
          }
        });
        started += request.steps();
      } catch (ResponseStatusException e) {
        changed += request.steps();
      }
    }
    return new RecordStart(started, changed);
  }

  /** The steps of a request with their present terms, empty when the case is no longer the one that was seen. */
  private Optional<Choice> choose(SecurityActionHint hint, Security security, RecordRequest request) {
    List<SecurityActionStep> steps = hintService.recordableSteps(hint, security);
    if (!Objects.equals(hint.getRevision(), request.revision()) || steps.size() < request.steps()
        || !steps.getFirst().key().equals(request.stepKey())) {
      return Optional.empty();
    }
    return Optional.of(new Choice(hint.getRevision(),
        steps.subList(0, request.steps()).stream().map(step -> toChosen(step, request)).toList(), null));
  }

  private static ChosenStep toChosen(SecurityActionStep step, RecordRequest request) {
    return new ChosenStep(step.termsOnly(), step.event() != SecurityActionStepEvent.SPIN_OFF ? List.of()
        : request.taxes().stream().filter(tax -> tax.stepKey().equals(step.key()))
            .map(tax -> new ChosenTax(tax.isinNew(), tax.currencyNew(), tax.taxTreatmentDe(), tax.costAllocationDe()))
            .toList());
  }

  private static void requireDistribution(Choice choice) {
    choice.steps().stream().filter(step -> step.terms().event() == SecurityActionStepEvent.SPIN_OFF)
        .forEach(step -> SpinOffActionService.validateDistribution(toAllotments(step)));
  }

  private void enqueue(SecurityActionHint hint, User user) {
    TaskDataChange task = new TaskDataChange(TASK_TYPE, TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now(),
        hint.getIdSecurityActionHint(), ENTITY);
    task.setOldValueNumber(user.getIdUser().doubleValue());
    task.setOldValueString(String.valueOf(hint.getRevision()));
    tasks.save(task);
  }

  private boolean isPending(Integer idHint) {
    return List.of(ProgressStateType.PROG_WAITING, ProgressStateType.PROG_RUNNING).stream()
        .anyMatch(state -> tasks.existsByIdTaskAndEntityAndIdEntityAndProgressStateType(TASK_TYPE.getValue(), ENTITY,
            idHint, state.getValue()));
  }

  // ---- state

  /**
   * The state of the latest recording that started from each case.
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
   * The failure of a recording that started from the case of a predecessor and stopped at this one.
   *
   * @param choice     the choice stored with the case, null without one
   * @param evaluation the current evaluation of the case
   * @return the failure, null when there was none or its step is no longer the next one
   */
  static RecordingRun stoppedRun(Choice choice, Evaluation evaluation) {
    return choice == null || choice.failureKey() == null
        || evaluation.next().stream().noneMatch(step -> step.key().equals(choice.steps().getFirst().terms().key()))
            ? null
            : new RecordingRun(RecordingRunState.FAILED, choice.failureKey());
  }

  // ---- recording

  /** Progress of one run: what is left of the choice and at which instrument it continues. */
  private static final class Run {
    private final SecurityActionHint origin;
    private final Choice choice;
    private final List<RecordedNotice> notices = new ArrayList<>();
    private int done;
    private Security current;

    private Run(SecurityActionHint origin, Choice choice, Security start) {
      this.origin = origin;
      this.choice = choice;
      this.current = start;
    }

    private boolean isFinished() {
      return done == choice.steps().size();
    }

    private ChosenStep next() {
      return choice.steps().get(done);
    }
  }

  /**
   * Records the chosen steps of a case on behalf of the administrator who has chosen them. Every concerned tenant
   * receives one message about the steps that were recorded, also when the run stops before the last one.
   *
   * @param idHint the case
   * @param idUser the administrator, null for a task that was created by hand
   * @param seen   the revision of the choice, or what the administrator has seen in the format of {@link Seen}
   * @throws TaskBackgroundException with the message key of the cause when a step was not recorded
   */
  public void run(Integer idHint, Integer idUser, String seen) throws TaskBackgroundException {
    Run run = null;
    try {
      authenticate(idUser);
      run = begin(idHint, seen);
      while (!run.isFinished()) {
        recordStep(run, authenticate(idUser));
      }
      hintService.changeLocked(idHint, (_, hint) -> hintService.storeChoice(hint, null));
    } catch (Exception e) {
      log.warn("The steps chosen from case {} were not all recorded", idHint, e);
      String messageKey = messageKeyOf(e);
      noteWhereItStopped(run, messageKey);
      throw new TaskBackgroundException(messageKey, List.of(e.toString()), false);
    } finally {
      SecurityContextHolder.clearContext();
      if (run != null) {
        notifier.send(idUser, run.notices);
      }
    }
  }

  /** Reads the user again, because the role can be withdrawn while the task waits or runs. */
  private User authenticate(Integer idUser) {
    User user = idUser == null ? null : users.findById(idUser).orElse(null);
    if (user == null || !UserAccessHelper.isAdmin(user)) {
      throw new SecurityException("Only an administrator records security actions");
    }
    SecurityContextHolder.getContext().setAuthentication(new UserAuthentication(user));
    return user;
  }

  private Run begin(Integer idHint, String seen) {
    SecurityActionHint hint = hints.findById(idHint).orElseThrow(SecurityActionHintService::changed);
    Security start = securities.findById(hint.getIdSecuritycurrency()).orElseThrow(SecurityActionHintService::changed);
    if (seen != null && seen.contains("|")) {
      return new Run(hint, Seen.parse(seen).toChoice(hint, isinChangesOf(hint, start)), start);
    }
    Choice choice = hintService.readProposal(hint).chosen();
    if (choice == null || !String.valueOf(choice.revision()).equals(seen)) {
      throw SecurityActionHintService.changed();
    }
    return new Run(hint, choice, start);
  }

  private void recordStep(Run run, User admin) throws Exception {
    ChosenStep chosen = run.next();
    SecurityActionStep terms = chosen.terms();
    Security old = securities.findById(run.current.getIdSecuritycurrency())
        .orElseThrow(SecurityActionHintService::changed);
    if (!chain.isRecorded(old, terms)) {
      SecurityActionHint hint = hints.findByIdSecuritycurrencyIn(List.of(old.getIdSecuritycurrency())).stream()
          .findFirst().orElseThrow(SecurityActionHintService::changed);
      List<SecurityActionStep> steps = hintService.recordableSteps(hint, old);
      // Compares every term exactly, because a value that only one side states is no contradiction for sameTerms
      if (steps.isEmpty() || !steps.getFirst().termsOnly().equals(terms)) {
        throw SecurityActionHintService.changed();
      }
      List<RecordedNotice> notices = new ArrayList<>();
      recorder.record(toAction(old, chosen),
          new CaseReference(hint.getIdSecurityActionHint(), hint.getRevision(), terms.key()), admin, notices::add);
      run.notices.addAll(notices);
    }
    run.done++;
    if (terms.leadsToSuccessor() && !run.isFinished()) {
      run.current = chain.successorActions(old).stream().findFirst().map(SecurityAction::getSecurityNew)
          .orElseThrow(SecurityActionHintService::changed);
    }
  }

  /** The task shows its failure with the case it started from; at a successor the case of the successor needs it. */
  private void noteWhereItStopped(Run run, String messageKey) {
    if (run == null || run.isFinished()
        || run.current.getIdSecuritycurrency().equals(run.origin.getIdSecuritycurrency())) {
      return;
    }
    try {
      hints.findByIdSecuritycurrencyIn(List.of(run.current.getIdSecuritycurrency())).stream().findFirst()
          .ifPresent(stopped -> hintService.changeLocked(stopped.getIdSecurityActionHint(),
              (_, hint) -> hintService.storeChoice(hint, new Choice(hint.getRevision(),
                  run.choice.steps().subList(run.done, run.choice.steps().size()), messageKey))));
    } catch (RuntimeException e) {
      log.error("The reason why recording stopped at instrument {} could not be stored",
          run.current.getIdSecuritycurrency(), e);
    }
  }

  private static SecurityAction toAction(Security old, ChosenStep chosen) {
    SecurityActionStep step = chosen.terms();
    SecurityAction action = new SecurityAction();
    action.setActionType(SecurityActionType.valueOf(step.event().name()));
    action.setSecurityOld(old);
    action.setIsinOld(old.getIsin());
    action.setIsinNew(step.isinNew());
    action.setActionDate(step.actionDate());
    if (!step.changesOnlyIdentifier()) {
      action.setFromFactor(step.fromFactor());
      action.setToFactor(step.toFactor());
    }
    action.setFractionPrice(step.fractionPrice());
    action.setCashAmount(step.cashAmount());
    if (action.getActionType() == SecurityActionType.MERGER && step.isinNew() != null) {
      action.setSecurityNew(named(step.isinNew(), step.currencyNew()));
    }
    toAllotments(chosen).forEach(action::addAllotment);
    return action;
  }

  private static List<SecurityActionAllotment> toAllotments(ChosenStep chosen) {
    return chosen.terms().allotments().stream().map(target -> {
      SecurityActionAllotment allotment = new SecurityActionAllotment();
      allotment.setIsinNew(target.isinNew());
      allotment.setSecurityNew(named(target.isinNew(), target.currencyNew()));
      allotment.setFromFactor(target.fromFactor());
      allotment.setToFactor(target.toFactor());
      allotment.setCostAllocation(target.costAllocation());
      chosen.taxes().stream()
          .filter(tax -> tax.isinNew().equals(target.isinNew()) && tax.currencyNew().equals(target.currencyNew()))
          .findFirst().ifPresent(tax -> {
            allotment.setTaxTreatmentDe(tax.treatment());
            allotment.setCostAllocationDe(tax.costAllocation());
          });
      return allotment;
    }).toList();
  }

  /** An instrument that is named by ISIN and currency only, for which the recording finds or proposes the real one. */
  private static Security named(String isin, String currency) {
    Security security = new Security();
    security.setIsin(isin);
    security.setCurrency(currency);
    return security;
  }

  // ---- tasks of an earlier version

  /**
   * What the administrator has seen of a case, as a task carried it before the choice was stored with the case. It
   * stands for ISIN changes only.
   */
  private record Seen(int revision, LocalDate firstStep, int steps) {

    private static Seen parse(String text) {
      String[] parts = text.split("\\|");
      if (parts.length != 3) {
        throw SecurityActionHintService.changed();
      }
      return new Seen(Integer.parseInt(parts[0]), LocalDate.parse(parts[1]), Integer.parseInt(parts[2]));
    }

    private Choice toChoice(SecurityActionHint hint, List<SecurityActionStep> recordable) {
      if (hint.getRevision() != revision || recordable.size() < steps
          || !recordable.getFirst().actionDate().equals(firstStep)) {
        throw SecurityActionHintService.changed();
      }
      return new Choice(revision,
          recordable.subList(0, steps).stream().map(step -> new ChosenStep(step.termsOnly(), List.of())).toList(),
          null);
    }
  }

  private List<SecurityActionStep> isinChangesOf(SecurityActionHint hint, Security security) {
    return hintService.recordableSteps(hint, security).stream()
        .takeWhile(step -> step.event() == SecurityActionStepEvent.ISIN_CHANGE).toList();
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
