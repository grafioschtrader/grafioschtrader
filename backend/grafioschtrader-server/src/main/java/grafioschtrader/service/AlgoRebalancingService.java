package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.DataHelper;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.algo.RebalancingPlan;
import grafioschtrader.algo.strategy.model.AlgoStrategyImplementationType;
import grafioschtrader.algo.strategy.model.StrategyHelper;
import grafioschtrader.algo.strategy.model.alerts.AlertConfigAdapter;
import grafioschtrader.algo.strategy.model.rebalacing.RebalancingTop;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.entities.AlgoAssetclass;
import grafioschtrader.entities.AlgoRecommendation;
import grafioschtrader.entities.AlgoSecurity;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.AlgoAssetclassJpaRepository;
import grafioschtrader.repository.AlgoRecommendationJpaRepository;
import grafioschtrader.repository.AlgoSecurityJpaRepository;
import grafioschtrader.repository.AlgoStrategyJpaRepository;
import grafioschtrader.repository.AlgoTopJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.service.AlgoHistoricalValuationService.Position;
import grafioschtrader.service.AlgoHistoricalValuationService.Snapshot;
import grafioschtrader.types.AlgoRebalancingTrigger;
import grafioschtrader.types.AlgoRecommendationAction;
import grafioschtrader.types.AlgoSignalKind;

/**
 * Compares an AlgoTop against the holdings it describes and says what would restore the configured allocation.
 *
 * <p>
 * The service decides, it does not act. A live evaluation writes the plan and raises a notification; the portfolio is
 * changed by the user, through the ordinary transaction path. Historical replay and forward scenarios will drive the
 * same calculation with their own market observations, which is why the plan is built from a supplied snapshot rather
 * than from whatever the database happens to hold at the moment of the call.
 * </p>
 *
 * <p>
 * Two things are easy to get wrong here and are therefore stated once. The hierarchy stores <em>parent-relative</em>
 * weights, so a bucket at 50% of a 48.2% ceiling is 24.1% of equity and not 50% of anything the report shows; every
 * percentage this service produces has already been resolved against total net equity. And the quantity being allocated
 * is gross exposure, not net position value: a short position and a margin position contribute their notional to the
 * budget while contributing only their unrealised result to equity.
 * </p>
 */
@Service
public class AlgoRebalancingService {

  private static final Logger log = LoggerFactory.getLogger(AlgoRebalancingService.class);

  /** The line is inside its tolerance, so nothing is proposed. */
  public static final String REASON_WITHIN_TOLERANCE = "REBALANCE_WITHIN_TOLERANCE";
  /** The position holds more exposure than its target allows. */
  public static final String REASON_ABOVE_TARGET = "REBALANCE_ABOVE_TARGET";
  /** The position holds less exposure than its target allows. */
  public static final String REASON_BELOW_TARGET = "REBALANCE_BELOW_TARGET";
  /** A tactical bucket is below its target; only its own entry strategy may open that position. */
  public static final String REASON_TACTICAL_CEILING = "REBALANCE_TACTICAL_CEILING";
  /** The class is inside its tolerance but is reduced to pay for the purchase of an underweight class. */
  public static final String REASON_FUNDING_SOURCE = "REBALANCE_FUNDING_SOURCE";
  /** Gross exposure is already above the permitted ceiling, so no increase is proposed. */
  public static final String REASON_EXPOSURE_BREACH = "REBALANCE_EXPOSURE_BREACH";
  /** Net equity is not positive, so no exposure increasing order can be sized at all. */
  public static final String REASON_NON_POSITIVE_EQUITY = "REBALANCE_NON_POSITIVE_EQUITY";
  /** The monetary difference is known but the instrument has no usable price to turn it into units. */
  public static final String REASON_NO_PRICE = "REBALANCE_NO_PRICE";

  /** Percentage points below which a deviation is treated as rounding rather than as drift. */
  private static final double WEIGHT_EPSILON = 0.01;

  @Autowired
  private AlgoHistoricalValuationService valuation;

  @Autowired
  private AlgoTopJpaRepository algoTopJpaRepository;

  @Autowired
  private AlgoAssetclassJpaRepository algoAssetclassJpaRepository;

  @Autowired
  private AlgoSecurityJpaRepository algoSecurityJpaRepository;

  @Autowired
  private AlgoStrategyJpaRepository algoStrategyJpaRepository;

  @Autowired
  private AlgoRecommendationJpaRepository algoRecommendationJpaRepository;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private AlgoRecommendationWriter algoRecommendationWriter;

  @Autowired
  private AlgoAlarmRecorder algoAlarmRecorder;

  @Autowired
  private AlgoMonitoringService algoMonitoringService;

  @Autowired
  private AlgoTopReadinessService readinessService;

  @Autowired
  private MessageSource messageSource;

  @Autowired
  private FeatureConfig features;

  /**
   * The last completed day, which is the newest day a closing valuation may be asked for.
   * {@link AlgoHistoricalValuationService#validateDate(LocalDate)} rejects today, because an unfinished day has no
   * closing price and the plan would compare against a moving target.
   *
   * @return yesterday
   */
  public static LocalDate lastCompletedDay() {
    return LocalDate.now().minusDays(1);
  }

  /**
   * Builds the plan of one AlgoTop against the closing state of a day, reading prices from the historical repository.
   *
   * @param idTenant      tenant whose positions are compared; for a live evaluation the tenant that owns the AlgoTop
   * @param algoTop       the hierarchy that defines the targets
   * @param valuationDate completed day whose closing holdings and prices are used
   * @param locale        language of the bucket labels; nothing that reaches the database depends on it
   * @return the resolved comparison
   * @throws DataViolationException if the AlgoTop carries no rebalancing configuration, its weights do not add up, or
   *                                the day cannot be valued
   */
  @Transactional(readOnly = true)
  public RebalancingPlan plan(Integer idTenant, AlgoTop algoTop, LocalDate valuationDate, Locale locale) {
    return plan(idTenant, algoTop, valuationDate, locale, null);
  }

  /**
   * Builds the plan against a caller supplied date of the previous redeployment.
   *
   * <p>
   * The stored plan carries the day of the last live checkpoint, which is the right answer for a live evaluation and
   * the wrong one for a historical replay: a replay walks its own timeline, and asking the stored plan when it last
   * rebalanced would either make every replayed day due or none of them. A replay therefore remembers the day it last
   * redeployed and passes it in here.
   * </p>
   *
   * @param idTenant         tenant whose positions are compared
   * @param algoTop          the hierarchy that defines the targets
   * @param valuationDate    completed day whose closing holdings and prices are used
   * @param locale           language of the bucket labels
   * @param lastRebalancedOn day of the previous redeployment, or null to read it from the stored plan; a null value
   *                         together with no stored plan makes the interval due, as it does for a hierarchy that was
   *                         never evaluated
   * @return the resolved comparison
   */
  @Transactional(readOnly = true)
  public RebalancingPlan plan(Integer idTenant, AlgoTop algoTop, LocalDate valuationDate, Locale locale,
      LocalDate lastRebalancedOn) {
    return plan(idTenant, algoTop, valuationDate, locale, lastRebalancedOn,
        new AlgoHistoricalValuationService.ClosingPrices() {
          public Double close(Integer id, LocalDate date) {
            return closingPrice(id, date);
          }

          public Long volume(Integer id, LocalDate date) {
            return historyquoteJpaRepository.findFirstByIdSecuritycurrencyAndDateLessThanEqualOrderByDateDesc(id, date)
                .map(grafioschtrader.entities.Historyquote::getVolume).orElse(null);
          }
        });
  }

