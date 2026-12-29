package grafioschtrader.service;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;

import grafioschtrader.dto.RecordedSplit;
import grafioschtrader.dto.SecurityActionProposal;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.dto.SecurityActionStep.GermanTax;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionAllotment;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.types.SecurityActionHintState;
import grafioschtrader.types.SecurityActionQuestion;
import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.types.SecurityActionType;

/**
 * Compares the proposed steps of a case with what GT has recorded and decides which step is the next missing one. The
 * state of a case is always the result of this comparison.
 */
@Service
public class SecurityActionChainService {

  /** Bound of every walk along successors, so that a cycle in the recorded actions cannot run forever. */
  static final int MAX_CHAIN_LENGTH = 10;

  private final SecurityActionJpaRepository actions;
  private final SecuritysplitJpaRepository splits;
  private final SecurityActionStepCheck stepCheck;

  public SecurityActionChainService(SecurityActionJpaRepository actions, SecuritysplitJpaRepository splits,
      SecurityActionStepCheck stepCheck) {
    this.actions = actions;
    this.splits = splits;
    this.stepCheck = stepCheck;
  }

  /**
   * Result of comparing a case with GT.
   *
   * @param state     the state of the case
   * @param next      the next missing step with all its variants, empty when there is none
   * @param questions what prevents the next step from being taken over
   * @param successor the recorded action that replaced the instrument, null when none did
   */
  public record Evaluation(SecurityActionHintState state, List<SecurityActionStep> next,
      Set<SecurityActionQuestion> questions, SecurityAction successor) {

    private static Evaluation of(SecurityActionHintState state) {
      return new Evaluation(state, List.of(), Set.of(), null);
    }
  }

  /** What GT knows of one instrument: its recorded actions as steps and its splits. */
  private record Recorded(List<SecurityActionStep> steps, List<Securitysplit> splits) {

    /** @return null when GT has no such step, otherwise whether it has it with these terms */
    Boolean matches(SecurityActionStep step) {
      if (step.event() == SecurityActionStepEvent.NAME_CHANGE) {
        return true;
      }
      if (step.event().isSplit()) {
        if (splits.stream().anyMatch(split -> isSplit(step, split))) {
          return true;
        }
        return splits.stream().anyMatch(split -> split.getSplitDate().equals(step.actionDate())) ? Boolean.FALSE : null;
      }
      List<SecurityActionStep> sameKey = steps.stream().filter(own -> own.key().equals(step.key())).toList();
      return sameKey.isEmpty() ? null : sameKey.stream().anyMatch(own -> own.sameTerms(step));
    }

    private static boolean isSplit(SecurityActionStep step, Securitysplit split) {
      return step.actionDate() != null && step.fromFactor() != null && step.toFactor() != null
          && Math.abs(
              ChronoUnit.DAYS.between(step.actionDate(), split.getSplitDate())) <= SecurityActionTerms.EVENT_SPLIT_DAYS
          && (long) step.fromFactor() * split.getToFactor() == (long) step.toFactor() * split.getFromFactor();
    }
  }

  /**
   * Evaluates a case.
   *
   * @param hint     the case
   * @param security its instrument
   * @param proposal the proposal of the case
   * @param today    the current day; a step after it cannot be recorded yet
   * @return state, next step and open questions
   */
  public Evaluation evaluate(SecurityActionHint hint, Security security, SecurityActionProposal proposal,
      LocalDate today) {
    if (!hint.getIsinOld().equals(security.getIsin())) {
      return Evaluation.of(SecurityActionHintState.OBSOLETE);
    }
    if (hint.getState() == SecurityActionHintState.DISMISSED
        && proposal.dismissedKeys().containsAll(proposal.stepKeys())) {
      return Evaluation.of(SecurityActionHintState.DISMISSED);
    }
    List<SecurityAction> recorded = actionsOf(security);
    Optional<SecurityAction> successor = successorAction(recorded);
    if (successor.isPresent()) {
      return contradictingSteps(security, toStep(successor.get()), proposal).isEmpty()
          ? new Evaluation(SecurityActionHintState.RECORDED, List.of(), Set.of(), successor.get())
          : new Evaluation(SecurityActionHintState.NEEDS_INPUT, List.of(),
              Set.of(SecurityActionQuestion.RECORDED_DIFFERENTLY), successor.get());
    }
    if (proposal.steps().isEmpty()) {
      return Evaluation.of(SecurityActionHintState.OPEN);
    }
    return new Walk(security, hint.getIsinTarget(), proposal, new Recorded(recordedSteps(recorded), splitsOf(security)))
        .evaluate(today);
  }

