package grafioschtrader.dto;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;

import grafioschtrader.types.SecurityActionQuestion;
import grafioschtrader.types.SpinOffTaxTreatmentDe;

/**
 * What the sources of a case propose, as stored in {@code security_action_hint.result_json}.
 *
 * @param version       version of this format
 * @param steps         the steps in the order of their dates; steps with the same key are variants
 * @param dismissedKeys keys of the steps an administrator has rejected with the case
 * @param questions     what prevents the next step from being taken over, the result of the latest evaluation; a stored
 *                      value this version does not know is left out, so that the proposal stays readable
 * @param incomplete    whether steps were left out because the proposal was too large
 * @param research      outcome of the latest research, null without one
 * @param chosen        the steps an administrator has chosen for recording, null without an unfinished choice; it is
 *                      independent of the stated steps, which may change before the recording
 */
public record SecurityActionProposal(int version, List<SecurityActionStep> steps, Set<String> dismissedKeys,
    @JsonFormat(with = JsonFormat.Feature.READ_UNKNOWN_ENUM_VALUES_AS_NULL) @JsonSetter(contentNulls = Nulls.SKIP) Set<SecurityActionQuestion> questions,
    boolean incomplete, @JsonInclude(JsonInclude.Include.NON_NULL) SecurityActionResearch research,
    @JsonInclude(JsonInclude.Include.NON_NULL) Choice chosen) {

  public static final int CURRENT_VERSION = 1;

  public static final SecurityActionProposal EMPTY = new SecurityActionProposal(CURRENT_VERSION, List.of(), Set.of(),
      Set.of(), false, null, null);

  public SecurityActionProposal {
    steps = steps == null ? List.of() : steps.stream().sorted(SecurityActionStep.CHRONOLOGICAL).toList();
    dismissedKeys = dismissedKeys == null ? Set.of() : dismissedKeys;
    questions = questions == null ? Set.of() : questions;
  }

  /**
   * The steps an administrator has confirmed for recording.
   *
   * @param revision   revision of the case the choice was made with; the task that records it carries the same one
   * @param steps      the steps in the order they are recorded
   * @param failureKey message key of the reason why the recording stopped at the first of these steps, stored with the
   *                   case of the instrument where it did; null for a choice that waits for its recording
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Choice(int revision, List<ChosenStep> steps, String failureKey) {
  }

  /**
   * A confirmed step.
   *
   * @param terms its terms, see {@link SecurityActionStep#termsOnly()}
   * @param taxes the tax treatment of every target of a spin-off
   */
  public record ChosenStep(SecurityActionStep terms, List<ChosenTax> taxes) {
    public ChosenStep {
      taxes = taxes == null ? List.of() : taxes;
    }
  }

  /** The confirmed German tax treatment of one target of a spin-off. */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record ChosenTax(String isinNew, String currencyNew, SpinOffTaxTreatmentDe treatment, Double costAllocation) {
  }

  @JsonIgnore
  public Set<String> stepKeys() {
    return steps.stream().map(SecurityActionStep::key).collect(Collectors.toCollection(TreeSet::new));
  }

  public SecurityActionProposal withSteps(List<SecurityActionStep> newSteps) {
    return new SecurityActionProposal(CURRENT_VERSION, newSteps, dismissedKeys, questions, false, research, chosen);
  }

  public SecurityActionProposal withDismissedKeys(Set<String> keys) {
    return new SecurityActionProposal(CURRENT_VERSION, steps, keys, questions, incomplete, research, chosen);
  }

  public SecurityActionProposal withQuestions(Set<SecurityActionQuestion> newQuestions) {
    return new SecurityActionProposal(CURRENT_VERSION, steps, dismissedKeys, newQuestions, incomplete, research,
        chosen);
  }

  public SecurityActionProposal withResearch(SecurityActionResearch newResearch) {
    return new SecurityActionProposal(CURRENT_VERSION, steps, dismissedKeys, questions, incomplete, newResearch,
        chosen);
  }

  public SecurityActionProposal withChosen(Choice newChoice) {
    return new SecurityActionProposal(CURRENT_VERSION, steps, dismissedKeys, questions, incomplete, research,
        newChoice);
  }

  /** @return the steps without their public sources; one that rests on them alone is left out */
  public List<SecurityActionStep> stepsWithoutEvidence() {
    return steps.stream().map(step -> step.evidence().isEmpty() ? step : step.withEvidence(List.of()))
        .filter(SecurityActionStep::isStated).toList();
  }

  /** Keeps what the next form needs when the whole proposal does not fit into the column. */
  public SecurityActionProposal firstStepOnly() {
    return new SecurityActionProposal(CURRENT_VERSION, steps.isEmpty() ? steps : List.of(steps.getFirst()), Set.of(),
        questions, true, research, chosen);
  }

  /**
   * Adds steps. A step whose terms are already known only adds its origins, other terms become a variant. A merger that
   * only names its successor is completed by one that states the ISIN.
   *
   * @param known the steps so far
   * @param added the steps to add
   * @return the combined steps
   */
  public static List<SecurityActionStep> combine(List<SecurityActionStep> known, Collection<SecurityActionStep> added) {
    List<SecurityActionStep> combined = new ArrayList<>(known);
    added.stream().sorted(SecurityActionStep.CHRONOLOGICAL).forEach(step -> {
      for (int i = 0; i < combined.size(); i++) {
        SecurityActionStep other = combined.get(i);
        if (other.key().equals(step.key()) && (other.sameTerms(step) || step.isCompletedBy(other))) {
          combined.set(i, other.combine(step));
          return;
        }
        if (other.key().equals(step.key()) && other.isCompletedBy(step)) {
          combined.set(i, step.combine(other));
          return;
        }
      }
      combined.add(step);
    });
    return combined;
  }

  /**
   * The steps that follow from an instrument: its own, and those of its successors from the day they replace it. What
   * happened to a successor before is part of its own history and explains nothing here.
   *
   * @param steps    all known steps
   * @param isin     ISIN of the instrument
   * @param currency its trading currency
   * @param from     the earliest date to consider, null for no limit
   * @return the steps that can be reached
   */
  public static List<SecurityActionStep> reachableFrom(Collection<SecurityActionStep> steps, String isin,
      String currency, LocalDate from) {
    Set<SecurityActionStep> reached = new LinkedHashSet<>();
    collect(steps, isin, currency, from, reached, new HashSet<>());
    return new ArrayList<>(reached);
  }

  private static void collect(Collection<SecurityActionStep> steps, String isin, String currency, LocalDate from,
      Set<SecurityActionStep> reached, Set<String> visited) {
    if (!visited.add(isin + "|" + currency)) {
      return;
    }
    for (SecurityActionStep step : steps) {
      if (step.startsAt(isin, currency)
          && (from == null || step.actionDate() == null || !step.actionDate().isBefore(from))) {
        reached.add(step);
        if (step.leadsToSuccessor()) {
          collect(steps, step.isinNew(), step.currencyNew(), step.actionDate(), reached, visited);
        }
      }
    }
  }
}