  /** Replay variant includes the run's unpaid income and bounded historical observations. */
  @Transactional(readOnly = true)
  public RebalancingPlan plan(Integer idTenant, AlgoTop algoTop, LocalDate valuationDate, Locale locale,
      LocalDate lastRebalancedOn, AlgoHistoricalValuationService.ClosingPrices market) {
    return plan(idTenant, algoTop, valuationDate, locale, lastRebalancedOn, market, ExposureScales.NONE);
  }

  @Transactional(readOnly = true)
  public RebalancingPlan plan(Integer idTenant, AlgoTop algoTop, LocalDate valuationDate, Locale locale,
      LocalDate lastRebalancedOn, AlgoHistoricalValuationService.ClosingPrices market, ExposureScales scales) {
    return evaluate(idTenant, algoTop, valuationDate, locale, lastRebalancedOn, market, Construction.CHECKPOINT,
        Set.of(), scales);
  }

  /**
   * Completes the purchases a checkpoint decided but could not pay for on its own day. The classes the checkpoint
   * triggered are sized towards their target again without asking the tolerance a second time: a partial fill may
   * already have pulled such a class back inside its band, and the decision of the checkpoint was to reach the target,
   * not merely to re-enter the band. All other classes are compared as on any other day.
   *
   * @param idTenant         tenant whose positions are compared
   * @param algoTop          the hierarchy that defines the targets
   * @param valuationDate    completed day whose closing holdings and prices are used
   * @param locale           language of the bucket labels
   * @param lastRebalancedOn day of the checkpoint being completed
   * @param market           the replay's observations
   * @param committed        ids of the AlgoAssetclass nodes the checkpoint triggered and left short
   * @return the resolved comparison
   */
  @Transactional(readOnly = true)
  public RebalancingPlan followUpPlan(Integer idTenant, AlgoTop algoTop, LocalDate valuationDate, Locale locale,
      LocalDate lastRebalancedOn, AlgoHistoricalValuationService.ClosingPrices market, Set<Integer> committed) {
    return followUpPlan(idTenant, algoTop, valuationDate, locale, lastRebalancedOn, market, committed,
        ExposureScales.NONE);
  }

  @Transactional(readOnly = true)
  public RebalancingPlan followUpPlan(Integer idTenant, AlgoTop algoTop, LocalDate valuationDate, Locale locale,
      LocalDate lastRebalancedOn, AlgoHistoricalValuationService.ClosingPrices market, Set<Integer> committed,
      ExposureScales scales) {
    return evaluate(idTenant, algoTop, valuationDate, locale, lastRebalancedOn, market, Construction.CHECKPOINT,
        committed, scales);
  }

  /**
   * Plan of the initial purchase, without the periodic selection cap. The first attempt fills the exact targets. A
   * follow-up attempt only completes what is really missing: an instrument not held yet, or one outside its security
   * band. An order is decided at one close and filled at the next, so the prices move in between and the exact target
   * is never met; chasing it every day would only produce small orders whose fees exceed any benefit.
   *
   * @param idTenant tenant whose positions are compared
   * @param algoTop  the hierarchy that defines the targets
   * @param date     completed day whose closing holdings and prices are used
   * @param locale   language of the bucket labels
   * @param market   the replay's observations
   * @param followUp true from the second attempt of the purchase phase on, which applies the security bands
   * @return the resolved comparison
   */
  @Transactional(readOnly = true)
  public RebalancingPlan initialPlan(Integer idTenant, AlgoTop algoTop, LocalDate date, Locale locale,
      AlgoHistoricalValuationService.ClosingPrices market, boolean followUp) {
    return initialPlan(idTenant, algoTop, date, locale, market, followUp, ExposureScales.NONE);
  }

  @Transactional(readOnly = true)
  public RebalancingPlan initialPlan(Integer idTenant, AlgoTop algoTop, LocalDate date, Locale locale,
      AlgoHistoricalValuationService.ClosingPrices market, boolean followUp, ExposureScales scales) {
    return evaluate(idTenant, algoTop, date, locale, date, market,
        followUp ? Construction.INITIAL_BANDED : Construction.INITIAL_EXACT, Set.of(), scales);
  }

  /** How the security lines of a plan are sized. */
  private enum Construction {
    /** Periodic rebalancing: class tolerance, selection cap and security bands of the allocator. */
    CHECKPOINT,
    /** First attempt of the initial purchase: every instrument to its exact target. */
    INITIAL_EXACT,
    /** Follow-up attempt of the initial purchase: only instruments not held yet or outside their security band. */
    INITIAL_BANDED
  }

  private RebalancingPlan evaluate(Integer idTenant, AlgoTop algoTop, LocalDate valuationDate, Locale locale,
      LocalDate lastRebalancedOn, AlgoHistoricalValuationService.ClosingPrices market, Construction construction,
      Set<Integer> committed, ExposureScales scales) {
    if (market.allocation() != null)
      algoTop = market.allocation().top(algoTop);
    AlgoStrategy strategy = requireRebalancingStrategy(algoTop);
    RebalancingTop config = requireConfig(strategy, algoTop);
    Snapshot snapshot = valuation.value(idTenant, valuationDate, market, targetCurrencies(algoTop, market));
    snapshot.requireAvailable();
    return build(idTenant, algoTop, strategy, config, snapshot, valuationDate, locale, lastRebalancedOn, market,
        construction, committed, scales);
  }

  /**
   * The currencies of every instrument the hierarchy targets. A target not yet held still needs its exchange rate to be
   * sized, and the valuation otherwise only converts the currencies of existing cash accounts and positions - so an
   * environment without an account in the instrument's currency would never buy it, although the purchase converts
   * inside the trade.
   *
   * @param algoTop the hierarchy, already replaced by the replay's allocation when one is in effect
   * @param market  the observations, whose allocation may override buckets and members
   * @return the instrument currencies, possibly empty
   */
  private Set<String> targetCurrencies(AlgoTop algoTop, AlgoHistoricalValuationService.ClosingPrices market) {
    List<AlgoAssetclass> buckets = algoAssetclassJpaRepository
        .findByIdTenantAndIdAlgoAssetclassParent(algoTop.getIdTenant(), algoTop.getIdAlgoAssetclassSecurity());
    if (market.allocation() != null)
      buckets = market.allocation().buckets(buckets);
    Set<String> currencies = new TreeSet<>();
    for (AlgoAssetclass bucket : buckets) {
      List<AlgoSecurity> members = algoSecurityJpaRepository
          .findByIdAlgoSecurityParentAndIdTenant(bucket.getIdAlgoAssetclassSecurity(), algoTop.getIdTenant());
      if (market.allocation() != null)
        members = market.allocation().securities(members);
      members.stream().map(AlgoSecurity::getSecurity).filter(Objects::nonNull)
          .forEach(security -> currencies.add(security.getCurrency()));
    }
    return currencies;
  }

  /**
   * Builds the plan of one AlgoTop identified by id, checking that it belongs to the given configuration owner. This is
   * the entry point of the report endpoint, where the id arrives from the browser.
   *
   * @param idTenant      tenant whose positions are compared
   * @param idOwnerTenant tenant that owns the hierarchy, which is the main tenant even in a simulation
   * @param idAlgoTop     the requested AlgoTop
   * @param valuationDate completed day whose closing holdings and prices are used
   * @param locale        language of the bucket labels
   * @return the resolved comparison
   * @throws DataViolationException if the AlgoTop does not exist for that owner, or the plan cannot be built
   */
  @Transactional(readOnly = true)
  public RebalancingPlan planById(Integer idTenant, Integer idOwnerTenant, Integer idAlgoTop, LocalDate valuationDate,
      Locale locale) {
    AlgoTop algoTop = algoTopJpaRepository.findByIdTenantAndIdAlgoAssetclassSecurity(idOwnerTenant, idAlgoTop);
    if (algoTop == null) {
      throw AlgoHistoricalValuationService.invalid("id.algo.top", "simulation.algotop.not.found", idAlgoTop);
    }
    // Refused before anything is valued, with the finding named, rather than failing inside the plan.
    readinessService.requireReadyForRebalancing(algoTop, locale);
    return plan(idTenant, algoTop, valuationDate, locale);
  }

