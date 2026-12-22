package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.algo.RebalancingPlan;
import grafioschtrader.algo.strategy.model.AlgoStrategyImplementationType;
import grafioschtrader.algo.strategy.model.alerts.AlertConfigAdapter;
import grafioschtrader.algo.strategy.model.rebalacing.RebalancingTop;
import grafioschtrader.entities.AlgoAssetclass;
import grafioschtrader.entities.AlgoSecurity;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.repository.AlgoAssetclassJpaRepository;
import grafioschtrader.repository.AlgoRecommendationJpaRepository;
import grafioschtrader.repository.AlgoSecurityJpaRepository;
import grafioschtrader.repository.AlgoStrategyJpaRepository;
import grafioschtrader.repository.AlgoTopJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.service.AlgoHistoricalValuationService.Snapshot;
import grafioschtrader.service.AlgoRebalancingPlanBuilder.Construction;
import grafioschtrader.service.AlgoRebalancingPlanBuilder.LoadedBucket;
import grafioschtrader.service.AlgoRebalancingPlanBuilder.UnitValues;

/**
 * Compares an AlgoTop against the holdings it describes and says what would restore the configured allocation.
 *
 * <p>
 * The service decides, it does not act. Historical replay and forward scenarios drive the same calculation with their
 * own market observations, which is why the plan is built from a supplied snapshot rather than from whatever the
 * database happens to hold at the moment of the call. Pure allocation arithmetic lives in
 * {@link AlgoRebalancingPlanBuilder}; scheduled live monitoring, persistence and alerting live in
 * {@link AlgoRebalancingMonitoringService}.
 * </p>
 */
@Service
public class AlgoRebalancingService {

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
  private AlgoMonitoringService algoMonitoringService;

  @Autowired
  private AlgoTopReadinessService readinessService;

  @Autowired
  private AlgoExposureMonitoringService exposureMonitoring;

