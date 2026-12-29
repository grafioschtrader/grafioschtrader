package grafioschtrader.gtnet;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import grafiosch.gnet.dataset.GNetDatasetClient;
import grafiosch.gnet.dataset.GNetDatasetContract;
import grafiosch.gnet.dataset.GNetDatasetReader;
import grafiosch.gnet.dataset.GNetDatasetResult;
import grafiosch.gnet.dataset.GNetDatasetResult.Failure;
import grafiosch.gnet.dataset.GNetDatasetResult.Scope;
import grafiosch.gnet.dataset.GNetDatasetResult.Success;
import grafiosch.gnet.dataset.GNetDatasetSession;
import grafiosch.gnet.dataset.GNetDatasetSupplier;
import grafioschtrader.dto.SecurityActionProposal;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.dto.SecurityActionStep.GermanTax;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionHint;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1.Action;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1.Allotment;
import grafioschtrader.gtnet.model.SecurityActionDatasetV1.Query;
import grafioschtrader.repository.SecurityActionHintJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.service.SecurityActionChainService;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.service.SecurityActionHintService.PeerAnswer;
import grafioschtrader.service.SecurityActionStepCheck;
import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.types.SpinOffTaxTreatmentDe;

/**
 * Asks the GTNet peers for security actions and turns their answers into proposals. All peers are asked, because one
 * alone rarely knows the whole chain, and differing terms must become visible. No answer is recorded as an action.
 */
@Service
public class SecurityActionPeerService {

  private static final Logger log = LoggerFactory.getLogger(SecurityActionPeerService.class);

  private static final Duration TIME_FOR_ONE_CASE = Duration.ofMinutes(1);
  private static final Duration TIME_FOR_DEFECTIVE = Duration.ofMinutes(5);
  private static final Duration TIME_FOR_ALL = Duration.ofMinutes(30);

  private static final GNetDatasetContract<List<String>, List<Action>> CONTRACT = new GNetDatasetContract<>(
      List.of(new GNetDatasetReader<>(SecurityActionDatasetV1.DATASET, Query::new,
          answer -> Objects.requireNonNull(answer.actions(), "actions"))));

  private final GNetDatasetClient client;
  private final SecurityJpaRepository securities;
  private final SecurityActionHintJpaRepository hints;
  private final SecurityActionHintService hintService;
  private final SecurityActionChainService chain;
  private final SecurityActionStepCheck stepCheck;

  public SecurityActionPeerService(GNetDatasetClient client, SecurityJpaRepository securities,
      SecurityActionHintJpaRepository hints, SecurityActionHintService hintService, SecurityActionChainService chain,
      SecurityActionStepCheck stepCheck) {
    this.client = client;
    this.securities = securities;
    this.hints = hints;
    this.hintService = hintService;
    this.chain = chain;
    this.stepCheck = stepCheck;
  }

  /**
   * Asks for all unsettled cases and all public instruments in use, see {@code findPeerCheckIds}, and for the
   * instruments they have replaced.
   *
   * @param defective further instruments nobody may use, whose defects a security action could explain
   */
  public void checkAll(Collection<Integer> defective) {
    Set<Integer> ids = new LinkedHashSet<>(hints.findPeerCheckIds(LocalDate.now(ZoneOffset.UTC)));
    ids.addAll(defective);
    check(ids, Set.of(), new GNetDatasetSession(TIME_FOR_ALL));
  }

  /**
   * Asks for defective instruments only.
   *
   * @param idSecuritycurrencies the instruments; a private one is left out
   */
  public void checkDefective(Collection<Integer> idSecuritycurrencies) {
    check(idSecuritycurrencies, Set.of(), new GNetDatasetSession(TIME_FOR_DEFECTIVE));
  }

  /**
   * Asks for the instrument of a case and the successors its steps name.
   *
   * @param idHint the case
   */
  public void checkCase(Integer idHint) {
    SecurityActionHint hint = hints.findById(idHint).orElseThrow();
    Set<String> successors = hintService.readProposal(hint).steps().stream()
        .filter(SecurityActionStep::leadsToSuccessor)
        .filter(step -> !stepCheck.isPrivateHere(step.isinNew(), step.currencyNew())).map(SecurityActionStep::isinNew)
        .collect(Collectors.toSet());
    check(List.of(hint.getIdSecuritycurrency()), successors, new GNetDatasetSession(TIME_FOR_ONE_CASE));
  }

