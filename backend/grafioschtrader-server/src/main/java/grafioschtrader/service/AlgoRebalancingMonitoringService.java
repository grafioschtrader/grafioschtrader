package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.DataHelper;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.algo.RebalancingPlan;
import grafioschtrader.algo.strategy.model.AlgoStrategyImplementationType;
import grafioschtrader.algo.strategy.model.exposure.ExposureRegime;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.entities.AlgoAssetclass;
import grafioschtrader.entities.AlgoRecommendation;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.AlgoAssetclassJpaRepository;
import grafioschtrader.repository.AlgoRecommendationJpaRepository;
import grafioschtrader.repository.AlgoSecurityJpaRepository;
import grafioschtrader.repository.AlgoStrategyJpaRepository;
import grafioschtrader.repository.AlgoTopJpaRepository;
import grafioschtrader.types.AlgoRebalancingTrigger;
import grafioschtrader.types.AlgoSignalKind;

/**
 * Runs the live rebalancing pass for monitored hierarchies: decides which tenants are due, evaluates their assigned
 * hierarchy through {@link AlgoRebalancingService}, persists the stored plan and raises drift, breach and exposure
 * notifications.
 *
 * <p>
 * Separated from {@link AlgoRebalancingService} so that on-demand reports and historical replays depend only on the
 * plan calculation without pulling in recommendation persistence, alerting or scheduling state.
 * </p>
 */
@Service
public class AlgoRebalancingMonitoringService {

  private static final Logger log = LoggerFactory.getLogger(AlgoRebalancingMonitoringService.class);

  private final AlgoRebalancingService rebalancing;
  private final AlgoTopJpaRepository algoTopJpaRepository;
  private final AlgoAssetclassJpaRepository algoAssetclassJpaRepository;
  private final AlgoSecurityJpaRepository algoSecurityJpaRepository;
  private final AlgoStrategyJpaRepository algoStrategyJpaRepository;
  private final AlgoRecommendationJpaRepository algoRecommendationJpaRepository;
  private final AlgoRecommendationWriter algoRecommendationWriter;
  private final AlgoAlarmRecorder algoAlarmRecorder;
  private final AlgoMonitoringService algoMonitoringService;
  private final AlgoTopReadinessService readinessService;
  private final AlgoExposureMonitoringService exposureMonitoring;
  private final FeatureConfig features;

  public AlgoRebalancingMonitoringService(AlgoRebalancingService rebalancing, AlgoTopJpaRepository algoTopJpaRepository,
      AlgoAssetclassJpaRepository algoAssetclassJpaRepository, AlgoSecurityJpaRepository algoSecurityJpaRepository,
      AlgoStrategyJpaRepository algoStrategyJpaRepository,
      AlgoRecommendationJpaRepository algoRecommendationJpaRepository,
      AlgoRecommendationWriter algoRecommendationWriter, AlgoAlarmRecorder algoAlarmRecorder,
      AlgoMonitoringService algoMonitoringService, AlgoTopReadinessService readinessService,
      AlgoExposureMonitoringService exposureMonitoring, FeatureConfig features) {
    this.rebalancing = rebalancing;
    this.algoTopJpaRepository = algoTopJpaRepository;
    this.algoAssetclassJpaRepository = algoAssetclassJpaRepository;
    this.algoSecurityJpaRepository = algoSecurityJpaRepository;
    this.algoStrategyJpaRepository = algoStrategyJpaRepository;
    this.algoRecommendationJpaRepository = algoRecommendationJpaRepository;
    this.algoRecommendationWriter = algoRecommendationWriter;
    this.algoAlarmRecorder = algoAlarmRecorder;
    this.algoMonitoringService = algoMonitoringService;
    this.readinessService = readinessService;
    this.exposureMonitoring = exposureMonitoring;
    this.features = features;
  }