  @Autowired
  private MessageSource messageSource;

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
  AlgoHistoricalValuationService.ClosingPrices repositoryPrices() {
    return new AlgoHistoricalValuationService.ClosingPrices() {
      @Override
      public Double close(Integer id, LocalDate date) {
        return closingPrice(id, date);
      }

      @Override
      public Long volume(Integer id, LocalDate date) {
        return historyquoteJpaRepository.findFirstByIdSecuritycurrencyAndDateLessThanEqualOrderByDateDesc(id, date)
            .map(Historyquote::getVolume).orElse(null);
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

  private RebalancingPlan evaluate(Integer idTenant, AlgoTop algoTop, LocalDate valuationDate, Locale locale,
      LocalDate lastRebalancedOn, AlgoHistoricalValuationService.ClosingPrices market, Construction construction,
      Set<Integer> committed, ExposureScales scales) {
    if (market.allocation() != null) {
      algoTop = market.allocation().top(algoTop);
    }
    AlgoStrategy strategy = requireRebalancingStrategy(algoTop);
    RebalancingTop config = requireConfig(strategy, algoTop);
    List<LoadedBucket> buckets = loadBuckets(algoTop, locale, market);
    Snapshot snapshot = valuation.value(idTenant, valuationDate, market, targetCurrencies(buckets));
    snapshot.requireAvailable();
    LocalDate lastCheckpoint = lastCheckpoint(idTenant, algoTop, lastRebalancedOn);
    return AlgoRebalancingPlanBuilder.build(idTenant, algoTop, strategy, config, buckets, snapshot, valuationDate,
        lastCheckpoint, market, construction, committed, scales);
  }

  /**
   * Loads the hierarchy buckets and their members once, applying any replay allocation override and stripping explicit
   * limits from leaves controlled by exposure signals so the plan builder stays free of repository access.
   */
  private List<LoadedBucket> loadBuckets(AlgoTop algoTop, Locale locale,
      AlgoHistoricalValuationService.ClosingPrices market) {
    List<AlgoAssetclass> buckets = sortedBuckets(algoTop, locale);
    if (market.allocation() != null) {
      buckets = market.allocation().buckets(buckets);
    }
    boolean topSignal = carriesExposureSignal(algoTop.getIdAlgoAssetclassSecurity(), algoTop.getIdTenant());
    List<LoadedBucket> loaded = new ArrayList<>(buckets.size());
    for (AlgoAssetclass bucket : buckets) {
      List<AlgoSecurity> raw = algoSecurityJpaRepository
          .findByIdAlgoSecurityParentAndIdTenant(bucket.getIdAlgoAssetclassSecurity(), algoTop.getIdTenant());
      if (market.allocation() != null) {
        raw = market.allocation().securities(raw);
      }
      List<AlgoSecurity> rebalancingMembers = withoutSignalLimits(raw,
          topSignal || carriesExposureSignal(bucket.getIdAlgoAssetclassSecurity(), algoTop.getIdTenant()),
          algoTop.getIdTenant());
      boolean owned = isOwned(bucket, rebalancingMembers, algoTop.getIdTenant());
      loaded.add(new LoadedBucket(bucket, raw, rebalancingMembers, owned, label(bucket, locale)));
    }
    return loaded;
  }

  /**
   * The currencies of every instrument the hierarchy targets. A target not yet held still needs its exchange rate to be
   * sized, and the valuation otherwise only converts the currencies of existing cash accounts and positions - so an
   * environment without an account in the instrument's currency would never buy it, although the purchase converts
   * inside the trade.
   */
  private Set<String> targetCurrencies(List<LoadedBucket> buckets) {
    Set<String> currencies = new TreeSet<>();
    for (LoadedBucket bucket : buckets) {
      bucket.rawMembers().stream().map(AlgoSecurity::getSecurity).filter(Objects::nonNull)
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
    ExposureScales scales = idTenant.equals(idOwnerTenant)
        && algoMonitoringService.isAssigned(algoTop.getIdTenant(), algoTop.getId())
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

  AlgoStrategy requireRebalancingStrategy(AlgoTop algoTop) {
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
    RebalancingTop config = requireConfig(requireRebalancingStrategy(algoTop), algoTop);
    LocalDate last = lastCheckpoint(idTenant, algoTop, lastRebalancedOn);
    return last == null || !valuationDate.isBefore(last.plusDays(checkpointInterval(config)));
  }

  private Optional<AlgoStrategy> findRebalancingStrategy(AlgoTop algoTop) {
    return algoStrategyJpaRepository
        .findByIdAlgoAssetclassSecurityAndIdTenant(algoTop.getIdAlgoAssetclassSecurity(), algoTop.getIdTenant())
        .stream()
        .filter(s -> s.getAlgoStrategyImplementations() == AlgoStrategyImplementationType.AS_HOLDING_TOP_REBALANCING)
        .findFirst();
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Exposure targets
  // ---------------------------------------------------------------------------------------------------------------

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
   * Unscaled strategic amounts and signal limits from the same closing valuation and allocation as the rebalancing
   * plan.
   */
  @Transactional(readOnly = true)
  public ExposureTargets exposureTargets(Integer idTenant, AlgoTop algoTop, LocalDate date,
      AlgoHistoricalValuationService.ClosingPrices market, Set<Integer> securities) {
    if (market.allocation() != null) {
      algoTop = market.allocation().top(algoTop);
    }
    List<AlgoAssetclass> buckets = algoAssetclassJpaRepository
        .findByIdTenantAndIdAlgoAssetclassParent(algoTop.getIdTenant(), algoTop.getId());
    if (market.allocation() != null) {
      buckets = market.allocation().buckets(buckets);
    }
    Map<AlgoAssetclass, List<AlgoSecurity>> membersByBucket = new LinkedHashMap<>();
    Set<String> currencies = new TreeSet<>();
    for (var bucket : buckets) {
      var members = algoSecurityJpaRepository.findByIdAlgoSecurityParentAndIdTenant(bucket.getId(),
          algoTop.getIdTenant());
      if (market.allocation() != null) {
        members = market.allocation().securities(members);
      }
      membersByBucket.put(bucket, members);
      members.stream().map(AlgoSecurity::getSecurity).filter(Objects::nonNull)
          .forEach(security -> currencies.add(security.getCurrency()));
    }
    Snapshot snapshot = valuation.value(idTenant, date, market, currencies);
    snapshot.requireAvailable();
    Map<Integer, Double> exposure = AlgoRebalancingPlanBuilder.exposureBySecurity(snapshot);
    UnitValues units = new UnitValues(snapshot, AlgoRebalancingPlanBuilder.unitValueBySecurity(snapshot), market);
    Map<Integer, ExposureTarget> result = new LinkedHashMap<>();
    for (var entry : membersByBucket.entrySet()) {
      AlgoAssetclass bucket = entry.getKey();
      for (var member : entry.getValue()) {
        Security security = member.getSecurity();
        if (security == null || !securities.contains(security.getId())) {
          continue;
        }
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
    double invested = snapshot.positions().stream()
        .mapToDouble(p -> p.closingValue() * AlgoRebalancingPlanBuilder.fx(snapshot, p)).sum();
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

  // ---------------------------------------------------------------------------------------------------------------
  // Hierarchy
  // ---------------------------------------------------------------------------------------------------------------

  /**
   * The explicit limits of a leaf an exposure signal controls are the signal's regime limits, not a rebalancing band:
   * the rebalancing keeps the derived band around the effective weight the signal left the leaf with. Such leaves are
   * therefore handed to the allocator as detached copies without explicit limits; every other leaf is passed unchanged.
   */
  private List<AlgoSecurity> withoutSignalLimits(List<AlgoSecurity> members, boolean classSignal,
      Integer idOwnerTenant) {
    List<AlgoSecurity> result = new ArrayList<>(members.size());
    for (AlgoSecurity member : members) {
      boolean limited = member.getLowerPercentage() != null || member.getUpperPercentage() != null;
      if (limited && member.getSecurity() != null
          && (classSignal || carriesExposureSignal(member.getIdAlgoAssetclassSecurity(), idOwnerTenant))) {
        AlgoSecurity copy = new AlgoSecurity();
        BeanUtils.copyProperties(member, copy);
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
