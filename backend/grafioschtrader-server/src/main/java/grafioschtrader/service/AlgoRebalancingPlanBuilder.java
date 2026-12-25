package grafioschtrader.service;

import static grafioschtrader.service.AlgoRebalancingService.REASON_ABOVE_TARGET;
import static grafioschtrader.service.AlgoRebalancingService.REASON_BELOW_LOWER_LIMIT;
import static grafioschtrader.service.AlgoRebalancingService.REASON_BELOW_TARGET;
import static grafioschtrader.service.AlgoRebalancingService.REASON_EXPOSURE_BREACH;
import static grafioschtrader.service.AlgoRebalancingService.REASON_EXPOSURE_INVESTED;
import static grafioschtrader.service.AlgoRebalancingService.REASON_EXPOSURE_REDUCED;
import static grafioschtrader.service.AlgoRebalancingService.REASON_FUNDING_SOURCE;
import static grafioschtrader.service.AlgoRebalancingService.REASON_NON_POSITIVE_EQUITY;
import static grafioschtrader.service.AlgoRebalancingService.REASON_NO_PRICE;
import static grafioschtrader.service.AlgoRebalancingService.REASON_TACTICAL_CEILING;
import static grafioschtrader.service.AlgoRebalancingService.REASON_WITHIN_TOLERANCE;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.BeanUtils;

import grafioschtrader.algo.RebalancingPlan;
import grafioschtrader.algo.strategy.model.StrategyHelper;
import grafioschtrader.algo.strategy.model.exposure.ExposureRegime;
import grafioschtrader.algo.strategy.model.rebalacing.RebalancingTop;
import grafioschtrader.common.DataBusinessHelper;
import grafioschtrader.entities.AlgoAssetclass;
import grafioschtrader.entities.AlgoSecurity;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.Security;
import grafioschtrader.service.AlgoHistoricalValuationService.Position;
import grafioschtrader.service.AlgoHistoricalValuationService.Snapshot;
import grafioschtrader.types.AlgoRecommendationAction;

/**
 * Pure, stateless allocation arithmetic that turns a loaded hierarchy and a closing valuation snapshot into a
 * {@link RebalancingPlan}.
 *
 * <p>
 * Two things are easy to get wrong here and are therefore stated once. The hierarchy stores <em>parent-relative</em>
 * weights, so a bucket at 50% of a 48.2% ceiling is 24.1% of equity and not 50% of anything the report shows; every
 * percentage this builder produces has already been resolved against total net equity. And the quantity being allocated
 * is gross exposure, not net position value: a short position and a margin position contribute their notional to the
 * budget while contributing only their unrealised result to equity.
 * </p>
 */
public final class AlgoRebalancingPlanBuilder {

  /** Percentage points below which a deviation is treated as rounding rather than as drift. */
  static final double WEIGHT_EPSILON = 0.01;

  private AlgoRebalancingPlanBuilder() {
  }

  /** How the security lines of a plan are sized. */
  enum Construction {
    /** Periodic rebalancing: class tolerance, selection cap and security bands of the allocator. */
    CHECKPOINT,
    /** First attempt of the initial purchase: every instrument to its exact target. */
    INITIAL_EXACT,
    /** Follow-up attempt of the initial purchase: only instruments not held yet or outside their security band. */
    INITIAL_BANDED
  }

  /**
   * One bucket of the hierarchy as loaded from persistence before any exposure scaling is applied.
   *
   * @param bucket             the asset class node
   * @param rawMembers         members retaining their configured limits, used by live exposure signal evaluation
   * @param rebalancingMembers members with exposure-signal limits stripped so the allocator derives ordinary bands
   * @param owned              the class is owned by an entry strategy
   * @param label              resolved display label of the bucket
   */
  record LoadedBucket(AlgoAssetclass bucket, List<AlgoSecurity> rawMembers, List<AlgoSecurity> rebalancingMembers,
      boolean owned, String label) {
  }

