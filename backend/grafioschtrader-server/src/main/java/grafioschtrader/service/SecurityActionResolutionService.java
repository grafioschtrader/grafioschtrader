package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import grafioschtrader.dto.SecurityActionHintDtos.ResolutionActor;
import grafioschtrader.dto.SecurityActionHintDtos.ResolutionStep;
import grafioschtrader.dto.SecurityActionHintDtos.ResolutionStepKind;
import grafioschtrader.dto.SecurityActionProposal;
import grafioschtrader.dto.SecurityActionStep;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.repository.SecurityActionApplicationJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.service.SecurityActionChainService.Conflict;
import grafioschtrader.types.SecurityActionStepEvent;
import grafioschtrader.types.SecurityActionType;
import grafioschtrader.types.SpinOffHistoryBasis;

/**
 * Plans how a contradiction between the recorded actions of an instrument and the reported ones is resolved. The
 * tenants reverse what they have applied, the administrator deletes the wrong actions and records the right chain, GT
 * determines the price basis, and the tenants apply the chain. The plan is calculated from the present state each time
 * and changes nothing.
 */
@Service
public class SecurityActionResolutionService {

  private final SecurityActionApplicationJpaRepository applications;
  private final SecurityJpaRepository securities;
  private final SecurityActionChainService chain;
  private final SecurityActionSupport support;
  private final SpinOffParentRefreshService parentRefresh;
  private final IsinChangeApplyService isinChanges;
  private final MergerApplyService mergers;
  private final SpinOffApplyService spinOffs;

  public SecurityActionResolutionService(SecurityActionApplicationJpaRepository applications,
      SecurityJpaRepository securities, SecurityActionChainService chain, SecurityActionSupport support,
      SpinOffParentRefreshService parentRefresh, IsinChangeApplyService isinChanges, MergerApplyService mergers,
      SpinOffApplyService spinOffs) {
    this.applications = applications;
    this.securities = securities;
    this.chain = chain;
    this.support = support;
    this.parentRefresh = parentRefresh;
    this.isinChanges = isinChanges;
    this.mergers = mergers;
    this.spinOffs = spinOffs;
  }

  /** A step of the right chain with the instrument it starts from and its action, each null when GT lacks it. */
  private record Expected(SecurityActionStep step, Security security, SecurityAction action) {
    private boolean isRecorded() {
      return action != null;
    }
  }

  /**
   * Calculates the plan of a case.
   *
   * @param security the instrument of the case
   * @param proposal the reported steps
   * @param conflict what contradicts them
   * @return the steps in the order they are done, with their progress
   */
  List<ResolutionStep> plan(Security security, SecurityActionProposal proposal, Conflict conflict) {
    List<Expected> expected = expectedSteps(security, proposal, conflict).stream().map(this::compare).toList();
    boolean cleared = conflict.toDelete().isEmpty();
    boolean recorded = cleared && expected.stream().allMatch(Expected::isRecorded);
    List<ResolutionStep> plan = new ArrayList<>();
    List<SecurityActionStep> otherSplits = conflict.reported().stream().filter(step -> step.event().isSplit()).toList();
    if (!otherSplits.isEmpty()) {
      plan.add(new ResolutionStep(ResolutionStepKind.RESOLUTION_CORRECT_SPLIT,
          ResolutionActor.RESOLUTION_BY_ADMINISTRATOR, false, null, null, null, null, null, otherSplits));
    }
    plan.add(reverseStep(conflict.toDelete()));
    plan.add(new ResolutionStep(ResolutionStepKind.RESOLUTION_DELETE, ResolutionActor.RESOLUTION_BY_ADMINISTRATOR,
        cleared, null, null, null, null, null, conflict.toDelete().stream().map(chain::toStep).toList()));
    plan.add(new ResolutionStep(ResolutionStepKind.RESOLUTION_RECORD, ResolutionActor.RESOLUTION_BY_ADMINISTRATOR,
        recorded, (int) expected.stream().filter(Expected::isRecorded).count(), expected.size(), null, null, null,
        expected.stream().filter(step -> !step.isRecorded()).map(Expected::step).toList()));
    if (expected.stream().anyMatch(step -> step.step().event() == SecurityActionStepEvent.SPIN_OFF)) {
      plan.add(priceBasisStep(security, expected, recorded));
    }
    plan.add(applyStep(expected, recorded));
    return plan;
  }