  /**
   * The reported steps that replace an instrument in another way than GT has recorded. An instrument is replaced only
   * once, so every reported ISIN change or merger is compared with the own one, whatever its date. A step the
   * administrator has already decided against is left out.
   */
  private static List<SecurityActionStep> contradictingSteps(Security security, SecurityActionStep recorded,
      SecurityActionProposal proposal) {
    return proposal.steps().stream().filter(step -> step.startsAt(security.getIsin(), security.getCurrency()))
        .filter(step -> !proposal.dismissedKeys().contains(step.key())).filter(step -> contradicts(recorded, step))
        .toList();
  }

  /**
   * Whether a reported replacement of an instrument contradicts the recorded one: another kind, successor, ratio or
   * cash amount, or a date that differs by more than {@link SecurityActionTerms#EVENT_SPLIT_DAYS}. A value a public
   * source does not state is no contradiction.
   *
   * @param recorded the recorded ISIN change or merger
   * @param reported a step of the same instrument
   * @return true when both cannot describe the same event; false for a step that does not end the instrument
   */
  static boolean contradicts(SecurityActionStep recorded, SecurityActionStep reported) {
    if (!reported.endsInstrument()) {
      return false;
    }
    boolean onlyNamed = reported.successorName() != null;
    boolean otherSuccessor = !onlyNamed && !(Objects.equals(recorded.isinNew(), reported.isinNew())
        && Objects.equals(recorded.currencyNew(), reported.currencyNew()));
    boolean otherRatio = recorded.fromFactor() != null && recorded.toFactor() != null && reported.fromFactor() != null
        && reported.toFactor() != null && !SecurityActionTerms.sameRatio(recorded.fromFactor(), recorded.toFactor(),
            reported.fromFactor(), reported.toFactor());
    boolean otherCash = !SecurityActionStep.compatible(recorded.cashAmount(), reported.cashAmount())
        || !onlyNamed && (recorded.cashAmount() == null) != (reported.cashAmount() == null);
    boolean otherDate = reported.actionDate() != null && Math.abs(
        ChronoUnit.DAYS.between(recorded.actionDate(), reported.actionDate())) > SecurityActionTerms.EVENT_SPLIT_DAYS;
    return recorded.event() != reported.event() || otherSuccessor || otherRatio || otherCash || otherDate;
  }

  /**
   * What GT has recorded for an instrument against the reports of its case, and the actions that belong elsewhere.
   *
   * @param recorded the recorded actions and stored splits that are contradicted, as steps
   * @param reported the reported steps that contradict them
   * @param toDelete the contradicted actions, and the spin-offs dated after a missing ISIN change, which belong to its
   *                 successor
   */
  public record Conflict(List<SecurityActionStep> recorded, List<SecurityActionStep> reported,
      List<SecurityAction> toDelete) {
  }