  /**
   * One bucket of the hierarchy with its members and its resolved target and actual exposure.
   *
   * @param tactical         the class is owned by an entry strategy
   * @param targetPercentage effective class target in percent of net equity
   * @param range            class range in percent of the investment budget; of it only the widths below and above the
   *                         target and the explicit flags are read. Null derives it from the rebalancing configuration.
   * @param label            resolved display label of the bucket
   */
  record BucketInput(AlgoAssetclass bucket, List<AlgoSecurity> members, boolean tactical, double targetPercentage,
      double actual, AlgoAllocationRange.Range range, String label) {

    BucketInput(AlgoAssetclass bucket, List<AlgoSecurity> members, boolean tactical, double targetPercentage,
        double actual) {
      this(bucket, members, tactical, targetPercentage, actual, null, bucket.getName());
    }

    BucketInput(AlgoAssetclass bucket, List<AlgoSecurity> members, boolean tactical, double targetPercentage,
        double actual, AlgoAllocationRange.Range range) {
      this(bucket, members, tactical, targetPercentage, actual, range, bucket.getName());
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

  record ScaledMembers(List<AlgoSecurity> members, double fraction) {
  }

  private record ClassMembers(Map<Integer, AlgoSecurity> byId, List<AlgoClassRebalancingAllocator.Candidate> candidates,
      Map<Integer, AlgoAllocationRange.Range> ranges) {
  }

  static RebalancingPlan build(Integer idTenant, AlgoTop algoTop, AlgoStrategy strategy, RebalancingTop config,
      List<LoadedBucket> loadedBuckets, Snapshot snapshot, LocalDate valuationDate, LocalDate lastCheckpoint,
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
    requireWeightsComplete(loadedBuckets.stream().map(b -> b.bucket().getPercentage()).toList(), algoTop.getName());
    List<RebalancingPlan.Line> signalLines = new ArrayList<>();
    if (!scales.live().isEmpty()) {
      scales = liveSignals(loadedBuckets, topPercentage, equity, breach, exposure, signed, unitValue, valuationDate,
          scales, signalLines);
    }

    List<RebalancingPlan.Line> lines = new ArrayList<>();
    List<RebalancingPlan.ClassAdjustment> adjustments = new ArrayList<>();
    lines.add(topLine(algoTop, topPercentage, topRange, equity, gross, breach, belowLower));
    double cash = equity - snapshot.positions().stream().mapToDouble(p -> p.closingValue() * fx(snapshot, p)).sum();
    List<RebalancingPlan.Line> frozenLines = new ArrayList<>();
    List<BucketInput> inputs = bucketInputs(loadedBuckets, topPercentage, config, exposure, scales, frozenLines,
        equity);
    Map<Integer, Double> funding = initial || breach ? Map.of()
        : fundingSales(inputs, equity, budget, config, committed, cash, belowLower);
    double unusedTactical = 0;
    for (BucketInput input : inputs) {
      AlgoAssetclass bucket = input.bucket();
      boolean owned = input.tactical();
      boolean bucketShort = classExposure(input.members(), signed) < 0;
      lines.add(line(StrategyHelper.ASSET_CLASS_LEVEL_LETTER, bucket.getIdAlgoAssetclassSecurity(),
          algoTop.getIdAlgoAssetclassSecurity(), null, input.label(), owned, input.targetPercentage(), input.actual(),
          equity, input.range(config).onBase(topPercentage), breach, bucketShort, null));
      if (owned) {
        unusedTactical += Math.max(0, equity * input.targetPercentage() / 100.0 - input.actual());
      }
      if (initial) {
        lines.addAll(securityLines(input, config, topPercentage, equity, construction == Construction.INITIAL_BANDED,
            breach, exposure, signed, unitValue, valuationDate));
      } else {
        allocateClass(algoTop, input, config, equity, budget, breach, committed.contains(bucket.getId()), belowLower,
            funding.getOrDefault(bucket.getId(), 0.0), bucketShort, exposure, signed, unitValue, valuationDate, market,
            lines, adjustments);
      }
    }
    lines.addAll(frozenLines);
    lines.addAll(signalLines);
    boolean driftDue = lines.stream().anyMatch(line -> line.actionable() && !line.signal());
    LocalDate nextCheckpoint = lastCheckpoint == null ? null
        : lastCheckpoint.plusDays(AlgoRebalancingService.checkpointInterval(config));
    boolean periodicDue = nextCheckpoint == null || !valuationDate.isBefore(nextCheckpoint);
    return new RebalancingPlan(idTenant, algoTop.getIdAlgoAssetclassSecurity(), strategy.getIdAlgoRuleStrategy(),
        algoTop.getName(), valuationDate, snapshot.currency(), equity, cash, gross, budget, unusedTactical,
        topPercentage, tolerance, breach, periodicDue, driftDue, lines, adjustments, lastCheckpoint, nextCheckpoint,
        belowLower, 100.0 - topPercentage, 100.0 - topRange.upper(), 100.0 - topRange.lower());
  }

  private static List<BucketInput> bucketInputs(List<LoadedBucket> loadedBuckets, double topPercentage,
      RebalancingTop config, Map<Integer, Double> exposure, ExposureScales scales,
      List<RebalancingPlan.Line> frozenLines, double equity) {
    List<BucketInput> inputs = new ArrayList<>(loadedBuckets.size());
    for (LoadedBucket loaded : loadedBuckets) {
      AlgoAssetclass bucket = loaded.bucket();
      List<AlgoSecurity> members = loaded.rebalancingMembers();
      requireWeightsComplete(members.stream().map(AlgoSecurity::getPercentage).toList(), loaded.label());
      boolean owned = loaded.owned();
      double bucketWeight = requiredWeight(bucket.getPercentage(), loaded.label());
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
          classExposure(scaled.members(), exposure), AlgoAllocationRange.classRange(bucket,
              bucketWeight * scaled.fraction(), scaled.fraction(), owned, config.getThresholdPercentage()),
          loaded.label()));
    }
    return inputs;
  }