  /**
   * Whether any AlgoTop still owes an evaluation today. Deliberately cheap: it reads the run day of the stored plans
   * and values nothing, because it runs on the five minute scan that only decides whether to enqueue the real work.
   *
   * @return true when the assigned monitoring hierarchy of a tenant has a rebalancing strategy and no plan of today, or
   *         an exposure signal of it has a sample newer than its stored regime
   */
  @Transactional(readOnly = true)
  public boolean hasDueRebalancing() {
    return features.isAlgo() && algoTopJpaRepository.findAll().stream().anyMatch(this::isDueToday);
  }

  /**
   * Evaluates every tenant. This is the background pass. Only the hierarchy a tenant has assigned to monitoring gets a
   * stored plan; any other hierarchy, typically one kept for simulation, is compared on demand by the report and the
   * replay only, and a plan left over from an earlier assignment is removed here.
   */
  public void evaluateAll() {
    if (features.isAlgo()) {
      algoTopJpaRepository.findAll().forEach(algoTop -> {
        if (isMonitored(algoTop)) {
          evaluateOne(algoTop.getIdTenant(), algoTop, true);
        } else {
          algoRecommendationJpaRepository.deleteByIdTenantAndIdAlgoTop(algoTop.getIdTenant(), algoTop.getId());
        }
      });
    }
  }

  /**
   * Evaluates the assigned monitoring hierarchy of one tenant, whether or not a plan of today already exists. This is
   * what a user gets when asking for an evaluation by hand, where waiting for tomorrow would be an odd answer.
   *
   * @param idTenant the tenant to evaluate
   */
  public void evaluateForTenant(Integer idTenant) {
    if (features.isAlgo()) {
      // A draft strategy gets neither a stored plan nor a signal, exactly as in the daily pass; the report still
      // compares it on request.
      algoTopJpaRepository.findByIdTenantOrderByName(idTenant).stream()
          .filter(algoTop -> isMonitored(algoTop) && hasActivatableRebalancingStrategy(algoTop))
          .forEach(algoTop -> evaluateOne(idTenant, algoTop, false));
    }
  }

  /**
   * Replaces the previous plan of this AlgoTop, so the table holds one plan rather than the union of two.
   *
   * <p>
   * The plan is replaced on every daily evaluation, so the start of the periodic interval cannot be read off the run
   * day of the stored rows. A plan that is a checkpoint records its valuation day, traded or not; every plan in between
   * carries the last checkpoint over from the rows it replaces. Without this the interval restarted each day and never
   * elapsed again after the first evaluation.
   * </p>
   *
   * @param plan the plan to store
   */
  public void persist(RebalancingPlan plan) {
    LocalDate checkpoint = plan.periodicDue() ? plan.valuationDate()
        : algoRecommendationJpaRepository.findLastCheckpointDate(plan.idTenant(), plan.idAlgoTop()).orElse(null);
    Set<String> breaches = allocationBreaches(plan).stream().map(AllocationBreach::key).collect(Collectors.toSet());
    List<AlgoRecommendation> rows = plan.lines().stream()
        .map(line -> toEntity(plan, line, checkpoint, breaches.contains(lineKey(line.levelType(), line.idNode()))))
        .toList();
    algoRecommendationWriter.replace(plan.idTenant(), plan.idAlgoTop(), rows);
  }

  /**
   * A stored plan exists for monitoring: its checkpoint paces the periodic signal and its lines back the notification.
   * Both compare the hierarchy against the real holdings of the main tenant, which is meaningless for a hierarchy that
   * is not the assigned one.
   */
  private boolean isMonitored(AlgoTop algoTop) {
    return algoMonitoringService.isAssigned(algoTop.getIdTenant(), algoTop.getId());
  }

  /** Whether the AlgoTop carries a rebalancing strategy that is not a draft. */
  private boolean hasActivatableRebalancingStrategy(AlgoTop algoTop) {
    return algoStrategyJpaRepository
        .findByIdAlgoAssetclassSecurityAndIdTenant(algoTop.getIdAlgoAssetclassSecurity(), algoTop.getIdTenant())
        .stream()
        .anyMatch(s -> s.getAlgoStrategyImplementations() == AlgoStrategyImplementationType.AS_HOLDING_TOP_REBALANCING
            && s.isActivatable());
  }