  /** @return true when a peer can be asked at the moment */
  public boolean hasSuppliers() {
    return !client.suppliers(new GNetDatasetSession(TIME_FOR_ONE_CASE), CONTRACT).isEmpty();
  }

  private void check(Collection<Integer> idSecuritycurrencies, Set<String> successors, GNetDatasetSession session) {
    // Visibility and ISIN are read here, right before sending, because a case may be older than a change of them
    Map<Integer, Security> asked = new LinkedHashMap<>();
    Map<Integer, Security> replaced = new LinkedHashMap<>();
    for (Security security : securities.findAllById(idSecuritycurrencies)) {
      List<SecurityAction> path = chain.successorActions(security);
      Security current = path.isEmpty() ? security : path.getLast().getSecurityNew();
      if (SecurityActionHintService.isEligible(security) && SecurityActionHintService.isEligible(current)) {
        asked.put(current.getIdSecuritycurrency(), current);
        path.forEach(action -> replaced.put(action.getSecurityOld().getIdSecuritycurrency(), action.getSecurityOld()));
      }
    }
    if (asked.isEmpty()) {
      return;
    }
    // A replaced instrument is no longer in use itself, so an error in its action shows only when it is asked for too
    asked.values().forEach(
        current -> chain.replacedSecurities(current).forEach(old -> replaced.put(old.getIdSecuritycurrency(), old)));
    replaced.values().removeIf(old -> !SecurityActionHintService.isEligible(old));
    Set<String> isins = Stream.concat(asked.values().stream(), replaced.values().stream()).map(Security::getIsin)
        .collect(Collectors.toCollection(TreeSet::new));
    isins.addAll(successors);
    Map<String, PeerAnswer> answers = new HashMap<>();
    askAll(session, isins, answers);
    Set<String> unanswered = successorsWithoutSteps(asked.values(), answers.values());
    unanswered.removeAll(isins);
    if (!unanswered.isEmpty()) {
      askAll(session, unanswered, answers);
    }
    if (answers.isEmpty()) {
      return;
    }
    for (Integer id : Stream.concat(replaced.keySet().stream(), asked.keySet().stream()).toList()) {
      try {
        hintService.takeOverPeerSteps(id, List.copyOf(answers.values()));
      } catch (RuntimeException e) {
        log.error("The answers of the peers about instrument {} could not be stored", id, e);
      }
    }
  }

  /** Successors a peer names although no peer has stated what followed; another one may know the next step. */
  private static Set<String> successorsWithoutSteps(Collection<Security> asked, Collection<PeerAnswer> answers) {
    List<SecurityActionStep> all = answers.stream().flatMap(answer -> answer.steps().stream()).toList();
    return asked.stream()
        .flatMap(security -> SecurityActionProposal.reachableFrom(all, security.getIsin(), security.getCurrency(), null)
            .stream())
        .filter(SecurityActionStep::leadsToSuccessor)
        .filter(step -> all.stream().noneMatch(next -> next.startsAt(step.isinNew(), step.currencyNew())))
        .map(SecurityActionStep::isinNew).collect(Collectors.toCollection(TreeSet::new));
  }

  private void askAll(GNetDatasetSession session, Set<String> isins, Map<String, PeerAnswer> answers) {
    for (GNetDatasetSupplier<List<String>, List<Action>> supplier : client.suppliers(session, CONTRACT)) {
      int batchSize = client.batchSize(supplier);
      List<String> all = List.copyOf(isins);
      boolean goOn = true;
      for (int start = 0; goOn && start < all.size(); start += batchSize) {
        goOn = ask(session, supplier, all.subList(start, Math.min(all.size(), start + batchSize)), answers);
      }
    }
  }

  /** @return false when the peer need not be asked any further in this run */
  private boolean ask(GNetDatasetSession session, GNetDatasetSupplier<List<String>, List<Action>> supplier,
      List<String> isins, Map<String, PeerAnswer> answers) {
    GNetDatasetResult<List<Action>> result = client.ask(session, supplier, isins);
    return switch (result) {
    case Success<List<Action>>(List<Action> actions) -> {
      add(supplier.peer().getDomainRemoteName(), isins, actions, answers);
      yield true;
    }
    case Failure<List<Action>>(Scope scope, String _) when scope == Scope.SIZE && isins.size() > 1 -> {
      int middle = isins.size() / 2;
      yield ask(session, supplier, isins.subList(0, middle), answers)
          && ask(session, supplier, isins.subList(middle, isins.size()), answers);
    }
    case Failure<List<Action>>(Scope scope, String _) -> scope == Scope.QUERY || scope == Scope.SIZE;
    };
  }