  /**
   * Compares the reports of a case with what is recorded for its instrument.
   *
   * @param security the instrument of the case
   * @param proposal the proposal of the case
   * @return the contradictions, with empty lists when there are none
   */
  public Conflict conflictOf(Security security, SecurityActionProposal proposal) {
    List<SecurityAction> own = actionsOf(security);
    Optional<SecurityAction> successor = successorAction(own);
    if (successor.isPresent()) {
      SecurityActionStep replacement = toStep(successor.get());
      List<SecurityActionStep> reported = contradictingSteps(security, replacement, proposal);
      return reported.isEmpty() ? new Conflict(List.of(), List.of(), List.of())
          : new Conflict(List.of(replacement), reported, List.of(successor.get()));
    }
    Recorded recorded = new Recorded(recordedSteps(own), splitsOf(security));
    List<SecurityActionStep> steps = proposal.steps().stream()
        .filter(step -> step.startsAt(security.getIsin(), security.getCurrency())).toList();
    List<SecurityActionStep> reported = steps.stream().filter(step -> Boolean.FALSE.equals(recorded.matches(step)))
        .toList();
    Set<String> contradicted = reported.stream().map(SecurityActionStep::key).collect(Collectors.toSet());
    Optional<LocalDate> isinChange = steps.stream()
        .filter(step -> step.event() == SecurityActionStepEvent.ISIN_CHANGE && step.actionDate() != null)
        .map(SecurityActionStep::actionDate).min(LocalDate::compareTo);
    List<SecurityAction> toDelete = own.stream().filter(
        action -> contradicted.contains(toStep(action).key()) || action.getActionType() == SecurityActionType.SPIN_OFF
            && isinChange.filter(action.getActionDate()::isAfter).isPresent())
        .toList();
    Set<LocalDate> splitDates = reported.stream().filter(step -> step.event().isSplit())
        .map(SecurityActionStep::actionDate).collect(Collectors.toSet());
    List<SecurityActionStep> counterparts = Stream
        .concat(recorded.steps().stream().filter(step -> contradicted.contains(step.key())), recorded.splits().stream()
            .filter(split -> splitDates.contains(split.getSplitDate())).map(split -> toStep(security, split)))
        .toList();
    return new Conflict(counterparts, reported, toDelete);
  }

  private static SecurityActionStep toStep(Security security, Securitysplit split) {
    return new SecurityActionStep(
        split.getFromFactor() > split.getToFactor() ? SecurityActionStepEvent.REVERSE_SPLIT
            : SecurityActionStepEvent.SPLIT,
        split.getSplitDate(), security.getIsin(), security.getCurrency(), null, null, split.getFromFactor(),
        split.getToFactor(), null, null, List.of(), List.of());
  }

  /** One walk along the proposed steps, starting at the instrument of the case. */
  private static final class Walk {
    private final Security security;
    private final String target;
    private final SecurityActionProposal proposal;
    private final Recorded recorded;
    private final List<SecurityActionStep> steps;
    private final Set<SecurityActionQuestion> questions = EnumSet.noneOf(SecurityActionQuestion.class);

    private Walk(Security security, String target, SecurityActionProposal proposal, Recorded recorded) {
      this.security = security;
      this.target = target;
      this.proposal = proposal;
      this.recorded = recorded;
      this.steps = withoutRejectedSplits();
    }

    /** With one variant of a split stored, the administrator has decided against the other variants of that day. */
    private List<SecurityActionStep> withoutRejectedSplits() {
      Set<String> decided = proposal.steps().stream().filter(this::isStoredSplit).map(SecurityActionStep::key)
          .collect(Collectors.toSet());
      return proposal.steps().stream().filter(step -> !decided.contains(step.key()) || isStoredSplit(step)).toList();
    }

    private boolean isStoredSplit(SecurityActionStep step) {
      return step.event().isSplit() && step.startsAt(security.getIsin(), security.getCurrency())
          && Boolean.TRUE.equals(recorded.matches(step));
    }

    private Evaluation evaluate(LocalDate today) {
      List<SecurityActionStep> next = nextSteps();
      followChain();
      if (proposal.incomplete()) {
        questions.add(SecurityActionQuestion.INCOMPLETE);
      }
      if (!next.isEmpty()) {
        checkForm(next.getFirst(), today);
      }
      if (questions.isEmpty()) {
        return new Evaluation(next.isEmpty() ? SecurityActionHintState.RECORDED : SecurityActionHintState.READY, next,
            questions, null);
      }
      return new Evaluation(SecurityActionHintState.NEEDS_INPUT, next, questions, null);
    }

    /** The first step of the instrument GT does not know, with its variants. */
    private List<SecurityActionStep> nextSteps() {
      List<SecurityActionStep> own = steps.stream()
          .filter(step -> step.startsAt(security.getIsin(), security.getCurrency())).toList();
      if (own.stream().anyMatch(step -> Boolean.FALSE.equals(recorded.matches(step)))) {
        questions.add(SecurityActionQuestion.RECORDED_DIFFERENTLY);
      }
      return own.stream().filter(step -> recorded.matches(step) == null).findFirst()
          .map(first -> own.stream().filter(step -> step.key().equals(first.key())).toList()).orElse(List.of());
    }

