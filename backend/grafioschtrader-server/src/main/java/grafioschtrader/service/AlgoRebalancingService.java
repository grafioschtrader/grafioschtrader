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
  /** An owned bucket is inside its explicit limits; only its own entry strategy may open or close a position. */
  public static final String REASON_TACTICAL_CEILING = "REBALANCE_TACTICAL_CEILING";
  /** Gross exposure is below the explicit lower limit of the AlgoTop; strategic classes below target are traded. */
  public static final String REASON_BELOW_LOWER_LIMIT = "REBALANCE_BELOW_LOWER_LIMIT";
  /** The class is inside its tolerance but is reduced to pay for the purchase of an underweight class. */
  public static final String REASON_FUNDING_SOURCE = "REBALANCE_FUNDING_SOURCE";
  /** Gross exposure is already above the permitted ceiling, so no increase is proposed. */
  public static final String REASON_EXPOSURE_BREACH = "REBALANCE_EXPOSURE_BREACH";
  /** Net equity is not positive, so no exposure increasing order can be sized at all. */
  public static final String REASON_NON_POSITIVE_EQUITY = "REBALANCE_NON_POSITIVE_EQUITY";
  /** The monetary difference is known but the instrument has no usable price to turn it into units. */
  public static final String REASON_NO_PRICE = "REBALANCE_NO_PRICE";
  /** An exposure signal in regime INVESTED moves the leaf to its upper limit. */
  public static final String REASON_EXPOSURE_INVESTED = "EXPOSURE_SIGNAL_INVESTED";
  /** An exposure signal in regime REDUCED moves the leaf to its lower limit. */
  public static final String REASON_EXPOSURE_REDUCED = "EXPOSURE_SIGNAL_REDUCED";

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
  private AlgoExposureMonitoringService exposureMonitoring;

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
    return plan(idTenant, algoTop, valuationDate, locale, lastRebalancedOn, repositoryPrices());
  }

  /** Closing prices and volumes of the historical repository, for the live plan and the report. */
  private AlgoHistoricalValuationService.ClosingPrices repositoryPrices() {
    return new AlgoHistoricalValuationService.ClosingPrices() {
      public Double close(Integer id, LocalDate date) {
        return closingPrice(id, date);
      }

      public Long volume(Integer id, LocalDate date) {
        return historyquoteJpaRepository.findFirstByIdSecuritycurrencyAndDateLessThanEqualOrderByDateDesc(id, date)
            .map(grafioschtrader.entities.Historyquote::getVolume).orElse(null);
      }
    };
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
    // The monitored hierarchy shows the trades of its exposure signals as the stored plan does; any other comparison
    // has no live regime.
    ExposureScales scales = idTenant.equals(idOwnerTenant) && isMonitored(algoTop)
        ? exposureMonitoring.storedScales(algoTop)
        : ExposureScales.NONE;
    return plan(idTenant, algoTop, valuationDate, locale, null, repositoryPrices(), scales);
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
    AlgoAllocationRange.Range topRange = AlgoAllocationRange.top(algoTop);
    double margin = Math.abs(equity) * WEIGHT_EPSILON / 100.0;
    double ceiling = topRange.upperExplicit() ? AlgoExposureBudget.amount(equity, topRange.upper()) : budget;
    boolean breach = equity <= 0 || gross > ceiling + margin;
    boolean belowLower = !breach && topRange.lowerExplicit()
        && gross < AlgoExposureBudget.amount(equity, topRange.lower()) - margin;

    Map<Integer, Double> exposure = exposureBySecurity(snapshot);
    Map<Integer, Double> signed = signedValueBySecurity(snapshot);
    UnitValues unitValue = new UnitValues(snapshot, unitValueBySecurity(snapshot), market);
    List<AlgoAssetclass> buckets = sortedBuckets(algoTop, locale);
    if (market.allocation() != null)
      buckets = market.allocation().buckets(buckets);
    requireWeightsComplete(buckets.stream().map(AlgoAssetclass::getPercentage).toList(), algoTop.getName());
    List<RebalancingPlan.Line> signalLines = new ArrayList<>();
    if (!scales.live().isEmpty())
      scales = liveSignals(algoTop, buckets, topPercentage, equity, breach, exposure, signed, unitValue, valuationDate,
          scales, signalLines);

    List<RebalancingPlan.Line> lines = new ArrayList<>();
    List<RebalancingPlan.ClassAdjustment> adjustments = new ArrayList<>();
    lines.add(topLine(algoTop, topPercentage, topRange, equity, gross, breach, belowLower));
    double cash = equity - snapshot.positions().stream().mapToDouble(p -> p.closingValue() * fx(snapshot, p)).sum();
    List<RebalancingPlan.Line> frozenLines = new ArrayList<>();
    List<BucketInput> inputs = bucketInputs(algoTop, buckets, topPercentage, config, exposure, locale, market, scales,
        frozenLines, equity);
    Map<Integer, Double> funding = initial || breach ? Map.of()
        : fundingSales(inputs, equity, budget, config, committed, cash, belowLower);
    double unusedTactical = 0;
    for (BucketInput input : inputs) {
      AlgoAssetclass bucket = input.bucket();
      boolean owned = input.tactical();
      boolean bucketShort = classExposure(input.members(), signed) < 0;
      lines.add(line(StrategyHelper.ASSET_CLASS_LEVEL_LETTER, bucket.getIdAlgoAssetclassSecurity(),
          algoTop.getIdAlgoAssetclassSecurity(), null, label(bucket, locale), owned, input.targetPercentage(),
          input.actual(), equity, input.range(config).onBase(topPercentage), breach, bucketShort, null));
      if (owned) {
        unusedTactical += Math.max(0, equity * input.targetPercentage() / 100.0 - input.actual());
      }
      if (initial) {
        lines.addAll(securityLines(input, config, topPercentage, equity, construction == Construction.INITIAL_BANDED,
            breach, exposure, signed, unitValue, valuationDate, locale));
      } else {
        allocateClass(algoTop, input, config, equity, budget, breach,
            committed.contains(bucket.getId()), belowLower, funding.getOrDefault(bucket.getId(), 0.0), bucketShort,
            exposure, signed, unitValue, valuationDate, locale, market, lines, adjustments);
      }
    }
    lines.addAll(frozenLines);
    lines.addAll(signalLines);
    boolean driftDue = lines.stream().anyMatch(line -> line.actionable() && !line.signal());
    LocalDate lastCheckpoint = lastCheckpoint(idTenant, algoTop, lastRebalancedOn);
    LocalDate nextCheckpoint = lastCheckpoint == null ? null : lastCheckpoint.plusDays(checkpointInterval(config));
    boolean periodicDue = nextCheckpoint == null || !valuationDate.isBefore(nextCheckpoint);
    return new RebalancingPlan(idTenant, algoTop.getIdAlgoAssetclassSecurity(), strategy.getIdAlgoRuleStrategy(),
        algoTop.getName(), valuationDate, snapshot.currency(), equity, cash, gross, budget, unusedTactical,
        topPercentage, tolerance, breach, periodicDue, driftDue, lines, adjustments, lastCheckpoint, nextCheckpoint,
        belowLower, 100.0 - topPercentage, 100.0 - topRange.upper(), 100.0 - topRange.lower());
  }

  /**
   * One bucket of the hierarchy with its members and its resolved target and actual exposure.
   *
   * @param tactical         the class is owned by an entry strategy
   * @param targetPercentage effective class target in percent of net equity
   * @param range            class range in percent of the investment budget; of it only the widths below and above the
   *                         target and the explicit flags are read. Null derives it from the rebalancing configuration.
   */
  record BucketInput(AlgoAssetclass bucket, List<AlgoSecurity> members, boolean tactical, double targetPercentage,
      double actual, AlgoAllocationRange.Range range) {

    BucketInput(AlgoAssetclass bucket, List<AlgoSecurity> members, boolean tactical, double targetPercentage,
        double actual) {
      this(bucket, members, tactical, targetPercentage, actual, null);
    }

    /** The class range, derived from the configuration when none was resolved for this input. */
    AlgoAllocationRange.Range range(RebalancingTop config) {
      if (range != null) {
        return range;
      }
      double threshold = config.getThresholdPercentage();
      return tactical ? new AlgoAllocationRange.Range(0, 0, 0, false, false)
          : new AlgoAllocationRange.Range(0, threshold, threshold, false, false);
    }
  }

  private List<BucketInput> bucketInputs(AlgoTop algoTop, List<AlgoAssetclass> buckets, double topPercentage,
      RebalancingTop config, Map<Integer, Double> exposure, Locale locale,
      AlgoHistoricalValuationService.ClosingPrices market, ExposureScales scales, List<RebalancingPlan.Line> frozenLines,
      double equity) {
    List<BucketInput> inputs = new ArrayList<>();
    boolean topSignal = carriesExposureSignal(algoTop.getIdAlgoAssetclassSecurity(), algoTop.getIdTenant());
    for (AlgoAssetclass bucket : buckets) {
      List<AlgoSecurity> members = algoSecurityJpaRepository
          .findByIdAlgoSecurityParentAndIdTenant(bucket.getIdAlgoAssetclassSecurity(), algoTop.getIdTenant());
      if (market.allocation() != null)
        members = market.allocation().securities(members);
      members = withoutSignalLimits(members,
          topSignal || carriesExposureSignal(bucket.getIdAlgoAssetclassSecurity(), algoTop.getIdTenant()),
          algoTop.getIdTenant());
      requireWeightsComplete(members.stream().map(AlgoSecurity::getPercentage).toList(), label(bucket, locale));
      boolean owned = isOwned(bucket, members, algoTop.getIdTenant());
      double bucketWeight = requiredWeight(bucket.getPercentage(), label(bucket, locale));
      double classTarget = topPercentage * bucketWeight / 100;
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
      inputs.add(new BucketInput(bucket, scaled.members(), owned, classTarget * scaled.fraction(),
          classExposure(scaled.members(), exposure),
          AlgoAllocationRange.classRange(bucket, bucketWeight * scaled.fraction(), scaled.fraction(), owned,
              config.getThresholdPercentage())));
    }
    return inputs;
  }

  record ScaledMembers(List<AlgoSecurity> members, double fraction) {
  }

  /**
   * Turns the regimes portfolio monitoring decided into the plan. A controlled leaf in regime UNKNOWN is frozen. A leaf
   * away from the limit of its regime by more than {@code 1e-8} of equity leaves its class and gets a line of its own
   * with the full gap to that limit, so the user sees the quantity the signal asks for. A leaf at its limit takes part
   * in its class with the effective weight the limit leaves it, as in the replay after a fill.
   *
   * @param algoTop       the monitored hierarchy
   * @param buckets       its classes
   * @param topPercentage the AlgoTop weight
   * @param equity        net equity
   * @param breach        increases are blocked
   * @param exposure      gross exposure per security
   * @param signed        signed value per security, which tells a short position
   * @param unitValue     value of one unit per security
   * @param valuationDate the valued day
   * @param scales        carries the live regimes
   * @param signalLines   receives the signal lines
   * @return the scales the class allocation uses
   */
  private ExposureScales liveSignals(AlgoTop algoTop, List<AlgoAssetclass> buckets, double topPercentage,
      double equity, boolean breach, Map<Integer, Double> exposure, Map<Integer, Double> signed, UnitValues unitValue,
      LocalDate valuationDate, ExposureScales scales, List<RebalancingPlan.Line> signalLines) {
    Map<Integer, Double> scale = new HashMap<>(scales.scale());
    Set<Integer> frozen = new java.util.HashSet<>(scales.frozen());
    Set<Integer> excluded = new java.util.HashSet<>(scales.excluded());
    double margin = Math.abs(equity) * 1e-8;
    for (AlgoAssetclass bucket : buckets) {
      double classPercentage = topPercentage * (bucket.getPercentage() == null ? 0 : bucket.getPercentage()) / 100;
      for (AlgoSecurity member : algoSecurityJpaRepository
          .findByIdAlgoSecurityParentAndIdTenant(bucket.getIdAlgoAssetclassSecurity(), algoTop.getIdTenant())) {
        Security security = member.getSecurity();
        var regime = security == null ? null : scales.live().get(security.getId());
        if (regime == null)
          continue;
        if (regime == grafioschtrader.algo.strategy.model.exposure.ExposureRegime.UNKNOWN) {
          frozen.add(security.getId());
          continue;
        }
        var range = AlgoAllocationRange.signalLeafRange(member);
        double limit = regime == grafioschtrader.algo.strategy.model.exposure.ExposureRegime.INVESTED ? range.upper()
            : range.lower();
        double limitAmount = Math.max(0, equity) * classPercentage * limit / 10_000;
        double actual = exposure.getOrDefault(security.getId(), 0.0);
        if (Math.abs(actual - limitAmount) > margin) {
          excluded.add(security.getId());
          signalLines.add(signalLine(bucket, member, regime, limitAmount, actual, equity,
              classPercentage * range.lower() / 100, classPercentage * range.upper() / 100, breach,
              signed.getOrDefault(security.getId(), 0.0) < 0, unitValue.of(security, valuationDate)));
        } else {
          scale.put(security.getId(), range.target() > 0 ? limit / range.target() : 0);
        }
      }
    }
    return new ExposureScales(scale, frozen, excluded, Map.of());
  }

  /**
   * The trade that moves a controlled leaf to the limit of its regime. As every other line it names the trade, not the
   * exposure: reducing a short position buys it back. An increase is blocked while the investment ceiling is exceeded.
   *
   * @param lowerPercentage lower limit of the signal range as a share of net equity
   * @param upperPercentage upper limit of the signal range as a share of net equity
   */
  private RebalancingPlan.Line signalLine(AlgoAssetclass bucket, AlgoSecurity member,
      grafioschtrader.algo.strategy.model.exposure.ExposureRegime regime, double limitAmount, double actual,
      double equity, double lowerPercentage, double upperPercentage, boolean breach, boolean shortPosition,
      Double unitValue) {
    Security security = member.getSecurity();
    double targetPercentage = equity == 0 ? 0 : limitAmount / equity * 100;
    double actualPercentage = equity == 0 ? 0 : actual / equity * 100;
    double difference = actual - limitAmount;
    boolean reducing = difference > 0;
    if (!reducing && breach) {
      return hold(StrategyHelper.SECURITY_LEVEL_LETTER, member.getId(), bucket.getId(), security.getId(),
          security.getName(), false, targetPercentage, actualPercentage, actualPercentage - targetPercentage,
          limitAmount, actual, AlgoRecommendationAction.REBALANCE_BLOCKED,
          equity <= 0 ? REASON_NON_POSITIVE_EQUITY : REASON_EXPOSURE_BREACH, lowerPercentage, upperPercentage)
              .asSignal();
    }
    double amount = Math.abs(difference);
    Double units = unitValue == null || unitValue <= 0 ? null : amount / unitValue;
    String reason = regime == grafioschtrader.algo.strategy.model.exposure.ExposureRegime.INVESTED
        ? REASON_EXPOSURE_INVESTED
        : REASON_EXPOSURE_REDUCED;
    return new RebalancingPlan.Line(StrategyHelper.SECURITY_LEVEL_LETTER, member.getId(), bucket.getId(),
        security.getId(), security.getName(), false, targetPercentage, actualPercentage,
        actualPercentage - targetPercentage, limitAmount, actual,
        reducing != shortPosition ? AlgoRecommendationAction.REBALANCE_SELL : AlgoRecommendationAction.REBALANCE_BUY,
        amount, units, units == null ? REASON_NO_PRICE : reason).withRange(lowerPercentage, upperPercentage, (byte) 0)
            .asSignal();
  }

  /**
   * The explicit limits of a leaf an exposure signal controls are the signal's regime limits, not a rebalancing band:
   * the rebalancing keeps the derived band around the effective weight the signal left the leaf with. Such leaves are
   * therefore handed to the allocator as detached copies without explicit limits; every other leaf is passed unchanged.
   *
   * @param members       the leaves of a class
   * @param classSignal   an exposure signal sits on the class or on the AlgoTop, so it controls every leaf
   * @param idOwnerTenant tenant owning the hierarchy
   * @return the leaves, controlled ones without explicit limits
   */
  private List<AlgoSecurity> withoutSignalLimits(List<AlgoSecurity> members, boolean classSignal,
      Integer idOwnerTenant) {
    List<AlgoSecurity> result = new ArrayList<>(members.size());
    for (AlgoSecurity member : members) {
      boolean limited = member.getLowerPercentage() != null || member.getUpperPercentage() != null;
      if (limited && member.getSecurity() != null
          && (classSignal || carriesExposureSignal(member.getIdAlgoAssetclassSecurity(), idOwnerTenant))) {
        AlgoSecurity copy = new AlgoSecurity();
        org.springframework.beans.BeanUtils.copyProperties(member, copy);
        copy.setLowerPercentage(null);
        copy.setUpperPercentage(null);
        result.add(copy);
      } else {
        result.add(member);
      }
    }
    return result;
  }

  private boolean carriesExposureSignal(Integer idNode, Integer idOwnerTenant) {
    return algoStrategyJpaRepository.findByIdAlgoAssetclassSecurityAndIdTenant(idNode, idOwnerTenant).stream()
        .anyMatch(AlgoAllocationRange::isActiveExposureSignal);
  }

  /** Detached weights preserve the raw hierarchy while leaving every uninvested share in cash. */
  static ScaledMembers scaleMembers(List<AlgoSecurity> members, ExposureScales scales) {
    if (members.stream().noneMatch(m -> m.getSecurity() != null
        && (scales.scale().containsKey(m.getSecurity().getId()) || scales.removes(m.getSecurity().getId()))))
      return new ScaledMembers(members, 1);
    List<AlgoSecurity> active = members.stream()
        .filter(m -> m.getSecurity() == null || !scales.removes(m.getSecurity().getId())).toList();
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
      if (member.getPercentage() > 0) {
        AlgoAllocationRange.rescaleLimits(copy, copy.getPercentage() / member.getPercentage());
      }
      result.add(copy);
    }
    return new ScaledMembers(result, total / 100);
  }

  /**
   * Amounts of one instrument an exposure signal moves, in tenant currency.
   *
   * @param security        the instrument
   * @param strategicTarget target amount of its weight: {@code equity × top / 100 × class / 100 × leaf / 100}
   * @param lowerAmount     amount at the lower limit of its signal range, the target of the reduced regime
   * @param upperAmount     amount at the upper limit of its signal range, the target of the invested regime
   * @param exposure        current gross exposure
   * @param unitValue       value of one unit, or null without a usable price
   */
  public record ExposureTarget(Security security, double strategicTarget, double lowerAmount, double upperAmount,
      double exposure, Double unitValue) {
  }

  /**
   * Strategic amounts of the instruments an exposure signal moves, with the money it may spend on them.
   *
   * @param securities strategic target, current exposure and unit value per instrument
   * @param cash       cash of the environment, receivables excluded, never negative
   * @param buyable    what purchases may spend in total: the cash, but no more than the room left below the upper limit
   *                   of the AlgoTop, so a top level below 100 % keeps its cash reserve for fees
   */
  public record ExposureTargets(Map<Integer, ExposureTarget> securities, double cash, double buyable) {
  }

  /**
   * Unscaled strategic amounts and signal limits from the same closing valuation and allocation as the rebalancing plan.
   */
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
        double base = Math.max(0, snapshot.equity()) * algoTop.getPercentage() * bucket.getPercentage();
        double target = base * member.getPercentage() / 1_000_000;
        // A derived side is the weight itself or nothing, taken exactly, so a signal without explicit limits books the
        // same amounts it booked as "invested 100 %, reduced 0 %".
        double lower = member.getLowerPercentage() == null ? 0 : base * member.getLowerPercentage() / 1_000_000;
        double upper = member.getUpperPercentage() == null ? target : base * member.getUpperPercentage() / 1_000_000;
        var prior = result.get(security.getId());
        result.put(security.getId(),
            new ExposureTarget(security, target + (prior == null ? 0 : prior.strategicTarget()),
                lower + (prior == null ? 0 : prior.lowerAmount()), upper + (prior == null ? 0 : prior.upperAmount()),
                exposure.getOrDefault(security.getId(), 0.0), units.of(security, date)));
      }
    }
    double invested = snapshot.positions().stream().mapToDouble(p -> p.closingValue() * fx(snapshot, p)).sum();
    double cash = snapshot.equity() - invested;
    cash -= market.receivables(date).entrySet().stream()
        .mapToDouble(e -> e.getValue() * snapshot.fx().getOrDefault(e.getKey(), 0.0)).sum();
    cash = Math.max(0, cash);
    return new ExposureTargets(result, cash,
        buyable(snapshot.equity(), invested, cash, AlgoAllocationRange.top(algoTop).upper()));
  }

  /**
   * What purchases of an exposure signal may spend: the cash, but no more than the room left below the upper limit of
   * the AlgoTop.
   *
   * @param equity   net equity of the environment in tenant currency
   * @param invested value of all positions in tenant currency
   * @param cash     cash of the environment, receivables excluded, not negative
   * @param topUpper upper limit of the AlgoTop in percent of net equity
   * @return the amount, never negative
   */
  static double buyable(double equity, double invested, double cash, double topUpper) {
    double room = Math.max(0, equity) * topUpper / 100 - invested;
    return Math.max(0, Math.min(cash, room));
  }

  /**
   * Whether a class gap is large enough to be traded: the actual exposure lies outside the class range, or an earlier
   * checkpoint committed the class. The range widths are in percent of the investment budget; with derived limits both
   * equal the class tolerance, which is the test the rebalancing used before ranges existed.
   */
  private static boolean isTriggered(double gap, double budget, AlgoAllocationRange.Range range, boolean committed) {
    return Math.abs(gap) > 1e-8 && (committed || budget <= 0 || gap > budget * range.below() / 100 + 1e-8
        || -gap > budget * range.above() / 100 + 1e-8);
  }

  /**
   * The exposure change a class asks for at a checkpoint, or null when it is not traded. A strategic class outside its
   * range, or committed, is moved back to its target. An owned class is moved only when it left a limit the user set
   * explicitly, and then only to that limit; within its limits the entry strategy alone decides.
   *
   * @param input     the class
   * @param equity    net equity of the portfolio
   * @param budget    investment budget the class range is measured against
   * @param config    the rebalancing configuration
   * @param committed  an earlier checkpoint decided the class, so it counts as triggered in either direction
   * @param belowLower the AlgoTop is below its explicit lower limit, so a strategic class below its target counts as
   *                   triggered
   * @return the signed requested adjustment, positive to increase exposure, or null
   */
  static Double classRequest(BucketInput input, double equity, double budget, RebalancingTop config,
      boolean committed, boolean belowLower) {
    double target = Math.max(0, equity * input.targetPercentage() / 100);
    double gap = target - input.actual();
    AlgoAllocationRange.Range range = input.range(config);
    if (input.tactical()) {
      double below = budget * range.below() / 100;
      double above = budget * range.above() / 100;
      if (range.lowerExplicit() && gap > below + 1e-8) {
        return gap - below;
      }
      return range.upperExplicit() && -gap > above + 1e-8 ? gap + above : null;
    }
    return isTriggered(gap, budget, range, committed || belowLower && gap > 1e-8) ? gap : null;
  }

  /**
   * The sales that pay for the purchases of the triggered classes when the cash of the portfolio does not. A
   * rebalancing redistributes what is invested rather than bringing in new money, so the purchase of an underweight
   * class is financed out of the overweight ones - also when each of them is still inside its own tolerance, which is
   * the usual case in a fully invested portfolio: the overweight that mirrors one large underweight is spread over
   * several classes. The missing amount is taken from every overweight strategic class in proportion to its overweight,
   * and never more than that overweight, so no class is pushed below its own target. An owned class asks for funding
   * when it is bought to its explicit lower limit, but is never a source.
   *
   * @param inputs     the buckets of the hierarchy
   * @param equity     net equity of the portfolio
   * @param budget     investment budget the class ranges are measured against
   * @param config     the rebalancing configuration
   * @param committed  classes an earlier checkpoint already decided, which count as triggered
   * @param cash       cash of the portfolio in tenant currency, available to the purchases first
   * @param belowLower the AlgoTop is below its explicit lower limit, so every strategic class below its target counts as
   *                   triggered
   * @return the exposure reduction per AlgoAssetclass id, empty when the cash suffices or nothing is overweight
   */
  static Map<Integer, Double> fundingSales(List<BucketInput> inputs, double equity, double budget,
      RebalancingTop config, Set<Integer> committed, double cash, boolean belowLower) {
    double net = 0;
    Map<Integer, Double> overweight = new HashMap<>();
    for (BucketInput input : inputs) {
      Double requested = classRequest(input, equity, budget, config, committed.contains(input.bucket().getId()),
          belowLower);
      if (requested != null) {
        net += requested;
      } else if (!input.tactical()) {
        double gap = Math.max(0, equity * input.targetPercentage() / 100) - input.actual();
        if (gap < -1e-8) {
          overweight.put(input.bucket().getId(), -gap);
        }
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

  /** Funding without a lower AlgoTop limit, the case of every hierarchy that sets none. */
  static Map<Integer, Double> fundingSales(List<BucketInput> inputs, double equity, double budget,
      RebalancingTop config, Set<Integer> committed, double cash) {
    return fundingSales(inputs, equity, budget, config, committed, cash, false);
  }

  /** The parent decides the adjustment; securities only decide where that adjustment can be placed. */
  private void allocateClass(AlgoTop top, BucketInput input, RebalancingTop config, double equity, double budget,
      boolean breach, boolean committed, boolean belowLower, double funding, boolean shortClass, Map<Integer, Double> exposure,
      Map<Integer, Double> signed, UnitValues unitValues, LocalDate date, Locale locale,
      AlgoHistoricalValuationService.ClosingPrices market, List<RebalancingPlan.Line> lines,
      List<RebalancingPlan.ClassAdjustment> adjustments) {
    AlgoAssetclass bucket = input.bucket();
    boolean owned = input.tactical();
    requireWeightsComplete(input.members().stream().map(AlgoSecurity::getPercentage).toList(), label(bucket, locale));
    double target = Math.max(0, equity * input.targetPercentage() / 100);
    double gap = target - input.actual();
    double drift = budget > 0 ? -gap / budget * 100 : input.actual() > 0 ? 100 : 0;
    double band = securityBand(bucket, config);
    int limit = bucket.getMaxTradedSecuritiesPerAssetclass() == null ? config.getMaxTradedSecuritiesPerAssetclass()
        : bucket.getMaxTradedSecuritiesPerAssetclass();
    Double request = classRequest(input, equity, budget, config, committed, belowLower);
    boolean triggered = request != null;
    boolean funds = !triggered && !owned && funding > 1e-8;
    String breachReason = equity <= 0 ? REASON_NON_POSITIVE_EQUITY : REASON_EXPOSURE_BREACH;
    String blocked = owned ? !triggered ? REASON_TACTICAL_CEILING : request > 0 && breach ? breachReason : null
        : gap > 0 && breach ? breachReason : null;
    boolean trades = (triggered || funds) && blocked == null;
    ClassMembers prepared = classMembers(input.members(), owned, band, exposure, unitValues, date, market, trades);
    double requested = triggered ? request : funds ? -funding : 0;
    var allocation = trades
        ? AlgoClassRebalancingAllocator.allocateAmount(target, requested, limit, prepared.candidates(), top.getId(),
            bucket.getId(), date)
        : new AlgoClassRebalancingAllocator.Selection(Map.of(), requested, blocked);
    adjustments.add(new RebalancingPlan.ClassAdjustment(bucket.getId(), drift, band, limit, requested,
        requested - allocation.residual(), allocation.residual(), allocation.reason()));
    replaceClassLine(lines, drift, requested - allocation.residual(),
        allocation.reason() == null && funds ? REASON_FUNDING_SOURCE : allocation.reason(), shortClass,
        rangeSide(drift, input.range(config), owned));
    String holdReason = owned && !triggered ? REASON_TACTICAL_CEILING
        : !triggered && !funds ? REASON_WITHIN_TOLERANCE : blocked != null ? blocked : "REBALANCE_NOT_SELECTED";
    for (var candidate : prepared.candidates()) {
      AlgoSecurity member = prepared.byId().get(candidate.idSecurity());
      lines.add(selectedLine(bucket, member, input.targetPercentage(), target, equity, candidate,
          prepared.ranges().get(candidate.idSecurity()), owned, signed.getOrDefault(candidate.idSecurity(), 0.0) < 0,
          unitValues.of(member.getSecurity(), date), allocation.changes().get(candidate.idSecurity()), holdReason));
    }
  }

  /**
   * Which side of its range a measure lies on, for the breach alarm. An owned node breaches only a limit the user set
   * explicitly; its derived range is the room of its entry strategy.
   *
   * @param measure deviation from the target, on the same base as the range widths
   * @param range   the resolved range
   * @param owned   the node is owned by an entry strategy
   * @return 1 above, -1 below, 0 inside
   */
  private static byte rangeSide(double measure, AlgoAllocationRange.Range range, boolean owned) {
    if ((!owned || range.upperExplicit()) && measure > range.above() + 1e-8) {
      return 1;
    }
    return (byte) ((!owned || range.lowerExplicit()) && measure < -range.below() - 1e-8 ? -1 : 0);
  }

  /** Security band of a class in percentage points of its target: the class override, else the strategy default. */
  private static double securityBand(AlgoAssetclass bucket, RebalancingTop config) {
    return bucket.getSecurityDeviationPercentage() == null ? config.getSecurityDeviationPercentage()
        : bucket.getSecurityDeviationPercentage();
  }

  private record ClassMembers(Map<Integer, AlgoSecurity> byId,
      List<AlgoClassRebalancingAllocator.Candidate> candidates, Map<Integer, AlgoAllocationRange.Range> ranges) {
  }

  /**
   * Multiple account assignments of an instrument share one exposure, target weight, range and selection slot. Their
   * weights are summed; a limit set explicitly on one of the rows makes that side the sum of the resolved limits of all
   * rows, clamped to 0..100, while a side no row sets is derived from the summed weight.
   */
  private ClassMembers classMembers(List<AlgoSecurity> members, boolean owned, double band,
      Map<Integer, Double> exposure, UnitValues unitValues, LocalDate date,
      AlgoHistoricalValuationService.ClosingPrices market, boolean needVolume) {
    Map<Integer, AlgoSecurity> distinct = new LinkedHashMap<>();
    Map<Integer, List<AlgoSecurity>> rows = new LinkedHashMap<>();
    for (AlgoSecurity member : members) {
      if (member.getSecurity() != null) {
        int id = member.getSecurity().getIdSecuritycurrency();
        distinct.putIfAbsent(id, member);
        rows.computeIfAbsent(id, _ -> new ArrayList<>()).add(member);
      }
    }
    List<AlgoClassRebalancingAllocator.Candidate> candidates = new ArrayList<>();
    Map<Integer, AlgoAllocationRange.Range> ranges = new HashMap<>();
    distinct.forEach((id, member) -> {
      Security security = member.getSecurity();
      AlgoAllocationRange.Range range = mergedLeafRange(rows.get(id), owned, band);
      ranges.put(id, range);
      Double unit = unitValues.of(security, date);
      boolean eligible = unit != null && Double.isFinite(unit) && unit > 0
          && (security.getActiveFromDate() == null || !date.isBefore(security.getActiveFromDate()))
          && (security.getActiveToDate() == null || !date.isAfter(security.getActiveToDate()));
      candidates.add(new AlgoClassRebalancingAllocator.Candidate(id, range.target(), exposure.getOrDefault(id, 0.0),
          needVolume && eligible ? market.volume(id, date) : null, eligible, range.lower(), range.upper()));
    });
    return new ClassMembers(distinct, candidates, ranges);
  }

  private static AlgoAllocationRange.Range mergedLeafRange(List<AlgoSecurity> rows, boolean owned, double band) {
    double weight = 0;
    for (AlgoSecurity row : rows) {
      weight += requiredWeight(row.getPercentage(), row.getSecurity().getName());
    }
    Double lower = null;
    Double upper = null;
    if (rows.stream().anyMatch(r -> r.getLowerPercentage() != null || r.getUpperPercentage() != null)) {
      double lowerSum = 0;
      double upperSum = 0;
      for (AlgoSecurity row : rows) {
        var range = AlgoAllocationRange.leafRange(row, requiredWeight(row.getPercentage(), row.getSecurity().getName()),
            1, owned, band);
        lowerSum += range.lower();
        upperSum += range.upper();
      }
      lower = rows.stream().anyMatch(r -> r.getLowerPercentage() != null) ? AlgoAllocationRange.clamp(lowerSum) : null;
      upper = rows.stream().anyMatch(r -> r.getUpperPercentage() != null) ? AlgoAllocationRange.clamp(upperSum) : null;
    }
    return AlgoAllocationRange.leafRange(weight, lower, upper, owned, band);
  }

  private static double classExposure(List<AlgoSecurity> members, Map<Integer, Double> exposure) {
    return members.stream().filter(member -> member.getSecurity() != null)
        .map(member -> member.getSecurity().getIdSecuritycurrency()).distinct()
        .mapToDouble(id -> exposure.getOrDefault(id, 0.0)).sum();
  }

  /** Class recommendations show what the selected instruments can accomplish, with any residual reported separately. */
  private void replaceClassLine(List<RebalancingPlan.Line> lines, double drift, double change, String limitReason,
      boolean shortClass, byte rangeSide) {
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
            limitReason == null ? line.rationale() : limitReason, drift, change, line.lowerPercentage(),
            line.upperPercentage(), rangeSide));
  }

  /**
   * One instrument of a class at a checkpoint. Its range is the capacity the allocator worked with, shown as a share of
   * net equity: never below 0, never above the whole class, and nothing for an instrument weighted 0.
   */
  private RebalancingPlan.Line selectedLine(AlgoAssetclass bucket, AlgoSecurity member, double classPercentage,
      double classTarget, double equity, AlgoClassRebalancingAllocator.Candidate candidate,
      AlgoAllocationRange.Range range, boolean owned, boolean shortPosition, Double unitValue, Double change,
      String holdReason) {
    Security security = member.getSecurity();
    double targetPercentage = classPercentage * candidate.weight() / 100;
    double actualPercentage = equity == 0 ? 0 : candidate.exposure() / equity * 100;
    double parentDeviation = classTarget > 0 ? candidate.exposure() / classTarget * 100 - candidate.weight() : 0;
    boolean selected = change != null;
    boolean sell = selected && ((change < 0) != shortPosition);
    String reason = selected ? change < 0 ? "REBALANCE_CLASS_REDUCTION" : "REBALANCE_CLASS_INCREASE"
        : !candidate.eligible() ? "REBALANCE_INELIGIBLE" : holdReason;
    double lowerShare = Math.max(0, candidate.lowerShare());
    double upperShare = candidate.weight() == 0 ? 0 : Math.min(100, candidate.upperShare());
    byte side = classTarget > 0 ? rangeSide(parentDeviation, new AlgoAllocationRange.Range(candidate.weight(),
        candidate.weight() - lowerShare, upperShare - candidate.weight(), range.lowerExplicit(),
        range.upperExplicit()), owned) : 0;
    return new RebalancingPlan.Line(StrategyHelper.SECURITY_LEVEL_LETTER, member.getId(), bucket.getId(),
        security.getId(), security.getName(), owned, targetPercentage, actualPercentage,
        actualPercentage - targetPercentage, classTarget * candidate.weight() / 100, candidate.exposure(),
        selected ? sell ? AlgoRecommendationAction.REBALANCE_SELL : AlgoRecommendationAction.REBALANCE_BUY
            : REASON_EXPOSURE_BREACH.equals(reason) || REASON_NON_POSITIVE_EQUITY.equals(reason)
                ? AlgoRecommendationAction.REBALANCE_BLOCKED
                : AlgoRecommendationAction.REBALANCE_HOLD,
        selected ? Math.abs(change) : null, selected ? Math.abs(change) / unitValue : null, reason, parentDeviation,
        change, classPercentage * lowerShare / 100, classPercentage * upperShare / 100, side);
  }

  /**
   * Instrument lines of the initial plan. A strategic instrument is sized to its target, exactly or within its range;
   * one not held yet is always due, because with a small weight its whole target may lie inside the band. An owned
   * instrument is only brought into the limits set explicitly on it or on its class, a class limit applying to each
   * instrument in proportion to its weight.
   */
  private List<RebalancingPlan.Line> securityLines(BucketInput input, RebalancingTop config, double topPercentage,
      double equity, boolean banded, boolean breach, Map<Integer, Double> exposure, Map<Integer, Double> signed,
      UnitValues unitValue, LocalDate valuationDate, Locale locale) {
    AlgoAssetclass bucket = input.bucket();
    double bucketTargetPercentage = input.targetPercentage();
    double band = securityBand(bucket, config);
    requireWeightsComplete(input.members().stream().map(AlgoSecurity::getPercentage).toList(), label(bucket, locale));
    List<RebalancingPlan.Line> lines = new ArrayList<>();
    for (AlgoSecurity member : input.members()) {
      Security security = member.getSecurity();
      if (security == null) {
        continue;
      }
      double weight = requiredWeight(member.getPercentage(), security.getName());
      double targetPercentage = bucketTargetPercentage * weight / 100.0;
      double actual = actualOf(member, exposure);
      var leaf = AlgoAllocationRange.leafRange(member, weight, 1, input.tactical(), band);
      AlgoAllocationRange.Range sizing = input.tactical()
          ? ownedLeafLimits(leaf, input.range(config).onBase(topPercentage), weight, bucketTargetPercentage)
          : banded && actual > 0 ? leaf.onBase(bucketTargetPercentage)
              : new AlgoAllocationRange.Range(targetPercentage, 0, 0, false, false);
      var line = line(StrategyHelper.SECURITY_LEVEL_LETTER, member.getIdAlgoAssetclassSecurity(),
          bucket.getIdAlgoAssetclassSecurity(), security.getIdSecuritycurrency(), security.getName(), input.tactical(),
          targetPercentage, actual, equity, sizing, breach, actualOf(member, signed) < 0,
          unitValue.of(security, valuationDate));
      lines.add(input.tactical() ? line
          : line.withRange(bucketTargetPercentage * Math.max(0, leaf.lower()) / 100,
              weight == 0 ? 0 : bucketTargetPercentage * Math.min(100, leaf.upper()) / 100, (byte) 0));
    }
    return lines;
  }

  /**
   * The limits of an owned instrument in percent of net equity: its own explicit limit, or the explicit limit of its
   * class in proportion to its weight, the tighter one where both are set. A side neither sets stays derived.
   */
  private static AlgoAllocationRange.Range ownedLeafLimits(AlgoAllocationRange.Range leaf,
      AlgoAllocationRange.Range classRange, double weight, double bucketTargetPercentage) {
    double target = bucketTargetPercentage * weight / 100;
    Double lower = null;
    Double upper = null;
    if (leaf.lowerExplicit() || classRange.lowerExplicit()) {
      lower = Math.max(leaf.lowerExplicit() ? bucketTargetPercentage * leaf.lower() / 100 : 0,
          classRange.lowerExplicit() ? classRange.lower() * weight / 100 : 0);
    }
    if (leaf.upperExplicit() || classRange.upperExplicit()) {
      upper = Math.min(leaf.upperExplicit() ? bucketTargetPercentage * leaf.upper() / 100 : target,
          classRange.upperExplicit() ? classRange.upper() * weight / 100 : target);
    }
    return new AlgoAllocationRange.Range(target, lower == null ? target : target - lower,
        upper == null ? 0 : upper - target, lower != null, upper != null);
  }

  private RebalancingPlan.Line topLine(AlgoTop algoTop, double topPercentage, AlgoAllocationRange.Range range,
      double equity, double gross, boolean breach, boolean belowLower) {
    double actualPercentage = equity == 0 ? 0 : gross / equity * 100.0;
    return new RebalancingPlan.Line(StrategyHelper.TOP_LEVEL_LETTER, algoTop.getIdAlgoAssetclassSecurity(), null, null,
        algoTop.getName(), false, topPercentage, actualPercentage, actualPercentage - topPercentage,
        equity * topPercentage / 100.0, gross,
        breach ? AlgoRecommendationAction.REBALANCE_SELL : AlgoRecommendationAction.REBALANCE_HOLD, null, null,
        breach ? REASON_EXPOSURE_BREACH : belowLower ? REASON_BELOW_LOWER_LIMIT : REASON_WITHIN_TOLERANCE)
        .withRange(range.lower(), range.upper(), (byte) (breach ? 1 : belowLower ? -1 : 0));
  }

  /**
   * Turns one target and one actual exposure into a line. This is the single place where the direction of the trade,
   * the blocking rules and the units are decided, so that a bucket line and an instrument line cannot disagree.
   *
   * @param owned the node is owned by an entry strategy: it is traded only out of an explicit limit, and then to that
   *              limit rather than to its target
   * @param range the range in percent of net equity; a strategic line inside it holds
   */
  private RebalancingPlan.Line line(String levelType, Integer idNode, Integer idParent, Integer idSecuritycurrency,
      String label, boolean owned, double targetPercentage, double actual, double equity,
      AlgoAllocationRange.Range range, boolean breach, boolean shortPosition, Double unitValue) {
    double targetAmount = equity * targetPercentage / 100.0;
    double actualPercentage = equity == 0 ? 0 : actual / equity * 100.0;
    double deviation = actualPercentage - targetPercentage;
    double lower = targetPercentage - range.below();
    double upper = targetPercentage + range.above();
    double difference = actual - targetAmount;
    String holdReason = REASON_WITHIN_TOLERANCE;
    if (owned) {
      boolean underLower = range.lowerExplicit() && deviation < -range.below();
      boolean overUpper = range.upperExplicit() && deviation > range.above();
      holdReason = underLower || overUpper ? null : REASON_TACTICAL_CEILING;
      difference = actual - equity * (underLower ? lower : upper) / 100.0;
    } else if (deviation >= -range.below() && deviation <= range.above()) {
      holdReason = REASON_WITHIN_TOLERANCE;
    } else {
      holdReason = null;
    }
    boolean reducing = difference > 0;
    if (holdReason != null) {
      return hold(levelType, idNode, idParent, idSecuritycurrency, label, owned, targetPercentage, actualPercentage,
          deviation, targetAmount, actual, AlgoRecommendationAction.REBALANCE_HOLD, holdReason, lower, upper);
    }
    if (!reducing && breach) {
      return hold(levelType, idNode, idParent, idSecuritycurrency, label, owned, targetPercentage, actualPercentage,
          deviation, targetAmount, actual, AlgoRecommendationAction.REBALANCE_BLOCKED,
          equity <= 0 ? REASON_NON_POSITIVE_EQUITY : REASON_EXPOSURE_BREACH, lower, upper);
    }
    double amount = Math.abs(difference);
    Double units = unitValue == null || unitValue <= 0 ? null : amount / unitValue;
    // The action is the trade, not the exposure. Reducing a long position sells; reducing a short one buys it back,
    // and a report that told the user to sell more of what is already too short would be exactly wrong.
    boolean sell = reducing != shortPosition;
    return new RebalancingPlan.Line(levelType, idNode, idParent, idSecuritycurrency, label, owned, targetPercentage,
        actualPercentage, deviation, targetAmount, actual,
        sell ? AlgoRecommendationAction.REBALANCE_SELL : AlgoRecommendationAction.REBALANCE_BUY, amount, units,
        units == null && idSecuritycurrency != null ? REASON_NO_PRICE
            : reducing ? REASON_ABOVE_TARGET : REASON_BELOW_TARGET).withRange(lower, upper, (byte) 0);
  }

  private static RebalancingPlan.Line hold(String levelType, Integer idNode, Integer idParent,
      Integer idSecuritycurrency, String label, boolean owned, double targetPercentage, double actualPercentage,
      double deviation, double targetAmount, double actual, AlgoRecommendationAction action, String reason,
      double lower, double upper) {
    return new RebalancingPlan.Line(levelType, idNode, idParent, idSecuritycurrency, label, owned, targetPercentage,
        actualPercentage, deviation, targetAmount, actual, action, null, null, reason).withRange(lower, upper,
            (byte) 0);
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
   * A bucket is owned when something other than the rebalancing itself decides when its positions are opened. Its
   * allocated amount is then a ceiling: filling it here would open a position the entry strategy has not asked for, and
   * the two would then fight over the same budget. Only limits set explicitly on it are enforced by the rebalancing.
   */
  boolean isOwned(AlgoAssetclass bucket, List<AlgoSecurity> members, Integer idOwnerTenant) {
    if (carriesEntryStrategy(bucket.getIdAlgoAssetclassSecurity(), idOwnerTenant)) {
      return true;
    }
    return members.stream().anyMatch(m -> carriesEntryStrategy(m.getIdAlgoAssetclassSecurity(), idOwnerTenant));
  }

  private boolean carriesEntryStrategy(Integer idNode, Integer idOwnerTenant) {
    return algoStrategyJpaRepository.findByIdAlgoAssetclassSecurityAndIdTenant(idNode, idOwnerTenant).stream()
        .anyMatch(s -> AlgoAllocationRange.isEntryStrategy(s.getAlgoStrategyImplementations()));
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
   * @return true when the assigned monitoring hierarchy of a tenant has a rebalancing strategy and no plan of today,
   *         or an exposure signal of it has a sample newer than its stored regime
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
        .filter(LocalDate.now()::equals).isEmpty() || exposureMonitoring.hasNewSample(algoTop, lastCompletedDay());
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
    AlgoExposureMonitoringService.Evaluation exposure = exposureMonitoring.evaluate(algoTop, lastCompletedDay());
    try {
      // An invalid or overlapping exposure signal blocks the readiness for rebalancing, so such a hierarchy is not
      // monitored rather than traded on a regime of the wrong signal.
      readinessService.requireReadyForRebalancing(algoTop, Locale.ROOT);
      plan = plan(idTenant, algoTop, lastCompletedDay(), Locale.ROOT, null, repositoryPrices(), exposure.scales());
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
      if (!decision.changed() || decision.first() && decision.leaves().stream().noneMatch(traded::contains))
        continue;
      List<Object> details = new ArrayList<>(List.of("strategy", decision.strategy().getIdAlgoRuleStrategy(),
          "observed", decision.observed().getName(), "regime", decision.regime(), "sampleDate", decision.sampleDate(),
          "price", decision.price()));
      decision.indicators().forEach((name, value) -> {
        details.add(name);
        details.add(value);
      });
      algoAlarmRecorder.record(
          new AlgoAlertScope(plan.idTenant(), decision.strategy(), decision.observed(), algoTop.getName(), true),
          AlgoSignalKind.EXPOSURE_SIGNAL,
          (byte) (decision.regime() == grafioschtrader.algo.strategy.model.exposure.ExposureRegime.INVESTED ? 1 : -1),
          AlgoAlarmDetails.of(details.toArray()), today);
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
   * The lines of a plan that are outside their allocation range, independent of whether a checkpoint is due. The AlgoTop
   * breaches above its upper limit, when net equity is not positive, and below an explicit lower limit; a class when it
   * lies outside its range, the same test that makes it traded at a checkpoint; an instrument when it lies outside the
   * range of its capacity within the class. An owned node breaches only a limit set explicitly on it.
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
    AlgoStrategy strategy = requireRebalancingStrategy(algoTop);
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
    AlgoStrategy strategy = requireRebalancingStrategy(algoTop);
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