  private void add(String domain, List<String> isins, List<Action> actions, Map<String, PeerAnswer> answers) {
    List<SecurityActionStep> steps = new ArrayList<>();
    int limit = isins.size() * SecurityActionDatasetV1.MAX_ACTIONS_PER_ISIN;
    actions.stream().limit(limit).filter(Objects::nonNull).forEach(action -> toStep(action).ifPresent(steps::add));
    // The answer covers the requested ISINs and the successors the peer has followed from there
    Set<String> covered = new TreeSet<>(isins);
    steps.stream().filter(SecurityActionStep::leadsToSuccessor).map(SecurityActionStep::isinNew).forEach(covered::add);
    answers.merge(domain, new PeerAnswer(domain, covered, steps), (first, second) -> {
      covered.addAll(first.answeredIsins());
      return new PeerAnswer(domain, covered, SecurityActionProposal.combine(first.steps(), second.steps()));
    });
  }

  // ---- checks of a received action

  /** Converts an action of a peer, empty when a single value of it is missing or cannot be trusted. */
  private Optional<SecurityActionStep> toStep(Action action) {
    SecurityActionStepEvent event;
    try {
      event = SecurityActionStepEvent.valueOf(String.valueOf(action.type()));
    } catch (IllegalArgumentException e) {
      return Optional.empty();
    }
    if (!isComplete(event, action)) {
      return Optional.empty();
    }
    // Targets of an event that has none are no reason to refuse the action
    List<SecurityActionStep.Allotment> allotments = event != SecurityActionStepEvent.SPIN_OFF ? List.of()
        : action.allotments().stream().map(SecurityActionPeerService::toAllotment).toList();
    SecurityActionStep step = new SecurityActionStep(event, action.actionDate(), action.isinOld(), action.currencyOld(),
        action.isinNew(), action.currencyNew(), action.fromFactor(), action.toFactor(), action.fractionPrice(),
        action.cashAmount(), allotments, List.of());
    return stepCheck.isPlausible(step) ? Optional.of(step) : Optional.empty();
  }

  private static SecurityActionStep.Allotment toAllotment(Allotment allotment) {
    return new SecurityActionStep.Allotment(allotment.isinNew(), allotment.currencyNew(), allotment.fromFactor(),
        allotment.toFactor(), allotment.costAllocation(), toTax(allotment).stream().toList());
  }

  /** The tax treatment is an assessment of the peer. One this version does not know, or a wrong share, is left out. */
  private static Optional<GermanTax> toTax(Allotment allotment) {
    Double share = allotment.costAllocationDe();
    return Arrays.stream(SpinOffTaxTreatmentDe.values())
        .filter(treatment -> treatment.name().equals(allotment.taxTreatmentDe())).findFirst()
        .map(treatment -> new GermanTax(null, treatment,
            share != null && share > 0 && share < 1 && treatment.splitsCost() ? share : null));
  }

  /** Whether an action has every value the form needs, as a recorded one always has. */
  private static boolean isComplete(SecurityActionStepEvent event, Action action) {
    return action.actionDate() != null && action.currencyOld() != null && switch (event) {
    case ISIN_CHANGE -> hasSuccessor(action);
    case MERGER -> action.isinNew() == null
        ? action.cashAmount() != null && action.fromFactor() == null && action.toFactor() == null
        : hasSuccessor(action);
    case SPIN_OFF -> action.allotments() != null && !action.allotments().isEmpty()
        && action.allotments().stream().allMatch(allotment -> allotment != null && allotment.isinNew() != null
            && allotment.currencyNew() != null && allotment.fromFactor() != null && allotment.toFactor() != null);
    case SPLIT, REVERSE_SPLIT, NAME_CHANGE -> false;
    };
  }

  private static boolean hasSuccessor(Action action) {
    return action.isinNew() != null && action.currencyNew() != null && action.fromFactor() != null
        && action.toFactor() != null;
  }
}