    /** Follows the steps to the last instrument and notes every contradiction on the way. */
    private void followChain() {
      Set<SecurityActionStep> used = new HashSet<>();
      Set<String> reachedIsins = new HashSet<>();
      Set<String> visited = new HashSet<>();
      String isin = security.getIsin();
      String currency = security.getCurrency();
      LocalDate from = null;
      while (isin != null) {
        if (!visited.add(isin + "|" + currency)) {
          questions.add(SecurityActionQuestion.CYCLE);
          break;
        }
        List<SecurityActionStep> here = stepsAt(isin, currency, from);
        used.addAll(here);
        SecurityActionStep leaving = leavingStep(here);
        isin = leaving == null ? null : leaving.isinNew();
        if (leaving != null) {
          reachedIsins.add(isin);
          currency = leaving.currencyNew();
          from = leaving.actionDate();
        }
      }
      if (target != null && !reachedIsins.contains(target)) {
        questions.add(SecurityActionQuestion.TARGET_NOT_REACHED);
      }
      if (used.size() < new HashSet<>(steps).size() && !questions.contains(SecurityActionQuestion.DIFFERENT_SUCCESSORS)
          && !questions.contains(SecurityActionQuestion.DIFFERENT_TERMS)) {
        questions.add(SecurityActionQuestion.GAP);
      }
    }

    private List<SecurityActionStep> stepsAt(String isin, String currency, LocalDate from) {
      return steps.stream().filter(step -> step.startsAt(isin, currency)
          && (from == null || step.actionDate() == null || !step.actionDate().isBefore(from))).toList();
    }

    private SecurityActionStep leavingStep(List<SecurityActionStep> here) {
      Map<String, Long> variants = here.stream()
          .collect(Collectors.groupingBy(SecurityActionStep::key, LinkedHashMap::new, Collectors.counting()));
      if (variants.values().stream().anyMatch(count -> count > 1)) {
        questions.add(SecurityActionQuestion.DIFFERENT_TERMS);
      }
      List<SecurityActionStep> leaving = here.stream().filter(SecurityActionStep::endsInstrument).toList();
      if (leaving.stream().map(SecurityActionStep::key).distinct().count() > 1) {
        questions.add(SecurityActionQuestion.DIFFERENT_SUCCESSORS);
      }
      return leaving.stream().filter(SecurityActionStep::leadsToSuccessor).findFirst().orElse(null);
    }

    /** Whether the form of the step can be filled in completely and saved today. */
    private void checkForm(SecurityActionStep step, LocalDate today) {
      if (step.event().isSplit() && !canHaveSplits(security)) {
        questions.add(SecurityActionQuestion.SPLIT_NOT_POSSIBLE);
      } else if (step.actionDate() == null || isTermMissing(step)) {
        questions.add(SecurityActionQuestion.TERM_MISSING);
      }
      if (step.event() == SecurityActionStepEvent.ISIN_CHANGE && step.currencyNew() != null
          && !step.currencyNew().equals(security.getCurrency())) {
        questions.add(SecurityActionQuestion.OTHER_CURRENCY);
      }
      if (step.actionDate() != null && step.actionDate().isAfter(today)) {
        questions.add(SecurityActionQuestion.FUTURE_DATE);
      }
      if (firstSpinOffAfter(recorded.steps(), step).isPresent()) {
        questions.add(SecurityActionQuestion.LATER_SPIN_OFF);
      }
    }

