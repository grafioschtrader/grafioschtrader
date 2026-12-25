package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

import org.springframework.context.MessageSource;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.GlobalConstants;
import grafioschtrader.algo.strategy.model.AlgoStrategyImplementationType;
import grafioschtrader.algo.strategy.model.alerts.AlertConfigAdapter;
import grafioschtrader.algo.strategy.model.complex.StrategyConfigValidator;
import grafioschtrader.algo.strategy.model.rebalacing.RebalancingTop;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.dto.AlgoTopReadiness;
import grafioschtrader.dto.AlgoTopReadiness.Issue;
import grafioschtrader.entities.AlgoAssetclass;
import grafioschtrader.entities.AlgoSecurity;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.AlgoTopAssetSecurity;
import grafioschtrader.repository.AlgoAssetclassJpaRepository;
import grafioschtrader.repository.AlgoStrategyJpaRepository;
import grafioschtrader.repository.WatchlistJpaRepository;

/**
 * Decides whether a rule-based strategy can be used as it stands: for a simulation environment and its replay, and for
 * the rebalancing comparison.
 *
 * <p>
 * The result is derived on every read and never stored. A strategy is assembled one node at a time, so its weightings
 * legitimately fail to add up while it is being built, and several findings change without the strategy being saved at
 * all - an instrument's active period ends, the linked watchlist loses a security. A persisted flag would be stale in
 * exactly those cases.
 * </p>
 *
 * <p>
 * Only what the engines themselves refuse is blocking: the weighting rules of {@code AlgoRebalancingService} and
 * {@code AlgoExposureBudget}, the rebalancing configuration, the security bands, the preconditions of an active Mean
 * Reversion Dip, and a direct bond without a coupon rate, whose interest a replay could not pay. What the engines
 * tolerate - an unsuitable instrument, which a replay excludes and redistributes, or an asset class without a tradable
 * security, which simply stays uninvested - is reported without blocking. Findings that depend on a date, an
 * environment or price data are not decided here; the gate that knows that context still refuses them.
 * </p>
 */
@Service
public class AlgoTopReadinessService {

  public static final String TOP_WEIGHT_INVALID = "algo.readiness.top.weight.invalid";
  public static final String WEIGHTS_INCOMPLETE = "algo.readiness.weights.incomplete";
  public static final String WEIGHT_INVALID = "algo.readiness.weight.invalid";
  public static final String REBALANCING_MISSING = "algo.readiness.rebalancing.missing";
  public static final String REBALANCING_CONFIG = "algo.readiness.rebalancing.config";
  public static final String BAND_INVALID = "algo.readiness.band.invalid";
  public static final String MEAN_REVERSION_CONFIG = "algo.readiness.mean.reversion.config";
  public static final String MEAN_REVERSION_WATCHLIST = "algo.readiness.mean.reversion.watchlist";
  public static final String SECURITY_AMBIGUOUS = "algo.readiness.security.ambiguous";
  public static final String ASSETCLASS_NO_INSTRUMENT = "algo.readiness.assetclass.no.instrument";
  public static final String INSTRUMENT_UNSUITABLE = "algo.readiness.instrument.unsuitable";
  public static final String BOND_COUPON_MISSING = "algo.readiness.bond.coupon.missing";
  public static final String RANGE_ORDER = "algo.readiness.range.order";
  public static final String TOP_FULLY_INVESTED = "algo.readiness.top.fully.invested";
  public static final String EXPOSURE_INERT = "algo.readiness.exposure.inert";

  /**
   * Column of the hierarchy view that shows the distribution icon or the coupon rate of an instrument. The path does
   * not exist on the entity; it only has to match the field of that column in the client.
   */
  public static final String FIELD_DISTRIBUTION = "security.distribution";

  private static final String FIELD_ADDED_PERCENTAGE = "addedPercentage";
  private static final String FIELD_PERCENTAGE = "percentage";
  private static final String FIELD_NAME = "name";