  private Double closingPrice(Integer idSecuritycurrency, LocalDate asOf) {
    var result = historyquoteJpaRepository.getIdDateCloseByIdsAndDate(List.of(idSecuritycurrency), asOf);
    return result.isEmpty() ? null : result.getFirst().getClose();
  }

  /**
   * Whether the hierarchy carries a rebalancing strategy at all. A caller that treats an unconfigured hierarchy as an
   * ordinary case asks this first, so that everything {@link #plan} still refuses is a real impediment worth reporting
   * rather than a configuration decision to be passed over in silence.
   *
   * @param algoTop the hierarchy to look at
   * @return true when a rebalancing strategy is defined on its top level
   */
  @Transactional(readOnly = true)
  public boolean hasRebalancingStrategy(AlgoTop algoTop) {
    return findRebalancingStrategy(algoTop).isPresent();
  }

  /**
   * The configured checkpoints per year, for the start profile of the simulation run log.
   *
   * @param algoTop the hierarchy to look at
   * @return the configured value, or null when the hierarchy has no rebalancing strategy or no readable configuration
   */
  @Transactional(readOnly = true)
  public Integer checkpointsPerYear(AlgoTop algoTop) {
    return findRebalancingStrategy(algoTop).map(strategy -> AlertConfigAdapter.read(strategy, RebalancingTop.class))
        .map(RebalancingTop::getTimePeriodPerYear).orElse(null);
  }

  private AlgoStrategy requireRebalancingStrategy(AlgoTop algoTop) {
    return findRebalancingStrategy(algoTop).orElseThrow(() -> AlgoHistoricalValuationService.invalid("id.algo.top",
        "algo.rebalancing.not.configured", algoTop.getName()));
  }

  private RebalancingTop requireConfig(AlgoStrategy strategy, AlgoTop algoTop) {
    RebalancingTop config = AlertConfigAdapter.read(strategy, RebalancingTop.class);
    if (config == null || config.getThresholdPercentage() == null || config.getTimePeriodPerYear() == null
        || !Double.isFinite(config.getSecurityDeviationPercentage())) {
      throw AlgoHistoricalValuationService.invalid("algo.rebalancing.not.configured", algoTop.getName());
    }
    return config;
  }

  /**
   * Calendar days between two checkpoints of this configuration. The configured value is redeployments per year, which
   * is the natural way to express the intention but not a quantity a day can be compared against.
   *
   * @param config the rebalancing configuration of the hierarchy
   * @return the interval, at least one day
   */
  public static long checkpointInterval(RebalancingTop config) {
    return Math.max(1, Math.round(365.0 / config.getTimePeriodPerYear()));
  }

  /**
   * The first valuation day on which the next periodic checkpoint of a hierarchy falls due, for a summary that only
   * holds the stored checkpoint and should not value anything.
   *
   * @param algoTop the hierarchy whose rebalancing configuration sets the interval
   * @param last    the last recorded checkpoint, or null when none exists
   * @return the due day, or null without a last checkpoint or without a usable rebalancing configuration
   */
  @Transactional(readOnly = true)
  public LocalDate nextCheckpointDate(AlgoTop algoTop, LocalDate last) {
    if (last == null) {
      return null;
    }
    try {
      return last.plusDays(checkpointInterval(requireConfig(requireRebalancingStrategy(algoTop), algoTop)));
    } catch (DataViolationException e) {
      return null;
    }
  }

  /**
   * The display name of a bucket, exactly as the rebalancing report labels it: its own name, otherwise the translated
   * asset class it stands for.
   *
   * @param idBucket id of the AlgoAssetclass node
   * @param locale   language of an asset class label
   * @return the label, or null when the bucket no longer exists
   */
  @Transactional(readOnly = true)
  public String bucketLabel(Integer idBucket, Locale locale) {
    return algoAssetclassJpaRepository.findById(idBucket).map(bucket -> label(bucket, locale)).orElse(null);
  }

  /**
   * Whether the allocation of this hierarchy is to be compared on that day at all.
   *
   * <p>
   * This exists separately from {@link #plan} because it is the cheap half of the question. Building a plan values
   * every position and reads a closing quote per instrument and per currency pair; asking the interval first means a
   * run of a thousand days with four redeployments per year pays for twelve of those valuations instead of a thousand.
   * A caller that already holds a plan reads {@link RebalancingPlan#periodicDue()} instead.
   * </p>
   *
   * @param idTenant         tenant whose positions would be compared
   * @param algoTop          the hierarchy that defines the targets
   * @param valuationDate    the day in question
   * @param lastRebalancedOn day of the previous redeployment, or null to read it from the stored plan; a null value
   *                         together with no stored plan makes the checkpoint due, which is how an environment that has
   *                         never been rebalanced reaches its targets on its first day
   * @return true when the interval has elapsed
   * @throws DataViolationException if the hierarchy carries no rebalancing configuration
   */
  @Transactional(readOnly = true)
  public boolean isCheckpointDue(Integer idTenant, AlgoTop algoTop, LocalDate valuationDate,
      LocalDate lastRebalancedOn) {
    return isCheckpointDue(idTenant, algoTop, requireConfig(requireRebalancingStrategy(algoTop), algoTop),
        valuationDate, lastRebalancedOn);
  }