    private static boolean isTermMissing(SecurityActionStep step) {
      boolean ratioMissing = step.fromFactor() == null || step.toFactor() == null;
      return switch (step.event()) {
      case ISIN_CHANGE -> step.isinNew() == null || ratioMissing;
      // A ratio without a successor belongs to a merger whose shares are unknown, not to a takeover in cash
      case MERGER -> step.isinNew() == null
          ? step.cashAmount() == null || step.fromFactor() != null || step.toFactor() != null
          : step.currencyNew() == null || ratioMissing;
      case SPIN_OFF -> step.allotments().isEmpty() || step.allotments().stream()
          .anyMatch(allotment -> allotment.isinNew() == null || allotment.currencyNew() == null
              || allotment.fromFactor() == null || allotment.toFactor() == null || allotment.costAllocation() == null);
      case SPLIT, REVERSE_SPLIT -> ratioMissing;
      case NAME_CHANGE -> false;
      };
    }
  }

  /** Recording an ISIN change is refused while such a spin-off exists, see {@code requireNoLaterSpinOff}. */
  private static Optional<LocalDate> firstSpinOffAfter(List<SecurityActionStep> recorded, SecurityActionStep step) {
    return step.event() != SecurityActionStepEvent.ISIN_CHANGE || step.actionDate() == null ? Optional.empty()
        : recorded.stream().filter(own -> own.event() == SecurityActionStepEvent.SPIN_OFF)
            .map(SecurityActionStep::actionDate).filter(date -> date.isAfter(step.actionDate())).findFirst();
  }

  /**
   * The recorded spin-off that has to be deleted before the next step of a case can be recorded.
   *
   * @param security   the instrument of the case
   * @param evaluation the current evaluation of the case
   * @return the date of the spin-off, empty when none is in the way
   */
  public Optional<LocalDate> blockingSpinOff(Security security, Evaluation evaluation) {
    return evaluation.questions().contains(SecurityActionQuestion.LATER_SPIN_OFF)
        ? firstSpinOffAfter(recordedSteps(security), evaluation.next().getFirst())
        : Optional.empty();
  }

  /**
   * The steps of a case that can be recorded one after the other without a form: its next step and those that follow
   * it. An ISIN change and a merger continue at their successor, a spin-off at the same instrument. The path ends
   * before anything that needs a decision or is entered elsewhere, such as a split, and before a successor GT already
   * has actions for, whose own case then tells how to continue. What happens to the target of a spin-off belongs to the
   * case of the target.
   *
   * @param security   the instrument of the case
   * @param evaluation the current evaluation of the case
   * @param proposal   its proposal, free of contradictions when the case is ready
   * @param today      the current day; a step after it cannot be recorded yet
   * @return the steps in order, empty when the case is not ready or its next step is incomplete
   */
  public List<SecurityActionStep> consecutiveSteps(Security security, Evaluation evaluation,
      SecurityActionProposal proposal, LocalDate today) {
    if (evaluation.state() != SecurityActionHintState.READY || evaluation.next().size() != 1) {
      return List.of();
    }
    Recorded recorded = new Recorded(recordedSteps(security), splitsOf(security));
    List<SecurityActionStep> path = new ArrayList<>();
    Optional<SecurityActionStep> next = Optional.of(evaluation.next().getFirst());
    while (path.size() < MAX_CHAIN_LENGTH && next.filter(step -> isRecordable(step, today)).isPresent()) {
      path.add(next.get());
      next = stepAfter(next.get(), security, recorded, proposal.steps());
    }
    return path;
  }

  /** The step that comes after another one, empty at the end and before an instrument GT already has actions for. */
  private Optional<SecurityActionStep> stepAfter(SecurityActionStep last, Security security, Recorded recorded,
      List<SecurityActionStep> steps) {
    if (last.event() == SecurityActionStepEvent.SPIN_OFF) {
      boolean own = last.startsAt(security.getIsin(), security.getCurrency());
      return steps.stream()
          .filter(step -> step.startsAt(last.isinOld(), last.currencyOld())
              && SecurityActionStep.CHRONOLOGICAL.compare(step, last) > 0
              && step.event() != SecurityActionStepEvent.NAME_CHANGE
              && !(own && Boolean.TRUE.equals(recorded.matches(step))))
          .findFirst().filter(step -> !own || firstSpinOffAfter(recorded.steps(), step).isEmpty());
    }
    if (!last.leadsToSuccessor()
        || actions.existsBySecurityOld_IsinAndSecurityOld_Currency(last.isinNew(), last.currencyNew())) {
      return Optional.empty();
    }
    return steps.stream()
        .filter(step -> step.startsAt(last.isinNew(), last.currencyNew())
            && step.event() != SecurityActionStepEvent.NAME_CHANGE
            && (step.actionDate() == null || !step.actionDate().isBefore(last.actionDate())))
        .findFirst();
  }