  private boolean isDueToday(AlgoTop algoTop) {
    if (!isMonitored(algoTop) || !hasActivatableRebalancingStrategy(algoTop)) {
      return false;
    }
    return algoRecommendationJpaRepository.findLastRunDate(algoTop.getIdTenant(), algoTop.getIdAlgoAssetclassSecurity())
        .filter(LocalDate.now()::equals).isEmpty()
        || exposureMonitoring.hasNewSample(algoTop, AlgoRebalancingService.lastCompletedDay());
  }

  /**
   * One AlgoTop: build the plan, replace the stored one and notify when it asks for something. A configuration that
   * cannot be evaluated - no rebalancing strategy, weights that do not add up, a day that cannot be valued - is not an
   * error of the run: the other hierarchies are still evaluated, and the user sees the reason when opening the report.
   */
  private void evaluateOne(Integer idTenant, AlgoTop algoTop, boolean onlyWhenDue) {
    if (onlyWhenDue && !isDueToday(algoTop)) {
      return;
    }
    RebalancingPlan plan;
    LocalDate lastCompleted = AlgoRebalancingService.lastCompletedDay();
    AlgoExposureMonitoringService.Evaluation exposure = exposureMonitoring.evaluate(algoTop, lastCompleted);
    try {
      // An invalid or overlapping exposure signal blocks the readiness for rebalancing, so such a hierarchy is not
      // monitored rather than traded on a regime of the wrong signal.
      readinessService.requireReadyForRebalancing(algoTop, Locale.ROOT);
      plan = rebalancing.plan(idTenant, algoTop, lastCompleted, Locale.ROOT, null, rebalancing.repositoryPrices(),
          exposure.scales());
    } catch (DataViolationException e) {
      // A hierarchy that cannot be compared is not a failure of the run: the other hierarchies are still evaluated,
      // and the user is told the reason when opening the report. It is logged so that a configuration nobody looks at
      // does not stay quietly unevaluated forever. The regimes are still stored, silently, so the samples count as seen
      // and the five minute scan does not evaluate the same hierarchy again and again.
      log.info("Rebalancing of AlgoTop {} was skipped: {}", algoTop.getIdAlgoAssetclassSecurity(), e.getMessage());
      exposureMonitoring.store(idTenant, exposure);
      return;
    }
    // The breaches of the plan being replaced tell which ones are already known; read them before replacing it.
    Set<String> knownBreaches = algoRecommendationJpaRepository
        .findByIdTenantAndIdAlgoTopOrderByLevelTypeAscIdNodeAsc(idTenant, algoTop.getIdAlgoAssetclassSecurity())
        .stream().filter(AlgoRecommendation::isAllocationBreach).map(r -> lineKey(r.getLevelType(), r.getIdNode()))
        .collect(Collectors.toSet());
    // The plan is replaced every day so the allocation report stays current; only the signal waits for a checkpoint.
    persist(plan);
    if (plan.trigger() != AlgoRebalancingTrigger.NONE) {
      notifyActionable(plan, algoTop);
    }
    notifyAllocationBreaches(plan, algoTop, knownBreaches);
    exposureMonitoring.store(idTenant, exposure);
    notifyExposureSignals(plan, algoTop, exposure);
  }