  private final AlgoAssetclassJpaRepository assetclasses;
  private final AlgoStrategyJpaRepository strategies;
  private final WatchlistJpaRepository watchlists;
  private final MessageSource messageSource;
  @org.springframework.beans.factory.annotation.Autowired
  private grafioschtrader.repository.SecurityJpaRepository exposureSecurities;
  @org.springframework.beans.factory.annotation.Autowired
  private AlgoReplayCalendar exposureCalendar;

  public AlgoTopReadinessService(AlgoAssetclassJpaRepository assetclasses, AlgoStrategyJpaRepository strategies,
      WatchlistJpaRepository watchlists, MessageSource messageSource) {
    this.assetclasses = assetclasses;
    this.strategies = strategies;
    this.watchlists = watchlists;
    this.messageSource = messageSource;
  }

  /**
   * Evaluates the strategy and attaches the result to it, so that it reaches the client with the entity.
   *
   * @param top    the strategy, owned by the tenant whose hierarchy it is
   * @param locale language of the messages
   * @return the attached result
   */
  @Transactional(readOnly = true)
  public AlgoTopReadiness attach(AlgoTop top, Locale locale) {
    top.readiness = check(top, assetclasses.findByIdTenantAndIdAlgoAssetclassParent(top.getIdTenant(), top.getId()),
        locale);
    return top.readiness;
  }

  /**
   * Refuses a strategy that a simulation environment or a replay cannot be based on.
   *
   * @throws DataViolationException naming the first blocking finding
   */
  @Transactional(readOnly = true)
  public void requireReadyForReplay(AlgoTop top, Locale locale) {
    AlgoTopReadiness readiness = attach(top, locale);
    if (!readiness.readyForReplay()) {
      throw refusal(readiness);
    }
  }

  /**
   * Refuses a strategy that names one instrument twice for a position strategy when two securities count as one
   * instrument, because an ISIN change of the replayed period connects them.
   *
   * @param top        the strategy, already found ready with its securities taken one by one
   * @param instrument supplies the same value for all securities of one instrument
   * @param locale     language of the messages
   * @throws DataViolationException naming the first blocking finding
   */
  @Transactional(readOnly = true)
  public void requireInstrumentsDistinct(AlgoTop top, UnaryOperator<Integer> instrument, Locale locale) {
    AlgoTopReadiness readiness = check(top,
        assetclasses.findByIdTenantAndIdAlgoAssetclassParent(top.getIdTenant(), top.getId()), instrument, locale);
    if (!readiness.readyForReplay()) {
      throw refusal(readiness);
    }
  }

  /**
   * Refuses a strategy whose rebalancing comparison cannot be computed.
   *
   * @throws DataViolationException naming the first blocking finding, or the missing portfolio rebalance
   */
  @Transactional(readOnly = true)
  public void requireReadyForRebalancing(AlgoTop top, Locale locale) {
    AlgoTopReadiness readiness = attach(top, locale);
    if (!readiness.readyForRebalancing()) {
      throw refusal(readiness);
    }
  }

  /**
   * Evaluates a strategy whose asset classes the caller already loaded, with their securities.
   *
   * @param top     the strategy
   * @param buckets its asset classes
   * @param locale  language of the messages
   * @return findings, blocking ones first
   */
  public AlgoTopReadiness check(AlgoTop top, List<AlgoAssetclass> buckets, Locale locale) {
    return check(top, buckets, UnaryOperator.identity(), locale);
  }