  private Optional<AlgoStrategy> findRebalancingStrategy(AlgoTop algoTop) {
    return algoStrategyJpaRepository
        .findByIdAlgoAssetclassSecurityAndIdTenant(algoTop.getIdAlgoAssetclassSecurity(), algoTop.getIdTenant())
        .stream()
        .filter(s -> s.getAlgoStrategyImplementations() == AlgoStrategyImplementationType.AS_HOLDING_TOP_REBALANCING)
        .findFirst();
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Plan construction
  // ---------------------------------------------------------------------------------------------------------------

  private RebalancingPlan build(Integer idTenant, AlgoTop algoTop, AlgoStrategy strategy, RebalancingTop config,
      Snapshot snapshot, LocalDate valuationDate, Locale locale, LocalDate lastRebalancedOn,
      AlgoHistoricalValuationService.ClosingPrices market, Construction construction, Set<Integer> committed,
      ExposureScales scales) {
    boolean initial = construction != Construction.CHECKPOINT;
    double equity = snapshot.equity();
    double gross = snapshot.grossExposure();
    double topPercentage = requiredWeight(algoTop.getPercentage(), algoTop.getName());
    double budget = AlgoExposureBudget.amount(equity, topPercentage);
    double tolerance = config.getThresholdPercentage();
    boolean breach = equity <= 0 || gross > budget + Math.abs(equity) * WEIGHT_EPSILON / 100.0;

    Map<Integer, Double> exposure = exposureBySecurity(snapshot);
    Map<Integer, Double> signed = signedValueBySecurity(snapshot);
    UnitValues unitValue = new UnitValues(snapshot, unitValueBySecurity(snapshot), market);
    List<AlgoAssetclass> buckets = sortedBuckets(algoTop, locale);
    if (market.allocation() != null)
      buckets = market.allocation().buckets(buckets);
    requireWeightsComplete(buckets.stream().map(AlgoAssetclass::getPercentage).toList(), algoTop.getName());

    List<RebalancingPlan.Line> lines = new ArrayList<>();
    List<RebalancingPlan.ClassAdjustment> adjustments = new ArrayList<>();
    lines.add(topLine(algoTop, topPercentage, equity, gross, breach));
    double cash = equity - snapshot.positions().stream().mapToDouble(p -> p.closingValue() * fx(snapshot, p)).sum();
    List<RebalancingPlan.Line> frozenLines = new ArrayList<>();
    List<BucketInput> inputs = bucketInputs(algoTop, buckets, topPercentage, exposure, locale, market, scales,
        frozenLines, equity);
    Map<Integer, Double> funding = initial || breach ? Map.of()
        : fundingSales(inputs, equity, budget, config, committed, cash);
    double unusedTactical = 0;
    for (BucketInput input : inputs) {
      AlgoAssetclass bucket = input.bucket();
      List<AlgoSecurity> members = input.members();
      boolean tactical = input.tactical();
      double bucketTargetPercentage = input.targetPercentage();
      double bucketActual = input.actual();
      boolean bucketShort = classExposure(members, signed) < 0;
      lines.add(line(StrategyHelper.ASSET_CLASS_LEVEL_LETTER, bucket.getIdAlgoAssetclassSecurity(),
          algoTop.getIdAlgoAssetclassSecurity(), null, label(bucket, locale), tactical, bucketTargetPercentage,
          bucketActual, equity, tolerance * topPercentage / 100, breach, bucketShort, null));
      if (tactical) {
        unusedTactical += Math.max(0, equity * bucketTargetPercentage / 100.0 - bucketActual);
      }
      if (initial) {
        // The band is set in percentage points of the class target; line() compares against equity.
        double band = construction == Construction.INITIAL_BANDED
            ? securityBand(bucket, config) * bucketTargetPercentage / 100
            : 0;
        lines.addAll(securityLines(algoTop, bucket, members, bucketTargetPercentage, equity, band, breach, tactical,
            exposure, signed, unitValue, valuationDate, locale));
      } else {
        allocateClass(algoTop, bucket, members, config, bucketTargetPercentage, bucketActual, equity, budget, breach,
            tactical, committed.contains(bucket.getId()), funding.getOrDefault(bucket.getId(), 0.0), bucketShort,
            exposure, signed, unitValue, valuationDate, locale, market, lines, adjustments);
      }
    }
    lines.addAll(frozenLines);
    boolean driftDue = lines.stream().anyMatch(RebalancingPlan.Line::actionable);
    LocalDate lastCheckpoint = lastCheckpoint(idTenant, algoTop, lastRebalancedOn);
    LocalDate nextCheckpoint = lastCheckpoint == null ? null : lastCheckpoint.plusDays(checkpointInterval(config));
    boolean periodicDue = nextCheckpoint == null || !valuationDate.isBefore(nextCheckpoint);
    return new RebalancingPlan(idTenant, algoTop.getIdAlgoAssetclassSecurity(), strategy.getIdAlgoRuleStrategy(),
        algoTop.getName(), valuationDate, snapshot.currency(), equity, cash, gross, budget, unusedTactical,
        topPercentage, tolerance, breach, periodicDue, driftDue, lines, adjustments, lastCheckpoint, nextCheckpoint);
  }

  /** One bucket of the hierarchy with its members and its resolved target and actual exposure. */
  record BucketInput(AlgoAssetclass bucket, List<AlgoSecurity> members, boolean tactical, double targetPercentage,
      double actual) {
  }

  private List<BucketInput> bucketInputs(AlgoTop algoTop, List<AlgoAssetclass> buckets, double topPercentage,
      Map<Integer, Double> exposure, Locale locale, AlgoHistoricalValuationService.ClosingPrices market,
      ExposureScales scales, List<RebalancingPlan.Line> frozenLines, double equity) {
    List<BucketInput> inputs = new ArrayList<>();
    for (AlgoAssetclass bucket : buckets) {
      List<AlgoSecurity> members = algoSecurityJpaRepository
          .findByIdAlgoSecurityParentAndIdTenant(bucket.getIdAlgoAssetclassSecurity(), algoTop.getIdTenant());
      if (market.allocation() != null)
        members = market.allocation().securities(members);
      requireWeightsComplete(members.stream().map(AlgoSecurity::getPercentage).toList(), label(bucket, locale));
      boolean tactical = isTactical(bucket, members, algoTop.getIdTenant());
      double classTarget = topPercentage * requiredWeight(bucket.getPercentage(), label(bucket, locale)) / 100;
      for (AlgoSecurity member : members) {
        if (member.getSecurity() != null && scales.frozen().contains(member.getSecurity().getId())) {
          double actual = actualOf(member, exposure);
          frozenLines.add(new RebalancingPlan.Line(StrategyHelper.SECURITY_LEVEL_LETTER, member.getId(), bucket.getId(),
              member.getSecurity().getId(), member.getSecurity().getName(), false, null,
              equity > 0 ? actual / equity * 100 : null, null, null, actual, AlgoRecommendationAction.REBALANCE_HOLD,
              null, null, "REBALANCE_EXPOSURE_FROZEN"));
        }
      }
      var scaled = scaleMembers(members, scales);
      inputs.add(new BucketInput(bucket, scaled.members(), tactical, classTarget * scaled.fraction(),
          classExposure(scaled.members(), exposure)));
    }
    return inputs;
  }

  record ScaledMembers(List<AlgoSecurity> members, double fraction) {
  }

  /** Detached weights preserve the raw hierarchy while leaving every uninvested share in cash. */
  static ScaledMembers scaleMembers(List<AlgoSecurity> members, ExposureScales scales) {
    if (members.stream().noneMatch(m -> m.getSecurity() != null
        && (scales.scale().containsKey(m.getSecurity().getId()) || scales.frozen().contains(m.getSecurity().getId()))))
      return new ScaledMembers(members, 1);
    List<AlgoSecurity> active = members.stream()
        .filter(m -> m.getSecurity() == null || !scales.frozen().contains(m.getSecurity().getId())).toList();
    double total = active.stream().mapToDouble(m -> m.getPercentage()
        * (m.getSecurity() == null ? 1 : scales.scale().getOrDefault(m.getSecurity().getId(), 1.0))).sum();
    double raw = active.stream().mapToDouble(m -> m.getPercentage()).sum();
    List<AlgoSecurity> result = new ArrayList<>();
    for (AlgoSecurity member : active) {
      AlgoSecurity copy = new AlgoSecurity();
      org.springframework.beans.BeanUtils.copyProperties(member, copy);
      double scale = member.getSecurity() == null ? 1 : scales.scale().getOrDefault(member.getSecurity().getId(), 1.0);
      copy.setPercentage((float) (total > 0 ? member.getPercentage() * scale / total * 100
          : raw > 0 ? member.getPercentage() / raw * 100 : 100.0 / active.size()));
      result.add(copy);
    }
    return new ScaledMembers(result, total / 100);
  }

  public record ExposureTarget(Security security, double strategicTarget, double exposure, Double unitValue) {
  }

  public record ExposureTargets(Map<Integer, ExposureTarget> securities, double cash) {
  }

  /** Unscaled strategic amounts from the same closing valuation and allocation as the rebalancing plan. */
  @Transactional(readOnly = true)
  public ExposureTargets exposureTargets(Integer idTenant, AlgoTop algoTop, LocalDate date,
      AlgoHistoricalValuationService.ClosingPrices market, Set<Integer> securities) {
    if (market.allocation() != null)
      algoTop = market.allocation().top(algoTop);
    Snapshot snapshot = valuation.value(idTenant, date, market, targetCurrencies(algoTop, market));
    snapshot.requireAvailable();
    Map<Integer, Double> exposure = exposureBySecurity(snapshot);
    UnitValues units = new UnitValues(snapshot, unitValueBySecurity(snapshot), market);
    Map<Integer, ExposureTarget> result = new LinkedHashMap<>();
    List<AlgoAssetclass> buckets = algoAssetclassJpaRepository
        .findByIdTenantAndIdAlgoAssetclassParent(algoTop.getIdTenant(), algoTop.getId());
    if (market.allocation() != null)
      buckets = market.allocation().buckets(buckets);
    for (var bucket : buckets) {
      var members = algoSecurityJpaRepository.findByIdAlgoSecurityParentAndIdTenant(bucket.getId(),
          algoTop.getIdTenant());
      if (market.allocation() != null)
        members = market.allocation().securities(members);
      for (var member : members) {
        Security security = member.getSecurity();
        if (security == null || !securities.contains(security.getId()))
          continue;
        double target = Math.max(0, snapshot.equity()) * algoTop.getPercentage() * bucket.getPercentage()
            * member.getPercentage() / 1_000_000;
        var prior = result.get(security.getId());
        result.put(security.getId(),
            new ExposureTarget(security, target + (prior == null ? 0 : prior.strategicTarget()),
                exposure.getOrDefault(security.getId(), 0.0), units.of(security, date)));
      }
    }
    double cash = snapshot.equity()
        - snapshot.positions().stream().mapToDouble(p -> p.closingValue() * fx(snapshot, p)).sum();
    cash -= market.receivables(date).entrySet().stream()
        .mapToDouble(e -> e.getValue() * snapshot.fx().getOrDefault(e.getKey(), 0.0)).sum();
    return new ExposureTargets(result, Math.max(0, cash));
  }

  /** Whether a class gap is large enough to be traded: beyond the tolerance, or committed by an earlier checkpoint. */
  private static boolean isTriggered(double gap, double budget, RebalancingTop config, boolean committed) {
    return Math.abs(gap) > 1e-8
        && (committed || budget <= 0 || Math.abs(gap) > budget * config.getThresholdPercentage() / 100 + 1e-8);
  }

  /**
   * The sales that pay for the purchases of the triggered classes when the cash of the portfolio does not. A
   * rebalancing redistributes what is invested rather than bringing in new money, so the purchase of an underweight
   * class is financed out of the overweight ones - also when each of them is still inside its own tolerance, which is
   * the usual case in a fully invested portfolio: the overweight that mirrors one large underweight is spread over
   * several classes. The missing amount is taken from every overweight class in proportion to its overweight, and never
   * more than that overweight, so no class is pushed below its own target.
   *
   * @param inputs    the buckets of the hierarchy
   * @param equity    net equity of the portfolio
   * @param budget    investment budget the tolerance is measured against
   * @param config    the rebalancing configuration
   * @param committed classes an earlier checkpoint already decided, which count as triggered
   * @param cash      cash of the portfolio in tenant currency, available to the purchases first
   * @return the exposure reduction per AlgoAssetclass id, empty when the cash suffices or nothing is overweight
   */
  static Map<Integer, Double> fundingSales(List<BucketInput> inputs, double equity, double budget,
      RebalancingTop config, Set<Integer> committed, double cash) {
    double net = 0;
    Map<Integer, Double> overweight = new HashMap<>();
    for (BucketInput input : inputs) {
      if (input.tactical()) {
        continue;
      }
      double gap = Math.max(0, equity * input.targetPercentage() / 100) - input.actual();
      if (isTriggered(gap, budget, config, committed.contains(input.bucket().getId()))) {
        net += gap;
      } else if (gap < -1e-8) {
        overweight.put(input.bucket().getId(), -gap);
      }
    }
    double shortfall = net - Math.max(0, cash);
    double total = overweight.values().stream().mapToDouble(Double::doubleValue).sum();
    if (shortfall <= 1e-8 || total <= 1e-8) {
      return Map.of();
    }
    double share = Math.min(1, shortfall / total);
    Map<Integer, Double> sales = new HashMap<>();
    overweight.forEach((id, amount) -> sales.put(id, amount * share));
    return sales;
  }

  /** The parent decides the adjustment; securities only decide where that adjustment can be placed. */
  private void allocateClass(AlgoTop top, AlgoAssetclass bucket, List<AlgoSecurity> members, RebalancingTop config,
      double targetPercentage, double actual, double equity, double budget, boolean breach, boolean tactical,
      boolean committed, double funding, boolean shortClass, Map<Integer, Double> exposure, Map<Integer, Double> signed,
      UnitValues unitValues, LocalDate date, Locale locale, AlgoHistoricalValuationService.ClosingPrices market,
      List<RebalancingPlan.Line> lines, List<RebalancingPlan.ClassAdjustment> adjustments) {
    requireWeightsComplete(members.stream().map(AlgoSecurity::getPercentage).toList(), label(bucket, locale));
    double target = Math.max(0, equity * targetPercentage / 100);
    double gap = target - actual;
    double drift = budget > 0 ? -gap / budget * 100 : actual > 0 ? 100 : 0;
    double band = securityBand(bucket, config);
    int limit = bucket.getMaxTradedSecuritiesPerAssetclass() == null ? config.getMaxTradedSecuritiesPerAssetclass()
        : bucket.getMaxTradedSecuritiesPerAssetclass();
    boolean triggered = isTriggered(gap, budget, config, committed);
    boolean funds = !triggered && !tactical && funding > 1e-8;
    String blocked = tactical ? REASON_TACTICAL_CEILING
        : gap > 0 && breach ? (equity <= 0 ? REASON_NON_POSITIVE_EQUITY : REASON_EXPOSURE_BREACH) : null;
    boolean trades = (triggered || funds) && blocked == null;
    ClassMembers prepared = classMembers(members, exposure, unitValues, date, market, trades);
    List<AlgoClassRebalancingAllocator.Candidate> candidates = prepared.candidates();
    double requested = triggered ? gap : funds ? -funding : 0;
    var allocation = trades
        ? AlgoClassRebalancingAllocator.allocateAmount(target, requested, band, limit, candidates, top.getId(),
            bucket.getId(), date)
        : new AlgoClassRebalancingAllocator.Selection(Map.of(), requested, blocked);
    adjustments.add(new RebalancingPlan.ClassAdjustment(bucket.getId(), drift, band, limit, requested,
        requested - allocation.residual(), allocation.residual(), allocation.reason()));
    replaceClassLine(lines, drift, requested - allocation.residual(),
        allocation.reason() == null && funds ? REASON_FUNDING_SOURCE : allocation.reason(), shortClass);
    for (var candidate : candidates) {
      AlgoSecurity member = prepared.byId().get(candidate.idSecurity());
      lines.add(selectedLine(bucket, member, targetPercentage * candidate.weight() / 100, target, equity, candidate,
          signed.getOrDefault(candidate.idSecurity(), 0.0) < 0, unitValues.of(member.getSecurity(), date),
          allocation.changes().get(candidate.idSecurity()), tactical,
          !triggered && !funds ? REASON_WITHIN_TOLERANCE : blocked != null ? blocked : "REBALANCE_NOT_SELECTED"));
    }
  }

  /** Security band of a class in percentage points of its target: the class override, else the strategy default. */
  private static double securityBand(AlgoAssetclass bucket, RebalancingTop config) {
    return bucket.getSecurityDeviationPercentage() == null ? config.getSecurityDeviationPercentage()
        : bucket.getSecurityDeviationPercentage();
  }

  private record ClassMembers(Map<Integer, AlgoSecurity> byId,
      List<AlgoClassRebalancingAllocator.Candidate> candidates) {
  }

  /** Multiple account assignments of an instrument share one exposure, target weight and selection slot. */
  private ClassMembers classMembers(List<AlgoSecurity> members, Map<Integer, Double> exposure, UnitValues unitValues,
      LocalDate date, AlgoHistoricalValuationService.ClosingPrices market, boolean needVolume) {
    Map<Integer, AlgoSecurity> distinct = new LinkedHashMap<>();
    Map<Integer, Double> weights = new LinkedHashMap<>();
    for (AlgoSecurity member : members) {
      if (member.getSecurity() != null) {
        int id = member.getSecurity().getIdSecuritycurrency();
        distinct.putIfAbsent(id, member);
        weights.merge(id, requiredWeight(member.getPercentage(), member.getSecurity().getName()), Double::sum);
      }
    }
    List<AlgoClassRebalancingAllocator.Candidate> candidates = new ArrayList<>();
    distinct.forEach((id, member) -> {
      Security security = member.getSecurity();
      Double unit = unitValues.of(security, date);
      boolean eligible = unit != null && Double.isFinite(unit) && unit > 0
          && (security.getActiveFromDate() == null || !date.isBefore(security.getActiveFromDate()))
          && (security.getActiveToDate() == null || !date.isAfter(security.getActiveToDate()));
      candidates.add(new AlgoClassRebalancingAllocator.Candidate(id, weights.get(id), exposure.getOrDefault(id, 0.0),
          needVolume && eligible ? market.volume(id, date) : null, eligible));
    });
    return new ClassMembers(distinct, candidates);
  }

  private static double classExposure(List<AlgoSecurity> members, Map<Integer, Double> exposure) {
    return members.stream().filter(member -> member.getSecurity() != null)
        .map(member -> member.getSecurity().getIdSecuritycurrency()).distinct()
        .mapToDouble(id -> exposure.getOrDefault(id, 0.0)).sum();
  }

  /** Class recommendations show what the selected instruments can accomplish, with any residual reported separately. */
  private void replaceClassLine(List<RebalancingPlan.Line> lines, double drift, double change, String limitReason,
      boolean shortClass) {
    int index = lines.size() - 1;
    var line = lines.get(index);
    boolean selected = Math.abs(change) > 1e-8;
    // A class that only funds another one is inside its tolerance, so its line still reads HOLD; the trade decides.
    AlgoRecommendationAction action = !selected ? AlgoRecommendationAction.REBALANCE_HOLD
        : line.action() != AlgoRecommendationAction.REBALANCE_HOLD ? line.action()
            : (change < 0) != shortClass ? AlgoRecommendationAction.REBALANCE_SELL
                : AlgoRecommendationAction.REBALANCE_BUY;
    lines.set(index,
        new RebalancingPlan.Line(line.levelType(), line.idNode(), line.idParentNode(), null, line.label(),
            line.tactical(), line.targetPercentage(), line.actualPercentage(), line.deviation(), line.targetAmount(),
            line.actualAmount(), action, selected ? Math.abs(change) : null, null,
            limitReason == null ? line.rationale() : limitReason, drift, change));
  }

  private RebalancingPlan.Line selectedLine(AlgoAssetclass bucket, AlgoSecurity member, double targetPercentage,
      double classTarget, double equity, AlgoClassRebalancingAllocator.Candidate candidate, boolean shortPosition,
      Double unitValue, Double change, boolean tactical, String holdReason) {
    Security security = member.getSecurity();
    double actualPercentage = equity == 0 ? 0 : candidate.exposure() / equity * 100;
    double parentDeviation = classTarget > 0 ? candidate.exposure() / classTarget * 100 - candidate.weight() : 0;
    boolean selected = change != null;
    boolean sell = selected && ((change < 0) != shortPosition);
    String reason = selected ? change < 0 ? "REBALANCE_CLASS_REDUCTION" : "REBALANCE_CLASS_INCREASE"
        : !candidate.eligible() ? "REBALANCE_INELIGIBLE" : holdReason;
    return new RebalancingPlan.Line(StrategyHelper.SECURITY_LEVEL_LETTER, member.getId(), bucket.getId(),
        security.getId(), security.getName(), tactical, targetPercentage, actualPercentage,
        actualPercentage - targetPercentage, classTarget * candidate.weight() / 100, candidate.exposure(),
        selected ? sell ? AlgoRecommendationAction.REBALANCE_SELL : AlgoRecommendationAction.REBALANCE_BUY
            : REASON_EXPOSURE_BREACH.equals(reason) || REASON_NON_POSITIVE_EQUITY.equals(reason)
                ? AlgoRecommendationAction.REBALANCE_BLOCKED
                : AlgoRecommendationAction.REBALANCE_HOLD,
        selected ? Math.abs(change) : null, selected ? Math.abs(change) / unitValue : null, reason, parentDeviation,
        change);
  }

  private List<RebalancingPlan.Line> securityLines(AlgoTop algoTop, AlgoAssetclass bucket, List<AlgoSecurity> members,
      double bucketTargetPercentage, double equity, double tolerance, boolean breach, boolean tactical,
      Map<Integer, Double> exposure, Map<Integer, Double> signed, UnitValues unitValue, LocalDate valuationDate,
      Locale locale) {
    requireWeightsComplete(members.stream().map(AlgoSecurity::getPercentage).toList(), label(bucket, locale));
    List<RebalancingPlan.Line> lines = new ArrayList<>();
    for (AlgoSecurity member : members) {
      Security security = member.getSecurity();
      if (security == null) {
        continue;
      }
      double targetPercentage = bucketTargetPercentage * requiredWeight(member.getPercentage(), security.getName())
          / 100.0;
      double actual = actualOf(member, exposure);
      // An instrument not held yet is always due: with a small weight its whole target may lie inside the band.
      lines.add(line(StrategyHelper.SECURITY_LEVEL_LETTER, member.getIdAlgoAssetclassSecurity(),
          bucket.getIdAlgoAssetclassSecurity(), security.getIdSecuritycurrency(), security.getName(), tactical,
          targetPercentage, actual, equity, actual > 0 ? tolerance : 0, breach, actualOf(member, signed) < 0,
          unitValue.of(security, valuationDate)));
    }
    return lines;
  }

  private RebalancingPlan.Line topLine(AlgoTop algoTop, double topPercentage, double equity, double gross,
      boolean breach) {
    double actualPercentage = equity == 0 ? 0 : gross / equity * 100.0;
    return new RebalancingPlan.Line(StrategyHelper.TOP_LEVEL_LETTER, algoTop.getIdAlgoAssetclassSecurity(), null, null,
        algoTop.getName(), false, topPercentage, actualPercentage, actualPercentage - topPercentage,
        equity * topPercentage / 100.0, gross,
        breach ? AlgoRecommendationAction.REBALANCE_SELL : AlgoRecommendationAction.REBALANCE_HOLD, null, null,
        breach ? REASON_EXPOSURE_BREACH : REASON_WITHIN_TOLERANCE);
  }

  /**
   * Turns one target and one actual exposure into a line. This is the single place where the direction of the trade,
   * the blocking rules and the units are decided, so that a bucket line and an instrument line cannot disagree.
   */
  private RebalancingPlan.Line line(String levelType, Integer idNode, Integer idParent, Integer idSecuritycurrency,
      String label, boolean tactical, double targetPercentage, double actual, double equity, double tolerance,
      boolean breach, boolean shortPosition, Double unitValue) {
    double targetAmount = equity * targetPercentage / 100.0;
    double actualPercentage = equity == 0 ? 0 : actual / equity * 100.0;
    double deviation = actualPercentage - targetPercentage;
    double difference = actual - targetAmount;
    if (Math.abs(deviation) <= tolerance) {
      return new RebalancingPlan.Line(levelType, idNode, idParent, idSecuritycurrency, label, tactical,
          targetPercentage, actualPercentage, deviation, targetAmount, actual, AlgoRecommendationAction.REBALANCE_HOLD,
          null, null, REASON_WITHIN_TOLERANCE);
    }
    boolean reducing = difference > 0;
    if (!reducing && tactical) {
      return new RebalancingPlan.Line(levelType, idNode, idParent, idSecuritycurrency, label, tactical,
          targetPercentage, actualPercentage, deviation, targetAmount, actual, AlgoRecommendationAction.REBALANCE_HOLD,
          null, null, REASON_TACTICAL_CEILING);
    }
    if (!reducing && breach) {
      return new RebalancingPlan.Line(levelType, idNode, idParent, idSecuritycurrency, label, tactical,
          targetPercentage, actualPercentage, deviation, targetAmount, actual,
          AlgoRecommendationAction.REBALANCE_BLOCKED, null, null,
          equity <= 0 ? REASON_NON_POSITIVE_EQUITY : REASON_EXPOSURE_BREACH);
    }
    double amount = Math.abs(difference);
    Double units = unitValue == null || unitValue <= 0 ? null : amount / unitValue;
    // The action is the trade, not the exposure. Reducing a long position sells; reducing a short one buys it back,
    // and a report that told the user to sell more of what is already too short would be exactly wrong.
    boolean sell = reducing != shortPosition;
    return new RebalancingPlan.Line(levelType, idNode, idParent, idSecuritycurrency, label, tactical, targetPercentage,
        actualPercentage, deviation, targetAmount, actual,
        sell ? AlgoRecommendationAction.REBALANCE_SELL : AlgoRecommendationAction.REBALANCE_BUY, amount, units,
        units == null && idSecuritycurrency != null ? REASON_NO_PRICE
            : reducing ? REASON_ABOVE_TARGET : REASON_BELOW_TARGET);
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Snapshot interpretation
  // ---------------------------------------------------------------------------------------------------------------

  private static double fx(Snapshot snapshot, Position position) {
    return snapshot.fx().getOrDefault(position.security().getCurrency(), 0.0);
  }

  /**
   * Signed position value per instrument in tenant currency. Only its sign is used, to tell a long position from a
   * short one: the size of the difference comes from the gross exposure, the direction of the trade from here.
   */
  private static Map<Integer, Double> signedValueBySecurity(Snapshot snapshot) {
    Map<Integer, Double> signed = new HashMap<>();
    for (Position position : snapshot.positions()) {
      signed.merge(position.security().getIdSecuritycurrency(), position.closingValue() * fx(snapshot, position),
          Double::sum);
    }
    return signed;
  }

  /** Gross exposure per instrument in tenant currency: the quantity the budget of 2.1 constrains. */
  private static Map<Integer, Double> exposureBySecurity(Snapshot snapshot) {
    Map<Integer, Double> exposure = new HashMap<>();
    for (Position position : snapshot.positions()) {
      exposure.merge(position.security().getIdSecuritycurrency(), position.grossExposure() * fx(snapshot, position),
          Double::sum);
    }
    return exposure;
  }

  /**
   * Exposure of one unit in tenant currency, taken from the position itself where there is one. A position knows its
   * own contract size, which a raw closing price does not, so this is the only figure a margin instrument can be sized
   * with; an instrument that is not held falls back to its closing price further down.
   */
  private static Map<Integer, Double> unitValueBySecurity(Snapshot snapshot) {
    Map<Integer, Double> perUnit = new LinkedHashMap<>();
    for (Position position : snapshot.positions()) {
      if (position.units() != 0) {
        perUnit.putIfAbsent(position.security().getIdSecuritycurrency(),
            Math.abs(position.grossExposure() / position.units()) * fx(snapshot, position));
      }
    }
    return perUnit;
  }

  /**
   * Exposure of one unit in tenant currency, for an instrument that may or may not be held.
   *
   * <p>
   * A held instrument answers from its own position, because only the position knows the contract size of a margin
   * product; the closing price of a future says nothing about what one contract is worth. An instrument that is not
   * held yet - the ordinary case of a target that has to be bought for the first time - is priced with its closing
   * quote, which is the correct per-unit cost of acquiring it. Anything else, including an instrument whose currency
   * the tenant does not hold and therefore has no rate for, yields no units rather than an invented quantity.
   * </p>
   */
  private final class UnitValues {
    private final Snapshot snapshot;
    private final Map<Integer, Double> held;
    private final AlgoHistoricalValuationService.ClosingPrices market;

    private UnitValues(Snapshot snapshot, Map<Integer, Double> held,
        AlgoHistoricalValuationService.ClosingPrices market) {
      this.market = market;
      this.snapshot = snapshot;
      this.held = held;
    }

    private Double of(Security security, LocalDate valuationDate) {
      Double fromPosition = held.get(security.getIdSecuritycurrency());
      if (fromPosition != null) {
        return fromPosition;
      }
      if (security.isMarginInstrument()) {
        return null;
      }
      Double rate = snapshot.fx().get(security.getCurrency());
      Double close = rate == null ? null : market.close(security.getIdSecuritycurrency(), valuationDate);
      return close == null || close <= 0 ? null : close * rate;
    }
  }

  private static double actualOf(AlgoSecurity member, Map<Integer, Double> exposure) {
    Security security = member.getSecurity();
    return security == null ? 0 : exposure.getOrDefault(security.getIdSecuritycurrency(), 0.0);
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Hierarchy
  // ---------------------------------------------------------------------------------------------------------------

  private List<AlgoAssetclass> sortedBuckets(AlgoTop algoTop, Locale locale) {
    List<AlgoAssetclass> buckets = new ArrayList<>(algoAssetclassJpaRepository
        .findByIdTenantAndIdAlgoAssetclassParent(algoTop.getIdTenant(), algoTop.getIdAlgoAssetclassSecurity()));
    buckets.sort(Comparator.comparing(b -> label(b, locale)));
    return buckets;
  }

  /**
   * A bucket is tactical when something other than the rebalancing itself decides when its positions are opened. Its
   * allocated amount is then a ceiling: filling it here would open a position the entry strategy has not asked for, and
   * the two would then fight over the same budget.
   */
  private boolean isTactical(AlgoAssetclass bucket, List<AlgoSecurity> members, Integer idOwnerTenant) {
    if (carriesEntryStrategy(bucket.getIdAlgoAssetclassSecurity(), idOwnerTenant)) {
      return true;
    }
    return members.stream().anyMatch(m -> carriesEntryStrategy(m.getIdAlgoAssetclassSecurity(), idOwnerTenant));
  }

  private boolean carriesEntryStrategy(Integer idNode, Integer idOwnerTenant) {
    return algoStrategyJpaRepository.findByIdAlgoAssetclassSecurityAndIdTenant(idNode, idOwnerTenant).stream()
        .anyMatch(s -> s.getAlgoStrategyImplementations() != AlgoStrategyImplementationType.AS_HOLDING_TOP_REBALANCING
            && s.getAlgoStrategyImplementations() != AlgoStrategyImplementationType.AS_EXPOSURE_SIGNAL
            && !AlgoAlertEvaluationCoordinator.isAlertType(s.getAlgoStrategyImplementations()));
  }

  private String label(AlgoAssetclass bucket, Locale locale) {
    return label(bucket, locale, messageSource);
  }

  /**
   * Bucket label: the free category name when the user gave one, otherwise the asset class triple it stands for. Shared
   * with the readiness check, so that a refusal names a bucket exactly as the comparison report does.
   */
  static String label(AlgoAssetclass bucket, Locale locale, MessageSource messageSource) {
    if (bucket.getName() != null && !bucket.getName().isBlank()) {
      return bucket.getName();
    }
    if (bucket.getAssetclass() == null) {
      return String.valueOf(bucket.getIdAlgoAssetclassSecurity());
    }
    var assetclass = bucket.getAssetclass();
    return messageSource.getMessage(assetclass.getCategoryType().name(), null, assetclass.getCategoryType().name(),
        locale) + ", "
        + messageSource.getMessage(assetclass.getSpecialInvestmentInstrument().name(), null,
            assetclass.getSpecialInvestmentInstrument().name(), locale);
  }

  private static double requiredWeight(Float percentage, String node) {
    if (percentage == null || percentage < 0) {
      throw AlgoHistoricalValuationService.invalid("algo.rebalancing.weight.missing", node);
    }
    return percentage;
  }

  /**
   * Sibling weights describe how one budget is divided, so anything but 100% leaves part of it unexplained and the
   * targets below would silently not add up to the target above.
   */
  private static void requireWeightsComplete(List<Float> percentages, String parent) {
    if (percentages.isEmpty()) {
      return;
    }
    double sum = percentages.stream().mapToDouble(p -> p == null ? 0 : p).sum();
    if (Math.abs(sum - 100.0) > WEIGHT_EPSILON) {
      throw AlgoHistoricalValuationService.invalid("algo.rebalancing.weights.incomplete",
          parent + ": " + DataBusinessHelper.roundPercentage(sum));
    }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Live evaluation
  // ---------------------------------------------------------------------------------------------------------------

  /**
   * Whether any AlgoTop still owes an evaluation today. Deliberately cheap: it reads the run day of the stored plans
   * and values nothing, because it runs on the five minute scan that only decides whether to enqueue the real work.
   *
   * @return true when the assigned monitoring hierarchy of a tenant has a rebalancing strategy and no plan of today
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
        .filter(LocalDate.now()::equals).isEmpty();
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
    try {
      plan = plan(idTenant, algoTop, lastCompletedDay(), Locale.ROOT);
    } catch (DataViolationException e) {
      // A hierarchy that cannot be compared is not a failure of the run: the other hierarchies are still evaluated,
      // and the user is told the reason when opening the report. It is logged so that a configuration nobody looks at
      // does not stay quietly unevaluated forever.
      log.info("Rebalancing of AlgoTop {} was skipped: {}", algoTop.getIdAlgoAssetclassSecurity(), e.getMessage());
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
   * A line of a plan outside its tolerance band.
   *
   * @param line    the plan line
   * @param measure the signed figure compared with the band: for the AlgoTop the gross exposure minus the ceiling in
   *                percentage points of net equity, for a class its drift in percent of the investment budget, for an
   *                instrument its deviation in percentage points of the class target
   * @param band    the tolerance the measure exceeds, 0 for the exposure ceiling
   */
  record AllocationBreach(RebalancingPlan.Line line, double measure, double band) {

    String key() {
      return lineKey(line.levelType(), line.idNode());
    }

    /** The AlgoTop can only breach upwards; a class or an instrument is above or below its band. */
    byte direction() {
      return (byte) (StrategyHelper.TOP_LEVEL_LETTER.equals(line.levelType()) || measure > 0 ? 1 : -1);
    }
  }

  /** Identifies a plan line across two evaluations; also the line key of its alarm. */
  static String lineKey(String levelType, Integer idNode) {
    return levelType + ":" + idNode;
  }

  /**
   * The lines of a plan that are outside their tolerance band, independent of whether a checkpoint is due. The AlgoTop
   * breaches when its gross exposure exceeds the ceiling or net equity is not positive; a class when its drift exceeds
   * the class tolerance, the same test that makes it traded at a checkpoint; an instrument when its deviation within
   * the class exceeds the security band. A tactical node has a ceiling rather than a target and never breaches.
   *
   * @param plan the evaluated plan
   * @return the breached lines in plan order
   */
  static List<AllocationBreach> allocationBreaches(RebalancingPlan plan) {
    Map<Integer, RebalancingPlan.ClassAdjustment> adjustments = new HashMap<>();
    plan.classAdjustments().forEach(a -> adjustments.put(a.idNode(), a));
    List<AllocationBreach> breaches = new ArrayList<>();
    for (RebalancingPlan.Line line : plan.lines()) {
      if (line.tactical()) {
        continue;
      }
      if (StrategyHelper.TOP_LEVEL_LETTER.equals(line.levelType())) {
        if (plan.exposureBreach()) {
          breaches.add(new AllocationBreach(line, line.deviation() == null ? 0 : line.deviation(), 0));
        }
      } else if (StrategyHelper.ASSET_CLASS_LEVEL_LETTER.equals(line.levelType())) {
        addBeyondBand(breaches, line, plan.tolerancePercentage());
      } else {
        RebalancingPlan.ClassAdjustment parent = adjustments.get(line.idParentNode());
        if (parent != null) {
          addBeyondBand(breaches, line, parent.securityDeviationPercentage());
        }
      }
    }
    return breaches;
  }

  private static void addBeyondBand(List<AllocationBreach> breaches, RebalancingPlan.Line line, double band) {
    if (line.parentDeviation() != null && Math.abs(line.parentDeviation()) > band + 1e-8) {
      breaches.add(new AllocationBreach(line, line.parentDeviation(), band));
    }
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
    AlgoStrategy strategy = requireRebalancingStrategy(algoTop);
    LocalDate today = LocalDate.now();
    for (AllocationBreach breach : breaches) {
      RebalancingPlan.Line line = breach.line();
      algoAlarmRecorder.recordPlanLine(plan.idTenant(), strategy, algoTop.getName(),
          line.idSecuritycurrency() == null ? 0 : line.idSecuritycurrency(), line.label(),
          AlgoSignalKind.ALLOCATION_BREACH, breach.direction(), breach.key(),
          AlgoAlarmDetails.of("level", line.levelType(), "target", round2(line.targetPercentage()), "actual",
              round2(line.actualPercentage()), "measure", round2(breach.measure()), "band", round2(breach.band())),
          today);
    }
  }

  /**
   * Raises one signal per instrument the user can act on, reductions first. The order matters because executing an
   * increase before the matching reduction can breach the gross ceiling on the way, even though the end state does not.
   */
  private void notifyActionable(RebalancingPlan plan, AlgoTop algoTop) {
    AlgoStrategy strategy = requireRebalancingStrategy(algoTop);
    LocalDate today = LocalDate.now();
    Map<Integer, Security> securities = securitiesOf(algoTop);
    plan.lines().stream().filter(line -> line.actionable() && line.idSecuritycurrency() != null)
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

  private boolean isCheckpointDue(Integer idTenant, AlgoTop algoTop, RebalancingTop config, LocalDate valuationDate,
      LocalDate lastRebalancedOn) {
    LocalDate last = lastCheckpoint(idTenant, algoTop, lastRebalancedOn);
    return last == null || !valuationDate.isBefore(last.plusDays(checkpointInterval(config)));
  }

  /**
   * The day the checkpoint interval counts from: the replay's own last redeployment when it passes one, otherwise the
   * checkpoint of the stored live plan, which only the monitored hierarchy has.
   */
  private LocalDate lastCheckpoint(Integer idTenant, AlgoTop algoTop, LocalDate lastRebalancedOn) {
    return lastRebalancedOn != null ? lastRebalancedOn
        : algoRecommendationJpaRepository.findLastCheckpointDate(idTenant, algoTop.getIdAlgoAssetclassSecurity())
            .orElse(null);
  }

}