  /** The applied count of an action is not used, because it leaves out the simulations and may be wrong. */
  private ResolutionStep reverseStep(List<SecurityAction> toDelete) {
    Set<Integer> tenants = new HashSet<>();
    List<SecurityActionStep> applied = new ArrayList<>();
    int obstacles = 0;
    for (SecurityAction action : toDelete) {
      List<SecurityActionApplication> active = applications
          .findBySecurityAction_IdSecurityActionAndReversedFalse(action.getIdSecurityAction());
      active.forEach(application -> tenants.add(application.getIdTenant()));
      obstacles += (int) active.stream().filter(application -> !isReversible(action, application)).count();
      if (!active.isEmpty()) {
        applied.add(chain.toStep(action));
      }
    }
    int clients = clientsAmong(tenants);
    return new ResolutionStep(ResolutionStepKind.RESOLUTION_REVERSE, ResolutionActor.RESOLUTION_BY_CLIENTS,
        tenants.isEmpty(), null, null, clients, tenants.size() - clients, obstacles, applied);
  }

  private boolean isReversible(SecurityAction action, SecurityActionApplication application) {
    return switch (action.getActionType()) {
    case ISIN_CHANGE -> isinChanges.isReversible(action, application);
    case MERGER -> mergers.isReversible(action, application);
    case SPIN_OFF -> spinOffs.isReversible(action, application);
    };
  }

  /** GT decides the price basis with the refresh of the parent; the administrator only when that finds none. */
  private ResolutionStep priceBasisStep(Security security, List<Expected> expected, boolean recorded) {
    List<Expected> spinOffSteps = expected.stream()
        .filter(step -> step.step().event() == SecurityActionStepEvent.SPIN_OFF).toList();
    List<Expected> open = spinOffSteps.stream().filter(step -> !isPriceBasisKnown(step)).toList();
    boolean refreshing = parentRefresh.isPending(security.getIdSecuritycurrency()) || expected.stream()
        .anyMatch(step -> step.isRecorded() && parentRefresh.isPending(step.security().getIdSecuritycurrency()));
    boolean byAdministrator = recorded && !refreshing && !open.isEmpty();
    return new ResolutionStep(ResolutionStepKind.RESOLUTION_PRICE_BASIS,
        byAdministrator ? ResolutionActor.RESOLUTION_BY_ADMINISTRATOR : ResolutionActor.RESOLUTION_BY_GT,
        recorded && !refreshing && open.isEmpty(), spinOffSteps.size() - open.size(), spinOffSteps.size(), null, null,
        null, open.stream().map(Expected::step).toList());
  }

  private static boolean isPriceBasisKnown(Expected spinOff) {
    return spinOff.isRecorded() && spinOff.action().getHistoryBasis() != null
        && spinOff.action().getHistoryBasis() != SpinOffHistoryBasis.UNDETERMINED;
  }

  /** Before the chain is recorded, the tenants are those that will be concerned by it. */
  private ResolutionStep applyStep(List<Expected> expected, boolean recorded) {
    Set<Integer> tenants = new HashSet<>();
    List<SecurityActionStep> open = new ArrayList<>();
    for (Expected step : expected) {
      Set<Integer> concerned = step.security() == null ? new HashSet<>() : concernedBy(step);
      if (step.isRecorded()) {
        applications.findBySecurityAction_IdSecurityActionAndReversedFalse(step.action().getIdSecurityAction())
            .forEach(application -> concerned.remove(application.getIdTenant()));
      }
      if (!step.isRecorded() || !concerned.isEmpty()) {
        open.add(step.step());
      }
      tenants.addAll(concerned);
    }
    int clients = clientsAmong(tenants);
    return new ResolutionStep(ResolutionStepKind.RESOLUTION_APPLY, ResolutionActor.RESOLUTION_BY_CLIENTS,
        recorded && tenants.isEmpty(), null, null, clients, tenants.size() - clients, null, open);
  }