  private AlgoTopReadiness check(AlgoTop top, List<AlgoAssetclass> buckets, UnaryOperator<Integer> instrument,
      Locale locale) {
    List<Issue> issues = new ArrayList<>();
    Integer idTop = top.getIdAlgoAssetclassSecurity();
    if (!validWeight(top.getPercentage())) {
      issues.add(issue(TOP_WEIGHT_INVALID, idTop, FIELD_PERCENTAGE, true, locale, top.getName(),
          String.valueOf(top.getPercentage())));
    }
    checkSum(issues, idTop, top.getName(), buckets.stream().map(AlgoAssetclass::getPercentage).toList(), true, locale);

    Map<Integer, List<AlgoSecurity>> membersByBucket = new HashMap<>();
    Set<Integer> nodeIds = new HashSet<>(Set.of(idTop));
    for (AlgoAssetclass bucket : buckets) {
      List<AlgoSecurity> members = bucket.getAlgoSecurityList() == null ? List.of() : bucket.getAlgoSecurityList();
      membersByBucket.put(bucket.getIdAlgoAssetclassSecurity(), members);
      nodeIds.add(bucket.getIdAlgoAssetclassSecurity());
      members.forEach(member -> nodeIds.add(member.getIdAlgoAssetclassSecurity()));
      checkBucket(issues, top, bucket, members, locale);
    }
    Map<Integer, List<AlgoStrategy>> strategiesByNode = strategies
        .findByIdTenantAndIdAlgoAssetclassSecurityInOrderByIdAlgoRuleStrategy(top.getIdTenant(), nodeIds).stream()
        .collect(Collectors.groupingBy(AlgoStrategy::getIdAlgoAssetclassSecurity));
    boolean rebalancing = checkRebalancing(issues, top, strategiesByNode.getOrDefault(idTop, List.of()), locale);
    checkMeanReversion(issues, top, buckets, membersByBucket, strategiesByNode, instrument, locale);
    checkRanges(issues, top, buckets, membersByBucket, strategiesByNode, locale);
    checkTopCashReserve(issues, top, locale);
    // Portfolio monitoring trades the exposure signals, so an invalid or overlapping one keeps it from monitoring.
    checkExposureSignal(issues, top, buckets, membersByBucket, strategiesByNode, instrument, locale);
    boolean readyForRebalancing = rebalancing && issues.stream().noneMatch(Issue::blocking);

    issues.sort(Comparator.comparing(Issue::blocking).reversed());
    boolean readyForReplay = issues.stream().noneMatch(Issue::blocking);
    return new AlgoTopReadiness(readyForReplay, readyForRebalancing, List.copyOf(issues));
  }

  private void checkBucket(List<Issue> issues, AlgoTop top, AlgoAssetclass bucket, List<AlgoSecurity> members,
      Locale locale) {
    Integer idBucket = bucket.getIdAlgoAssetclassSecurity();
    String label = AlgoRebalancingService.label(bucket, locale, messageSource);
    if (!validWeight(bucket.getPercentage())) {
      issues.add(issue(WEIGHT_INVALID, idBucket, FIELD_PERCENTAGE, true, locale, label,
          String.valueOf(bucket.getPercentage())));
    }
    // The engines skip an empty asset class, so its missing total is shown but does not block.
    checkSum(issues, idBucket, label, members.stream().map(AlgoSecurity::getPercentage).toList(), !members.isEmpty(),
        locale);
    Double band = bucket.getSecurityDeviationPercentage();
    Integer limit = bucket.getMaxTradedSecuritiesPerAssetclass();
    if (band != null && !validBand(band) || limit != null && limit < 1) {
      issues.add(issue(BAND_INVALID, idBucket, null, true, locale, label, band + " / " + limit));
    }
    LocalDate openingDate = top.getReferenceDate() == null ? null : top.getReferenceDate().plusDays(1);
    boolean hasValidInstrument = false;
    for (AlgoSecurity member : members) {
      String memberLabel = member.getSecurity() == null ? String.valueOf(member.getIdAlgoAssetclassSecurity())
          : member.getSecurity().getName();
      if (!validWeight(member.getPercentage())) {
        issues.add(issue(WEIGHT_INVALID, member.getIdAlgoAssetclassSecurity(), FIELD_PERCENTAGE, true, locale,
            memberLabel, String.valueOf(member.getPercentage())));
      }
      boolean eligible = AlgoSecurityEligibility.isEligibleInstrument(member.getSecurity(), openingDate);
      // A replay excludes an unsuitable instrument, so it never pays that bond a coupon.
      if (eligible && member.getSecurity().isSimulationCouponRateMissing()) {
        issues.add(issue(BOND_COUPON_MISSING, member.getIdAlgoAssetclassSecurity(), FIELD_DISTRIBUTION, true, locale,
            memberLabel, ""));
      }
      if (!eligible) {
        issues.add(issue(INSTRUMENT_UNSUITABLE, member.getIdAlgoAssetclassSecurity(), FIELD_NAME, false, locale,
            memberLabel, ""));
      }
      hasValidInstrument |= eligible && weight(member.getPercentage()) > 0;
    }
    if (weight(bucket.getPercentage()) > 0 && !hasValidInstrument) {
      issues.add(issue(ASSETCLASS_NO_INSTRUMENT, idBucket, FIELD_NAME, false, locale, label, ""));
    }
  }