  /** Whether every value of a step is known and it can be recorded today, see {@link Walk#checkForm}. */
  private boolean isRecordable(SecurityActionStep step, LocalDate today) {
    if (step.actionDate() == null || step.actionDate().isAfter(today) || Walk.isTermMissing(step)
        || stepCheck.isPrivateHere(step.isinNew(), step.currencyNew()) || step.allotments().stream()
            .anyMatch(allotment -> stepCheck.isPrivateHere(allotment.isinNew(), allotment.currencyNew()))) {
      return false;
    }
    return switch (step.event()) {
    case ISIN_CHANGE -> Objects.equals(step.currencyOld(), step.currencyNew());
    case MERGER, SPIN_OFF -> true;
    case SPLIT, REVERSE_SPLIT, NAME_CHANGE -> false;
    };
  }

  /**
   * Whether splits can be entered for an instrument. Its editor offers none for a bond or an instrument without market
   * prices, and saving would remove them from an instrument without split data.
   */
  static boolean canHaveSplits(Security security) {
    return security.canHaveSplitConnector() && !security.getStockexchange().isNoMarketValue();
  }

  /**
   * Whether GT has recorded a step of the instrument with these terms.
   *
   * @param security the instrument the step starts from
   * @param step     the step
   * @return true when nothing is left to do for it
   */
  public boolean isRecorded(Security security, SecurityActionStep step) {
    return step.startsAt(security.getIsin(), security.getCurrency())
        && Boolean.TRUE.equals(new Recorded(recordedSteps(actionsOf(security)), splitsOf(security)).matches(step));
  }

  /** The recorded actions of an instrument as steps, oldest first. */
  public List<SecurityActionStep> recordedSteps(Security security) {
    return recordedSteps(actionsOf(security));
  }

  private List<SecurityActionStep> recordedSteps(List<SecurityAction> recorded) {
    return recorded.stream().map(this::toStep).toList();
  }

  /**
   * Describes a recorded action as a step. An ISIN change always gets its effective ratio, so that an action with
   * factors and one that relies on a stored split state the same.
   *
   * @param action the recorded action
   * @return the step without origins
   */
  public SecurityActionStep toStep(SecurityAction action) {
    Security old = action.getSecurityOld();
    Security successor = action.getSecurityNew();
    Integer from = action.getFromFactor();
    Integer to = action.getToFactor();
    if (action.getActionType() == SecurityActionType.ISIN_CHANGE) {
      SecurityActionTerms terms = SecurityActionTerms.of(action, splitsOf(old));
      from = terms.fromFactor();
      to = terms.toFactor();
    }
    return new SecurityActionStep(SecurityActionStepEvent.valueOf(action.getActionType().name()),
        action.getActionDate(), action.getIsinOld(), old.getCurrency(), action.getIsinNew(),
        successor == null ? null : successor.getCurrency(), from, to, action.getFractionPrice(), action.getCashAmount(),
        action.getAllotments().stream().map(SecurityActionChainService::toAllotment).toList(), List.of());
  }

  private static SecurityActionStep.Allotment toAllotment(SecurityActionAllotment allotment) {
    return new SecurityActionStep.Allotment(allotment.getIsinNew(),
        allotment.getSecurityNew() == null ? null : allotment.getSecurityNew().getCurrency(), allotment.getFromFactor(),
        allotment.getToFactor(), allotment.getCostAllocation(), allotment.getTaxTreatmentDe() == null ? List.of()
            : List.of(new GermanTax(null, allotment.getTaxTreatmentDe(), allotment.getCostAllocationDe())));
  }