  private Set<Integer> concernedBy(Expected step) {
    Integer idSecurity = step.security().getIdSecuritycurrency();
    LocalDate date = step.step().actionDate();
    return date == null ? new HashSet<>()
        : new HashSet<>(
            step.step().event() == SecurityActionStepEvent.ISIN_CHANGE ? support.tenantsOfIsinChange(idSecurity, date)
                : support.affectedTenants(idSecurity, date));
  }

  private int clientsAmong(Collection<Integer> tenants) {
    return (int) tenants.stream().filter(support::isMainClient).count();
  }

  private Expected compare(SecurityActionStep step) {
    Security security = securities.findByIsinAndCurrency(step.isinOld(), step.currencyOld());
    return new Expected(step, security, security == null ? null : chain.recordedAction(security, step).orElse(null));
  }

  // ---- the right chain

  /**
   * The actions GT should have recorded: what was reported from the instrument on, with one variant of every step, and
   * at the successor the spin-offs that were recorded for the old instrument although they are dated after its ISIN
   * change. Splits are no security actions and are left out.
   */
  private List<SecurityActionStep> expectedSteps(Security security, SecurityActionProposal proposal,
      Conflict conflict) {
    List<SecurityActionStep> pool = new ArrayList<>(proposal.steps());
    List<SecurityActionStep> expected = new ArrayList<>();
    Set<String> visited = new HashSet<>();
    String isin = security.getIsin();
    String currency = security.getCurrency();
    LocalDate from = null;
    while (isin != null && visited.add(isin + "|" + currency)) {
      List<SecurityActionStep> here = oneVariantEach(stepsAt(pool, isin, currency, from), conflict);
      Optional<SecurityActionStep> leaving = here.stream().filter(SecurityActionStep::endsInstrument).findFirst();
      here.stream().filter(step -> !step.endsInstrument()).forEach(expected::add);
      leaving.ifPresent(expected::add);
      if (visited.size() == 1) {
        leaving.ifPresent(step -> addMovedSpinOffs(pool, step, conflict.toDelete()));
      }
      isin = leaving.map(SecurityActionStep::isinNew).orElse(null);
      currency = leaving.map(SecurityActionStep::currencyNew).orElse(null);
      from = leaving.map(SecurityActionStep::actionDate).orElse(null);
    }
    return expected;
  }

  private static List<SecurityActionStep> stepsAt(List<SecurityActionStep> steps, String isin, String currency,
      LocalDate from) {
    return steps.stream().filter(step -> step.startsAt(isin, currency))
        .filter(step -> !step.event().isSplit() && step.event() != SecurityActionStepEvent.NAME_CHANGE)
        .filter(step -> from == null || step.actionDate() == null || !step.actionDate().isBefore(from))
        .sorted(SecurityActionStep.CHRONOLOGICAL).toList();
  }

  /**
   * Keeps one of the variants of a spin-off and one replacement of the instrument, whatever its date: the one that
   * contradicts a recorded action, otherwise the recorded one, otherwise the first.
   */
  private List<SecurityActionStep> oneVariantEach(List<SecurityActionStep> steps, Conflict conflict) {
    Map<String, List<SecurityActionStep>> variants = steps.stream()
        .collect(Collectors.groupingBy(step -> step.endsInstrument() ? "" : step.key()));
    return variants.values().stream()
        .map(same -> same.stream().filter(conflict.reported()::contains).findFirst()
            .or(() -> same.size() == 1 ? Optional.empty()
                : same.stream().filter(step -> compare(step).isRecorded()).findFirst())
            .orElse(same.getFirst()))
        .sorted(SecurityActionStep.CHRONOLOGICAL).toList();
  }

  private void addMovedSpinOffs(List<SecurityActionStep> pool, SecurityActionStep isinChange,
      List<SecurityAction> toDelete) {
    if (isinChange.isinNew() == null || isinChange.actionDate() == null) {
      return;
    }
    toDelete.stream()
        .filter(action -> action.getActionType() == SecurityActionType.SPIN_OFF
            && action.getActionDate().isAfter(isinChange.actionDate()))
        .map(chain::toStep)
        .map(step -> new SecurityActionStep(step.event(), step.actionDate(), isinChange.isinNew(),
            isinChange.currencyNew(), null, null, null, null, null, null, step.allotments(), List.of()))
        .filter(moved -> pool.stream().noneMatch(step -> step.key().equals(moved.key()))).forEach(pool::add);
  }
}