  /**
   * Raises one notification per regime change of an exposure signal. The first determination of a regime - no stored
   * regime, a changed configuration or a newly assigned hierarchy - notifies only when it produces a trade for one of
   * its leaves; otherwise it is recorded silently. A trade still open on later evaluations raises nothing more.
   *
   * @param plan     the stored plan
   * @param algoTop  the monitored hierarchy
   * @param exposure the decisions the plan was built with
   */
  private void notifyExposureSignals(RebalancingPlan plan, AlgoTop algoTop,
      AlgoExposureMonitoringService.Evaluation exposure) {
    Set<Integer> traded = plan.lines().stream().filter(line -> line.signal() && line.actionable())
        .map(RebalancingPlan.Line::idSecuritycurrency).collect(Collectors.toSet());
    LocalDate today = LocalDate.now();
    for (var decision : exposure.decisions()) {
      if (!decision.changed() || decision.first() && decision.leaves().stream().noneMatch(traded::contains)) {
        continue;
      }
      List<Object> details = new ArrayList<>(
          List.of("strategy", decision.strategy().getIdAlgoRuleStrategy(), "observed", decision.observed().getName(),
              "regime", decision.regime(), "sampleDate", decision.sampleDate(), "price", decision.price()));
      decision.indicators().forEach((name, value) -> {
        details.add(name);
        details.add(value);
      });
      algoAlarmRecorder.record(
          new AlgoAlertScope(plan.idTenant(), decision.strategy(), decision.observed(), algoTop.getName(), true),
          AlgoSignalKind.EXPOSURE_SIGNAL, (byte) (decision.regime() == ExposureRegime.INVESTED ? 1 : -1),
          AlgoAlarmDetails.of(details.toArray()), today);
    }
  }

  private AlgoRecommendation toEntity(RebalancingPlan plan, RebalancingPlan.Line line, LocalDate checkpoint,
      boolean allocationBreach) {
    AlgoRecommendation row = new AlgoRecommendation();
    row.setIdTenant(plan.idTenant());
    row.setIdAlgoTop(plan.idAlgoTop());
    row.setIdAlgoStrategy(plan.idAlgoStrategy());
    row.setLevelType(line.levelType());
    row.setIdNode(line.idNode());
    row.setIdSecuritycurrency(line.idSecuritycurrency());
    row.setRunDate(LocalDate.now());
    row.setCheckpointDate(checkpoint);
    row.setValuationDate(plan.valuationDate());
    row.setCurrency(plan.currency());
    row.setDeviationPercentage(line.deviation());
    row.setRecommendedAction(line.action());
    row.setRecommendedAmount(line.recommendedAmount());
    row.setRecommendedUnits(line.recommendedUnits());
    row.setTriggerKind(plan.trigger());
    row.setRationale(line.rationale());
    row.setAllocationBreach(allocationBreach);
    return row;
  }

  /**
   * A line of a plan outside its allocation range.
   *
   * @param line  the plan line
   * @param lower lower limit of the range as a share of net equity
   * @param upper upper limit of the range as a share of net equity
   */
  record AllocationBreach(RebalancingPlan.Line line, Double lower, Double upper) {

    String key() {
      return lineKey(line.levelType(), line.idNode());
    }

    /** 1 above the range, -1 below it. */
    byte direction() {
      return line.rangeBreach();
    }
  }

  /** Identifies a plan line across two evaluations; also the line key of its alarm. */
  static String lineKey(String levelType, Integer idNode) {
    return levelType + ":" + idNode;
  }

  /**
   * The lines of a plan that are outside their allocation range, independent of whether a checkpoint is due. The
   * AlgoTop breaches above its upper limit, when net equity is not positive, and below an explicit lower limit; a class
   * when it lies outside its range, the same test that makes it traded at a checkpoint; an instrument when it lies
   * outside the range of its capacity within the class. An owned node breaches only a limit set explicitly on it.
   *
   * @param plan the evaluated plan
   * @return the breached lines in plan order
   */
  static List<AllocationBreach> allocationBreaches(RebalancingPlan plan) {
    List<AllocationBreach> breaches = new ArrayList<>();
    for (RebalancingPlan.Line line : plan.lines()) {
      if (line.rangeBreach() != 0) {
        breaches.add(new AllocationBreach(line, line.lowerPercentage(), line.upperPercentage()));
      }
    }
    return breaches;
  }