  /**
   * The stored split of an instrument that expresses an ISIN change and therefore already converts the units.
   *
   * @param security the old instrument
   * @param step     the ISIN change
   * @return the split, empty when none is stored
   */
  public Optional<Securitysplit> eventSplit(Security security, SecurityActionStep step) {
    if (step.event() != SecurityActionStepEvent.ISIN_CHANGE || step.actionDate() == null) {
      return Optional.empty();
    }
    SecurityAction action = new SecurityAction();
    action.setActionDate(step.actionDate());
    action.setFromFactor(step.fromFactor());
    action.setToFactor(step.toFactor());
    return splitsOf(security).stream().filter(split -> SecurityActionTerms.isEventSplit(action, split)).findFirst();
  }

  /**
   * Follows the recorded successors of an instrument.
   *
   * @param security the instrument to start from
   * @return the actions that replaced it and its successors, in order; empty when it is still current
   */
  public List<SecurityAction> successorActions(Security security) {
    Map<Integer, SecurityAction> path = new LinkedHashMap<>();
    Security current = security;
    while (path.size() < MAX_CHAIN_LENGTH && !path.containsKey(current.getIdSecuritycurrency())) {
      Optional<SecurityAction> action = successorAction(actionsOf(current));
      if (action.isEmpty()) {
        break;
      }
      path.put(current.getIdSecuritycurrency(), action.get());
      current = action.get().getSecurityNew();
    }
    return List.copyOf(path.values());
  }

  /**
   * Follows the recorded ISIN changes and mergers back to the instruments that a current one has replaced.
   *
   * @param security the current instrument
   * @return its predecessors, the nearest first; empty when it has replaced none
   */
  public List<Security> replacedSecurities(Security security) {
    Map<Integer, Security> found = new LinkedHashMap<>();
    List<Security> level = List.of(security);
    for (int depth = 0; depth < MAX_CHAIN_LENGTH && !level.isEmpty(); depth++) {
      level = level.stream()
          .flatMap(
              successor -> actions.findBySecurityNew_IdSecuritycurrency(successor.getIdSecuritycurrency()).stream())
          .map(SecurityAction::getSecurityOld)
          .filter(old -> !old.getIdSecuritycurrency().equals(security.getIdSecuritycurrency())
              && found.putIfAbsent(old.getIdSecuritycurrency(), old) == null)
          .toList();
    }
    return List.copyOf(found.values());
  }

  /**
   * The recorded action that states a step with its terms.
   *
   * @param security the instrument the step starts from
   * @param step     an ISIN change, a merger or a spin-off
   * @return the action, empty when it is missing or recorded with other terms
   */
  public Optional<SecurityAction> recordedAction(Security security, SecurityActionStep step) {
    return actionsOf(security).stream().filter(action -> {
      SecurityActionStep own = toStep(action);
      return step.endsInstrument() ? own.endsInstrument() && !contradicts(own, step)
          : own.key().equals(step.key()) && own.sameTerms(step);
    }).findFirst();
  }

  private static Optional<SecurityAction> successorAction(List<SecurityAction> recorded) {
    return recorded.stream().filter(action -> action.getActionType() != SecurityActionType.SPIN_OFF)
        .filter(action -> Objects.nonNull(action.getSecurityNew())).findFirst();
  }

  private List<SecurityAction> actionsOf(Security security) {
    return actions
        .findBySecurityOld_IdSecuritycurrencyInOrderByActionDateAsc(List.of(security.getIdSecuritycurrency()));
  }

  /**
   * The latest recorded reverse split of an instrument.
   *
   * @param security the instrument
   * @param until    latest date of the split
   * @return the split, empty when none is stored
   */
  public Optional<RecordedSplit> latestReverseSplit(Security security, LocalDate until) {
    return reverseSplits(security).reversed().stream().filter(split -> !split.date().isAfter(until)).findFirst();
  }

  /** The recorded reverse splits of an instrument, oldest first. */
  public List<RecordedSplit> reverseSplits(Security security) {
    return splitsOf(security).stream()
        .map(split -> new RecordedSplit(split.getSplitDate(), split.getFromFactor(), split.getToFactor()))
        .filter(RecordedSplit::isReverse).toList();
  }

  private List<Securitysplit> splitsOf(Security security) {
    return splits.findByIdSecuritycurrencyOrderBySplitDateAsc(security.getIdSecuritycurrency());
  }
}