  /**
   * Turns the regimes portfolio monitoring decided into the plan. A controlled leaf in regime UNKNOWN is frozen. A leaf
   * away from the limit of its regime by more than {@code 1e-8} of equity leaves its class and gets a line of its own
   * with the full gap to that limit, so the user sees the quantity the signal asks for. A leaf at its limit takes part
   * in its class with the effective weight the limit leaves it, as in the replay after a fill.
   */
  private static ExposureScales liveSignals(List<LoadedBucket> loadedBuckets, double topPercentage, double equity,
      boolean breach, Map<Integer, Double> exposure, Map<Integer, Double> signed, UnitValues unitValue,
      LocalDate valuationDate, ExposureScales scales, List<RebalancingPlan.Line> signalLines) {
    Map<Integer, Double> scale = new HashMap<>(scales.scale());
    Set<Integer> frozen = new HashSet<>(scales.frozen());
    Set<Integer> excluded = new HashSet<>(scales.excluded());
    double margin = Math.abs(equity) * 1e-8;
    for (LoadedBucket loaded : loadedBuckets) {
      AlgoAssetclass bucket = loaded.bucket();
      double classPercentage = topPercentage * (bucket.getPercentage() == null ? 0 : bucket.getPercentage()) / 100;
      for (AlgoSecurity member : loaded.rawMembers()) {
        Security security = member.getSecurity();
        ExposureRegime regime = security == null ? null : scales.live().get(security.getId());
        if (regime == null) {
          continue;
        }
        if (regime == ExposureRegime.UNKNOWN) {
          frozen.add(security.getId());
          continue;
        }
        var range = AlgoAllocationRange.signalLeafRange(member);
        double limit = regime == ExposureRegime.INVESTED ? range.upper() : range.lower();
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
  private static RebalancingPlan.Line signalLine(AlgoAssetclass bucket, AlgoSecurity member, ExposureRegime regime,
      double limitAmount, double actual, double equity, double lowerPercentage, double upperPercentage, boolean breach,
      boolean shortPosition, Double unitValue) {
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
    String reason = regime == ExposureRegime.INVESTED ? REASON_EXPOSURE_INVESTED : REASON_EXPOSURE_REDUCED;
    return new RebalancingPlan.Line(StrategyHelper.SECURITY_LEVEL_LETTER, member.getId(), bucket.getId(),
        security.getId(), security.getName(), false, targetPercentage, actualPercentage,
        actualPercentage - targetPercentage, limitAmount, actual,
        reducing != shortPosition ? AlgoRecommendationAction.REBALANCE_SELL : AlgoRecommendationAction.REBALANCE_BUY,
        amount, units, units == null ? REASON_NO_PRICE : reason).withRange(lowerPercentage, upperPercentage, (byte) 0)
            .asSignal();
  }

  /** Detached weights preserve the raw hierarchy while leaving every uninvested share in cash. */
  static ScaledMembers scaleMembers(List<AlgoSecurity> members, ExposureScales scales) {
    if (members.stream().noneMatch(m -> m.getSecurity() != null
        && (scales.scale().containsKey(m.getSecurity().getId()) || scales.removes(m.getSecurity().getId())))) {
      return new ScaledMembers(members, 1);
    }
    List<AlgoSecurity> active = members.stream()
        .filter(m -> m.getSecurity() == null || !scales.removes(m.getSecurity().getId())).toList();
    double total = active.stream().mapToDouble(m -> m.getPercentage()
        * (m.getSecurity() == null ? 1 : scales.scale().getOrDefault(m.getSecurity().getId(), 1.0))).sum();
    double raw = active.stream().mapToDouble(AlgoSecurity::getPercentage).sum();
    List<AlgoSecurity> result = new ArrayList<>();
    for (AlgoSecurity member : active) {
      AlgoSecurity copy = new AlgoSecurity();
      BeanUtils.copyProperties(member, copy);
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
   * @param input      the class
   * @param equity     net equity of the portfolio
   * @param budget     investment budget the class range is measured against
   * @param config     the rebalancing configuration
   * @param committed  an earlier checkpoint decided the class, so it counts as triggered in either direction
   * @param belowLower the AlgoTop is below its explicit lower limit, so a strategic class below its target counts as
   *                   triggered
   * @return the signed requested adjustment, positive to increase exposure, or null
   */
  static Double classRequest(BucketInput input, double equity, double budget, RebalancingTop config, boolean committed,
      boolean belowLower) {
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
   * @param belowLower the AlgoTop is below its explicit lower limit, so every strategic class below its target counts
   *                   as triggered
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
  private static void allocateClass(AlgoTop top, BucketInput input, RebalancingTop config, double equity, double budget,
      boolean breach, boolean committed, boolean belowLower, double funding, boolean shortClass,
      Map<Integer, Double> exposure, Map<Integer, Double> signed, UnitValues unitValues, LocalDate date,
      AlgoHistoricalValuationService.ClosingPrices market, List<RebalancingPlan.Line> lines,
      List<RebalancingPlan.ClassAdjustment> adjustments) {
    AlgoAssetclass bucket = input.bucket();
    boolean owned = input.tactical();
    requireWeightsComplete(input.members().stream().map(AlgoSecurity::getPercentage).toList(), input.label());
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

  /**
   * Multiple account assignments of an instrument share one exposure, target weight, range and selection slot. Their
   * weights are summed; a limit set explicitly on one of the rows makes that side the sum of the resolved limits of all
   * rows, clamped to 0..100, while a side no row sets is derived from the summed weight.
   */
  private static ClassMembers classMembers(List<AlgoSecurity> members, boolean owned, double band,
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
          && (security.getActiveToDate() == null || !date.isAfter(security.getActiveToDate()))
          && !market.hasEnded(id, date);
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
  private static void replaceClassLine(List<RebalancingPlan.Line> lines, double drift, double change,
      String limitReason, boolean shortClass, byte rangeSide) {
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
  private static RebalancingPlan.Line selectedLine(AlgoAssetclass bucket, AlgoSecurity member, double classPercentage,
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
    byte side = classTarget > 0
        ? rangeSide(parentDeviation,
            new AlgoAllocationRange.Range(candidate.weight(), candidate.weight() - lowerShare,
                upperShare - candidate.weight(), range.lowerExplicit(), range.upperExplicit()),
            owned)
        : 0;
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
  private static List<RebalancingPlan.Line> securityLines(BucketInput input, RebalancingTop config,
      double topPercentage, double equity, boolean banded, boolean breach, Map<Integer, Double> exposure,
      Map<Integer, Double> signed, UnitValues unitValue, LocalDate valuationDate) {
    AlgoAssetclass bucket = input.bucket();
    double bucketTargetPercentage = input.targetPercentage();
    double band = securityBand(bucket, config);
    requireWeightsComplete(input.members().stream().map(AlgoSecurity::getPercentage).toList(), input.label());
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

  private static RebalancingPlan.Line topLine(AlgoTop algoTop, double topPercentage, AlgoAllocationRange.Range range,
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
  private static RebalancingPlan.Line line(String levelType, Integer idNode, Integer idParent,
      Integer idSecuritycurrency, String label, boolean owned, double targetPercentage, double actual, double equity,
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

  static double fx(Snapshot snapshot, Position position) {
    return snapshot.fx().getOrDefault(position.security().getCurrency(), 0.0);
  }

  /**
   * Signed position value per instrument in tenant currency. Only its sign is used, to tell a long position from a
   * short one: the size of the difference comes from the gross exposure, the direction of the trade from here.
   */
  static Map<Integer, Double> signedValueBySecurity(Snapshot snapshot) {
    Map<Integer, Double> signed = new HashMap<>();
    for (Position position : snapshot.positions()) {
      signed.merge(position.security().getIdSecuritycurrency(), position.closingValue() * fx(snapshot, position),
          Double::sum);
    }
    return signed;
  }

  /** Gross exposure per instrument in tenant currency: the quantity the budget of 2.1 constrains. */
  static Map<Integer, Double> exposureBySecurity(Snapshot snapshot) {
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
  static Map<Integer, Double> unitValueBySecurity(Snapshot snapshot) {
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
   * held yet - the ordinary case of a target that has to be bought for the first time - is priced with its traded
   * close, which is the correct per-unit cost of acquiring it. Anything else, including an instrument whose currency
   * the tenant does not hold and therefore has no rate for, yields no units rather than an invented quantity.
   * </p>
   */
  static final class UnitValues {
    private final Snapshot snapshot;
    private final Map<Integer, Double> held;
    private final AlgoHistoricalValuationService.ClosingPrices market;

    UnitValues(Snapshot snapshot, Map<Integer, Double> held, AlgoHistoricalValuationService.ClosingPrices market) {
      this.market = market;
      this.snapshot = snapshot;
      this.held = held;
    }

    Double of(Security security, LocalDate valuationDate) {
      Double fromPosition = held.get(security.getIdSecuritycurrency());
      if (fromPosition != null) {
        return fromPosition;
      }
      if (security.isMarginInstrument()) {
        return null;
      }
      Double rate = snapshot.fx().get(security.getCurrency());
      Double close = rate == null ? null : market.tradedClose(security.getIdSecuritycurrency(), valuationDate);
      return close == null || close <= 0 ? null : close * rate;
    }
  }

  private static double actualOf(AlgoSecurity member, Map<Integer, Double> exposure) {
    Security security = member.getSecurity();
    return security == null ? 0 : exposure.getOrDefault(security.getIdSecuritycurrency(), 0.0);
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
}