  /**
   * Reports every line that left its tolerance band since the plan it replaces. A line that stays outside for weeks is
   * reported once; it is reported again only after it has been inside in between. This is a notification only: it does
   * not make a checkpoint due, does not move the checkpoint date and does not propose a trade.
   *
   * @param plan          the plan just stored
   * @param algoTop       the monitored hierarchy
   * @param knownBreaches line keys that were already outside in the replaced plan
   */
  private void notifyAllocationBreaches(RebalancingPlan plan, AlgoTop algoTop, Set<String> knownBreaches) {
    List<AllocationBreach> breaches = allocationBreaches(plan).stream()
        .filter(breach -> !knownBreaches.contains(breach.key())).toList();
    if (breaches.isEmpty()) {
      return;
    }
    AlgoStrategy strategy = rebalancing.requireRebalancingStrategy(algoTop);
    LocalDate today = LocalDate.now();
    for (AllocationBreach breach : breaches) {
      RebalancingPlan.Line line = breach.line();
      algoAlarmRecorder.recordPlanLine(plan.idTenant(), strategy, algoTop.getName(),
          line.idSecuritycurrency() == null ? 0 : line.idSecuritycurrency(), line.label(),
          AlgoSignalKind.ALLOCATION_BREACH, breach.direction(), breach.key(),
          AlgoAlarmDetails.of("level", line.levelType(), "target", round2(line.targetPercentage()), "actual",
              round2(line.actualPercentage()), "lower", round2(breach.lower()), "upper", round2(breach.upper())),
          today);
    }
  }

  /**
   * Raises one signal per instrument the user can act on, reductions first. The order matters because executing an
   * increase before the matching reduction can breach the gross ceiling on the way, even though the end state does not.
   */
  private void notifyActionable(RebalancingPlan plan, AlgoTop algoTop) {
    AlgoStrategy strategy = rebalancing.requireRebalancingStrategy(algoTop);
    LocalDate today = LocalDate.now();
    Map<Integer, Security> securities = securitiesOf(algoTop);
    plan.lines().stream().filter(line -> line.actionable() && !line.signal() && line.idSecuritycurrency() != null)
        .sorted(Comparator.comparing((RebalancingPlan.Line line) -> !line.reducesExposure())).forEach(line -> {
          Security security = securities.get(line.idSecuritycurrency());
          if (security != null) {
            algoAlarmRecorder.record(new AlgoAlertScope(plan.idTenant(), strategy, security, algoTop.getName(), true),
                AlgoSignalKind.REBALANCE_DRIFT, (byte) (line.reducesExposure() ? 1 : -1), details(plan, line), today);
          }
        });
  }

  private Map<Integer, Security> securitiesOf(AlgoTop algoTop) {
    Map<Integer, Security> securities = new HashMap<>();
    for (AlgoAssetclass bucket : algoAssetclassJpaRepository
        .findByIdTenantAndIdAlgoAssetclassParent(algoTop.getIdTenant(), algoTop.getIdAlgoAssetclassSecurity())) {
      algoSecurityJpaRepository
          .findByIdAlgoSecurityParentAndIdTenant(bucket.getIdAlgoAssetclassSecurity(), algoTop.getIdTenant()).stream()
          .filter(m -> m.getSecurity() != null)
          .forEach(m -> securities.put(m.getSecurity().getIdSecuritycurrency(), m.getSecurity()));
    }
    return securities;
  }

  /** Locale independent JSON; {@link AlgoAlarmTextRenderer} renders it in the reader's language. */
  private static String details(RebalancingPlan plan, RebalancingPlan.Line line) {
    return AlgoAlarmDetails.of("trigger", plan.trigger(), "action", line.action(), "target",
        round2(line.targetPercentage()), "actual", round2(line.actualPercentage()), "deviation",
        round2(line.deviation()), "amount", round2(Optional.ofNullable(line.recommendedAmount()).orElse(0.0)),
        "currency", plan.currency(), "reason", line.rationale());
  }

  private static Double round2(Double value) {
    return value == null ? null : DataHelper.round(value, 2);
  }
}