  /** @return whether a portfolio rebalance exists on the top level, complete or not */
  private boolean checkRebalancing(List<Issue> issues, AlgoTop top, List<AlgoStrategy> topStrategies, Locale locale) {
    AlgoStrategy strategy = topStrategies.stream()
        .filter(s -> s.getAlgoStrategyImplementations() == AlgoStrategyImplementationType.AS_HOLDING_TOP_REBALANCING)
        .findFirst().orElse(null);
    Integer idTop = top.getIdAlgoAssetclassSecurity();
    if (strategy == null) {
      issues.add(issue(REBALANCING_MISSING, idTop, null, false, locale, top.getName(), ""));
      return false;
    }
    RebalancingTop config;
    try {
      config = AlertConfigAdapter.read(strategy, RebalancingTop.class);
    } catch (RuntimeException e) {
      config = null;
    }
    if (config == null || config.getThresholdPercentage() == null || config.getTimePeriodPerYear() == null
        || config.getSecurityDeviationPercentage() == null || !Double.isFinite(config.getSecurityDeviationPercentage())
        || config.getMaxTradedSecuritiesPerAssetclass() == null) {
      issues.add(issue(REBALANCING_CONFIG, idTop, null, true, locale, top.getName(), ""));
    } else if (!validBand(config.getSecurityDeviationPercentage())
        || config.getMaxTradedSecuritiesPerAssetclass() < 1) {
      issues.add(issue(BAND_INVALID, idTop, null, true, locale, top.getName(),
          config.getSecurityDeviationPercentage() + " / " + config.getMaxTradedSecuritiesPerAssetclass()));
    }
    return true;
  }

  /**
   * An active Mean Reversion Dip refuses a security outside the linked watchlist, a security held by two asset classes
   * and a configuration that is not executable. A security held twice without such a strategy is only reported, because
   * nothing is decided for it that could be ambiguous.
   */
  private void checkMeanReversion(List<Issue> issues, AlgoTop top, List<AlgoAssetclass> buckets,
      Map<Integer, List<AlgoSecurity>> membersByBucket, Map<Integer, List<AlgoStrategy>> strategiesByNode,
      UnaryOperator<Integer> instrument, Locale locale) {
    Map<Integer, List<AlgoSecurity>> bySecurity = new HashMap<>();
    Set<Integer> meanReversionSecurities = new HashSet<>();
    Set<Integer> watchlist = null;
    for (AlgoAssetclass bucket : buckets) {
      for (AlgoSecurity member : membersByBucket.get(bucket.getIdAlgoAssetclassSecurity())) {
        if (member.getSecurity() == null) {
          continue;
        }
        Integer idSecurity = member.getSecurity().getIdSecuritycurrency();
        bySecurity.computeIfAbsent(instrument.apply(idSecurity), _ -> new ArrayList<>()).add(member);
        List<AlgoStrategy> active = strategiesByNode.getOrDefault(member.getIdAlgoAssetclassSecurity(), List.of())
            .stream()
            .filter(s -> s.isActivatable() && s
                .getAlgoStrategyImplementations() == AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_MEAN_REVERSION_DIP)
            .toList();
        if (active.isEmpty()) {
          continue;
        }
        meanReversionSecurities.add(instrument.apply(idSecurity));
        String label = member.getSecurity().getName();
        for (AlgoStrategy strategy : active) {
          try {
            StrategyConfigValidator.executable(strategy.getStrategyConfig());
          } catch (RuntimeException e) {
            issues.add(issue(MEAN_REVERSION_CONFIG, member.getIdAlgoAssetclassSecurity(), null, true, locale, label,
                e.getMessage() == null ? "" : e.getMessage()));
          }
        }
        if (watchlist == null) {
          watchlist = top.getIdWatchlist() == null ? Set.of()
              : watchlists.securitiesOfWatchlist(top.getIdWatchlist()).stream().map(s -> s.getIdSecuritycurrency())
                  .collect(Collectors.toSet());
        }
        if (!watchlist.contains(idSecurity)) {
          issues.add(issue(MEAN_REVERSION_WATCHLIST, member.getIdAlgoAssetclassSecurity(), FIELD_NAME, true, locale,
              label, ""));
        }
      }
    }
    bySecurity.forEach((idSecurity, members) -> {
      if (members.size() > 1) {
        AlgoSecurity first = members.getFirst();
        issues.add(issue(SECURITY_AMBIGUOUS, first.getIdAlgoAssetclassSecurity(), FIELD_NAME,
            meanReversionSecurities.contains(idSecurity), locale, first.getSecurity().getName(), ""));
      }
    });
  }

  private void checkSum(List<Issue> issues, Integer idNode, String label, List<Float> weights, boolean blocking,
      Locale locale) {
    double sum = weights.stream().mapToDouble(AlgoTopReadinessService::weight).sum();
    if (!Double.isFinite(sum)
        || Math.abs(sum - GlobalConstants.EXPECTED_ADDED_PERCENTAGE) >= GlobalConstants.ADDED_PERCENTAGE_TOLERANCE) {
      issues.add(issue(WEIGHTS_INCOMPLETE, idNode, FIELD_ADDED_PERCENTAGE, blocking, locale, label,
          String.valueOf(DataBusinessHelper.roundPercentage(sum))));
    }
  }

  private void checkExposureSignal(List<Issue> issues, AlgoTop top, List<AlgoAssetclass> buckets,
      Map<Integer, List<AlgoSecurity>> membersByBucket, Map<Integer, List<AlgoStrategy>> strategiesByNode,
      UnaryOperator<Integer> instrument, Locale locale) {
    Map<Integer, List<AlgoSecurity>> controlled = new HashMap<>();
    Map<Integer, Set<Integer>> owners = new HashMap<>();
    Map<Integer, Set<Integer>> classes = new HashMap<>();
    for (var bucket : buckets)
      for (var leaf : membersByBucket.get(bucket.getId())) {
        if (leaf.getSecurity() == null)
          continue;
        int id = instrument.apply(leaf.getSecurity().getId());
        classes.computeIfAbsent(id, _ -> new HashSet<>()).add(bucket.getId());
        for (Integer node : List.of(top.getId(), bucket.getId(), leaf.getId())) {
          for (var strategy : strategiesByNode.getOrDefault(node, List.of())) {
            if (!strategy.isActivatable()
                || strategy.getAlgoStrategyImplementations() != AlgoStrategyImplementationType.AS_EXPOSURE_SIGNAL)
              continue;
            controlled.computeIfAbsent(strategy.getId(), _ -> new ArrayList<>()).add(leaf);
            owners.computeIfAbsent(id, _ -> new HashSet<>()).add(strategy.getId());
          }
        }
      }
    for (var entries : strategiesByNode.values())
      for (var strategy : entries) {
        if (!strategy.isActivatable()
            || strategy.getAlgoStrategyImplementations() != AlgoStrategyImplementationType.AS_EXPOSURE_SIGNAL)
          continue;
        try {
          var config = AlertConfigAdapter.read(strategy,
              grafioschtrader.algo.strategy.model.exposure.ExposureSignalConfig.class);
          ExposureSignalConfigValidator.executable(config);
          if (config.getIdReferenceSecurity() != null) {
            var reference = exposureSecurities.findByIdTenantPrivateIsNullOrIdTenantPrivateAndIdSecuritycurrency(
                config.getIdReferenceSecurity(), top.getIdTenant());
            if (reference == null
                || exposureCalendar.lastSession(reference, LocalDate.now().minusDays(31), LocalDate.now()).isEmpty())
              issues.add(
                  issue("algo.readiness.exposure.reference", strategy.getIdAlgoAssetclassSecurity(), null, true, locale,
                      reference == null ? String.valueOf(config.getIdReferenceSecurity()) : reference.getName(), ""));
          }
        } catch (RuntimeException e) {
          issues.add(issue("algo.readiness.exposure.config", strategy.getIdAlgoAssetclassSecurity(), null, true, locale,
              top.getName(),
              e instanceof grafioschtrader.evalex.AlertExpressionException ae
                  ? messageSource.getMessage(ae.getKey(), ae.getArguments(), ae.getKey(), locale)
                  : e.getMessage() == null ? "" : e.getMessage()));
        }
      }
    Set<Integer> seen = new HashSet<>();
    for (var leaves : controlled.values())
      for (var leaf : leaves) {
        int id = instrument.apply(leaf.getSecurity().getId());
        if (!seen.add(id))
          continue;
        boolean meanReversion = membersByBucket.values().stream().flatMap(List::stream)
            .filter(m -> m.getSecurity() != null && instrument.apply(m.getSecurity().getId()).equals(id))
            .flatMap(m -> strategiesByNode.getOrDefault(m.getId(), List.of()).stream())
            .anyMatch(s -> s.isActivatable() && s
                .getAlgoStrategyImplementations() == AlgoStrategyImplementationType.AS_OBSERVED_SECURITY_MEAN_REVERSION_DIP);
        if (owners.get(id).size() > 1 || meanReversion)
          issues.add(issue("algo.readiness.exposure.overlap", leaf.getId(), FIELD_NAME, true, locale,
              leaf.getSecurity().getName(), ""));
        if (classes.get(id).size() > 1)
          issues
              .add(issue(SECURITY_AMBIGUOUS, leaf.getId(), FIELD_NAME, true, locale, leaf.getSecurity().getName(), ""));
        if (weight(leaf.getPercentage()) == 0)
          issues.add(issue("algo.readiness.exposure.weight", leaf.getId(), FIELD_PERCENTAGE, false, locale,
              leaf.getSecurity().getName(), ""));
        else if (isInert(leaf))
          issues.add(
              issue(EXPOSURE_INERT, leaf.getId(), "upperPercentage", false, locale, leaf.getSecurity().getName(), ""));
      }
  }

  /**
   * A controlled leaf whose lower limit equals its upper limit is moved to the same amount in both regimes, so the
   * signal changes nothing. Reported, not blocking: the user may hold a position constant on purpose while keeping the
   * signal.
   */
  private static boolean isInert(AlgoSecurity leaf) {
    var range = AlgoAllocationRange.signalLeafRange(leaf);
    return range.below() + range.above() <= AlgoAllocationRange.RANGE_EPSILON;
  }

  /** @return the language of the requesting user, or the root locale for background work */
  public static Locale currentLocale() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication != null && authentication.getDetails() instanceof User user && user.getLocaleStr() != null
        && !user.getLocaleStr().isBlank()) {
      return user.createAndGetJavaLocale();
    }
    return Locale.ROOT;
  }

  /**
   * A top level that may invest all of net equity leaves no cash for transaction and custody fees: a replay then fails
   * at the first charge its cash cannot cover, and a real account would be overdrawn. Only reported, because a strategy
   * may deliberately rely on an overdraft facility; the percentage cell is highlighted so the finding is not
   * overlooked.
   */
  private void checkTopCashReserve(List<Issue> issues, AlgoTop top, Locale locale) {
    if (top.getPercentage() != null
        && AlgoAllocationRange.top(top).upper() >= 100 - AlgoAllocationRange.RANGE_EPSILON) {
      issues.add(issue(TOP_FULLY_INVESTED, top.getIdAlgoAssetclassSecurity(), FIELD_PERCENTAGE, false, locale,
          top.getName(), String.valueOf(Math.round(AlgoTop.DEFAULT_PERCENTAGE))));
    }
  }

  /**
   * Explicit allocation limits must keep the order the role of their node requires: a strategic node its target inside
   * the range, an owned node and a leaf an exposure signal controls their target as the ceiling. The role follows from
   * the strategies of the tree, so it can change without the node being saved, which is why this is checked here rather
   * than on save.
   */
  private void checkRanges(List<Issue> issues, AlgoTop top, List<AlgoAssetclass> buckets,
      Map<Integer, List<AlgoSecurity>> membersByBucket, Map<Integer, List<AlgoStrategy>> strategiesByNode,
      Locale locale) {
    addRangeIssue(issues, top, top.getName(), AlgoAllocationRange.Role.STRATEGIC, locale);
    Set<Integer> controlled = AlgoExposureScopeResolver.controlledLeaves(top.getIdAlgoAssetclassSecurity(),
        membersByBucket, strategiesByNode);
    for (AlgoAssetclass bucket : buckets) {
      List<AlgoSecurity> members = membersByBucket.getOrDefault(bucket.getIdAlgoAssetclassSecurity(), List.of());
      boolean owned = carriesEntryStrategy(strategiesByNode, bucket.getIdAlgoAssetclassSecurity())
          || members.stream().anyMatch(m -> carriesEntryStrategy(strategiesByNode, m.getIdAlgoAssetclassSecurity()));
      AlgoAllocationRange.Role role = owned ? AlgoAllocationRange.Role.OWNED : AlgoAllocationRange.Role.STRATEGIC;
      addRangeIssue(issues, bucket, AlgoRebalancingService.label(bucket, locale, messageSource), role, locale);
      for (AlgoSecurity member : members) {
        addRangeIssue(issues, member,
            member.getSecurity() == null ? String.valueOf(member.getIdAlgoAssetclassSecurity())
                : member.getSecurity().getName(),
            controlled.contains(member.getIdAlgoAssetclassSecurity()) ? AlgoAllocationRange.Role.SIGNAL : role, locale);
      }
    }
  }

  private static boolean carriesEntryStrategy(Map<Integer, List<AlgoStrategy>> strategiesByNode, Integer idNode) {
    return strategiesByNode.getOrDefault(idNode, List.of()).stream()
        .anyMatch(s -> AlgoAllocationRange.isEntryStrategy(s.getAlgoStrategyImplementations()));
  }

  private void addRangeIssue(List<Issue> issues, AlgoTopAssetSecurity node, String label, AlgoAllocationRange.Role role,
      Locale locale) {
    String violated = AlgoAllocationRange.violation(node, role);
    if (violated != null) {
      Object[] args = { label, messageSource.getMessage("ALLOCATION_ROLE_" + role.name(), null, role.name(), locale),
          violated };
      issues.add(new Issue(RANGE_ORDER, node.getIdAlgoAssetclassSecurity(),
          node.getLowerPercentage() != null ? "lowerPercentage" : "upperPercentage", args,
          messageSource.getMessage(RANGE_ORDER, args, RANGE_ORDER, locale), true));
    }
  }

  private Issue issue(String code, Integer idNode, String field, boolean blocking, Locale locale, String label,
      String detail) {
    Object[] args = { label, detail };
    return new Issue(code, idNode, field, args, messageSource.getMessage(code, args, code, locale), blocking);
  }

  private static DataViolationException refusal(AlgoTopReadiness readiness) {
    Issue first = readiness.issues().stream().filter(Issue::blocking).findFirst().orElseGet(
        () -> readiness.issues().stream().filter(i -> REBALANCING_MISSING.equals(i.code())).findFirst().orElseThrow());
    return new DataViolationException("id.algo.top", first.code(), first.args());
  }

  private static boolean validWeight(Float weight) {
    return weight != null && Float.isFinite(weight) && weight >= 0 && weight <= 100;
  }

  private static boolean validBand(double band) {
    return Double.isFinite(band) && band >= 0 && band <= 100;
  }

  private static double weight(Float weight) {
    return weight == null ? 0 : weight;
  }
}
