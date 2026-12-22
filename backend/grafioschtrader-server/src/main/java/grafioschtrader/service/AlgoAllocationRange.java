package grafioschtrader.service;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.algo.strategy.model.AlgoStrategyImplementationType;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.AlgoTopAssetSecurity;

/**
 * Resolves the allocation range of a strategy hierarchy node: the optional lower and upper limit stored on the node,
 * and for a side left empty the limit derived from the rebalancing configuration and the role of the node.
 *
 * <p>
 * Every consumer goes through this class, so the rebalancing, its breach alarms, the Mean Reversion capacity, the
 * readiness check and the tree display cannot disagree about a range. Values are parent-relative percent, exactly like
 * {@code percentage}: the AlgoTop in percent of net equity, a class in percent of the investment budget, a leaf in
 * percent of its class target amount.
 * </p>
 *
 * <p>
 * A range is kept as target plus the width below and above it rather than as two absolute limits. A derived band is
 * then the configured width itself, so a comparison against it is the same floating point expression the rebalancing
 * used before ranges existed; computing {@code target + width} and subtracting the target again would move the boundary
 * by a rounding step.
 * </p>
 */
public final class AlgoAllocationRange {

  /**
   * Tolerance for comparing a stored limit with the {@code FLOAT} target column, in percentage points. A float carries
   * about seven significant digits, so a limit typed equal to the target may differ from it by this much.
   */
  public static final double RANGE_EPSILON = 1e-4;

  private AlgoAllocationRange() {
  }

  /** Which rule derives the empty side of a range and which order the explicit limits must keep. */
  public enum Role {
    /** The rebalancing decides the position: the target lies inside the range. */
    STRATEGIC,
    /** An entry strategy opens the position: the target is the ceiling of the range. */
    OWNED,
    /** An exposure signal moves the leaf between its limits: the target is the ceiling of the range. */
    SIGNAL
  }

  /**
   * An effective range.
   *
   * @param target        target in parent-relative percent
   * @param below         distance from the target down to the lower limit
   * @param above         distance from the target up to the upper limit
   * @param lowerExplicit the lower limit is stored on the node
   * @param upperExplicit the upper limit is stored on the node
   */
  public record Range(double target, double below, double above, boolean lowerExplicit, boolean upperExplicit) {

    public double lower() {
      return target - below;
    }

    public double upper() {
      return target + above;
    }

    public boolean anyExplicit() {
      return lowerExplicit || upperExplicit;
    }

    /**
     * The same range measured on a wider base, for example a class range in percent of the investment budget turned
     * into a share of net equity. Each value is computed as {@code value * percentage / 100}, the expression the
     * rebalancing used for its tolerances before ranges existed, so a derived band converts to the identical double.
     *
     * @param percentage the size of the current base in percent of the new one
     * @return the converted range
     */
    public Range onBase(double percentage) {
      return new Range(target * percentage / 100, below * percentage / 100, above * percentage / 100, lowerExplicit,
          upperExplicit);
    }
  }

  /**
   * Whether a strategy decides itself when the positions of its node are opened. Such a strategy makes its class owned:
   * the rebalancing must not fill the class, or the two would fight over the same budget. The rebalancing, the exposure
   * signal and the alert types never open a position on their own initiative.
   *
   * @param type the implementation of the strategy
   * @return true for an entry strategy
   */
  public static boolean isEntryStrategy(AlgoStrategyImplementationType type) {
    return type != AlgoStrategyImplementationType.AS_HOLDING_TOP_REBALANCING
        && type != AlgoStrategyImplementationType.AS_EXPOSURE_SIGNAL
        && !AlgoAlertEvaluationCoordinator.isAlertType(type);
  }

  /**
   * Range of the AlgoTop: derived from 0 up to its ceiling. Its lower limit is never derived above 0, because an
   * under-invested portfolio is not a breach unless the user asks for a minimum investment.
   *
   * @param top the AlgoTop, or a detached copy carrying the replay allocation
   * @return the range in percent of net equity
   */
  public static Range top(AlgoTopAssetSecurity top) {
    double target = weight(top.getPercentage());
    return of(target, top.getLowerPercentage(), top.getUpperPercentage(), 1, target, 0);
  }

  /**
   * Range of a class.
   *
   * @param node           the class node, whose explicit limits are read
   * @param target         effective target of the class in percent of the investment budget; differs from the stored
   *                       percentage when an exposure signal holds part of the class in cash
   * @param explicitFactor factor applied to the stored limits, the same one that scaled the target
   * @param owned          the class carries an entry strategy
   * @param threshold      class tolerance of the rebalancing configuration in points of the investment budget
   * @return the range in percent of the investment budget
   */
  public static Range classRange(AlgoTopAssetSecurity node, double target, double explicitFactor, boolean owned,
      double threshold) {
    return owned ? of(target, node.getLowerPercentage(), node.getUpperPercentage(), explicitFactor, target, 0)
        : of(target, node.getLowerPercentage(), node.getUpperPercentage(), explicitFactor, threshold, threshold);
  }

  /**
   * Range of a leaf an exposure signal controls: derived from 0 up to its weight, like an owned leaf. The signal moves
   * the leaf to the upper limit when invested and to the lower limit when reduced, so the default range invests the
   * whole strategic weight and sells everything. The weight is the ceiling: a signal can withhold strategic exposure,
   * never add to it.
   *
   * @param node the leaf, whose explicit limits are read
   * @return the range in percent of the class target amount
   */
  public static Range signalLeafRange(AlgoTopAssetSecurity node) {
    double target = weight(node.getPercentage());
    return of(target, node.getLowerPercentage(), node.getUpperPercentage(), 1, target, 0);
  }

  /**
   * Whether a strategy is an exposure signal that takes part in an evaluation. A draft (not activatable) controls
   * nothing, so its leaves keep the role of their class.
   *
   * @param strategy the strategy
   * @return true for an activatable exposure signal
   */
  public static boolean isActiveExposureSignal(AlgoStrategy strategy) {
    return strategy.isActivatable()
        && strategy.getAlgoStrategyImplementations() == AlgoStrategyImplementationType.AS_EXPOSURE_SIGNAL;
  }

  /**
   * Range of a leaf. The derived band is not clamped here: a breach is measured against the plain band, and the
   * allocator applies its own capacity rules on top (never more than the whole class, nothing for a leaf weighted 0).
   *
   * @param node           the leaf, whose explicit limits are read
   * @param weight         effective weight of the leaf in percent of its class target amount
   * @param explicitFactor factor applied to the stored limits, the same one that rescaled the weight
   * @param ownedClass     the class of the leaf is owned
   * @param band           security band of the class in points of the class target
   * @return the range in percent of the class target amount
   */
  public static Range leafRange(AlgoTopAssetSecurity node, double weight, double explicitFactor, boolean ownedClass,
      double band) {
    return leafRange(weight, node.getLowerPercentage() == null ? null : node.getLowerPercentage() * explicitFactor,
        node.getUpperPercentage() == null ? null : node.getUpperPercentage() * explicitFactor, ownedClass, band);
  }

  /**
   * Range of a leaf from its weight and the limits that apply to it, for an instrument assigned more than once whose
   * rows were merged.
   *
   * @param weight     weight in percent of the class target amount
   * @param lower      explicit lower limit, or null to derive it
   * @param upper      explicit upper limit, or null to derive it
   * @param ownedClass the class of the leaf is owned
   * @param band       security band of the class in points of the class target
   * @return the range in percent of the class target amount
   */
  public static Range leafRange(double weight, Double lower, Double upper, boolean ownedClass, double band) {
    return ownedClass ? of(weight, lower, upper, 1, weight, 0) : of(weight, lower, upper, 1, band, band);
  }

  private static Range of(double target, Double lower, Double upper, double explicitFactor, double derivedBelow,
      double derivedAbove) {
    boolean lowerExplicit = lower != null;
    boolean upperExplicit = upper != null;
    return new Range(target, lowerExplicit ? target - lower * explicitFactor : derivedBelow,
        upperExplicit ? upper * explicitFactor - target : derivedAbove, lowerExplicit, upperExplicit);
  }

  /**
   * Checks the explicit limits of a node against the order its role requires. A strategic node keeps its target inside
   * the range; an owned or signal-controlled node uses the target as the ceiling of the range.
   *
   * @param node the node
   * @param role its role
   * @return the violated relation as a readable formula, or null when the limits are in order or none is set
   */
  public static String violation(AlgoTopAssetSecurity node, Role role) {
    Double lower = node.getLowerPercentage();
    Double upper = node.getUpperPercentage();
    if (lower == null && upper == null) {
      return null;
    }
    double target = weight(node.getPercentage());
    if (lower != null && upper != null && lower > upper + RANGE_EPSILON) {
      return "lower ≤ upper";
    }
    if (role == Role.STRATEGIC) {
      if (lower != null && lower > target + RANGE_EPSILON || upper != null && upper < target - RANGE_EPSILON) {
        return "lower ≤ percentage ≤ upper";
      }
    } else if (lower != null && lower > target + RANGE_EPSILON || upper != null && upper > target + RANGE_EPSILON) {
      return "lower ≤ upper ≤ percentage";
    }
    return null;
  }

  /**
   * Exposure caps of a Mean Reversion position, in tenant currency: what the AlgoTop, the bucket and the member may
   * hold at most. A Mean Reversion bucket is owned, so with derived limits each cap is the target amount of its node.
   *
   * @param top    gross exposure the AlgoTop may reach: {@code equity × top.upper / 100}
   * @param bucket exposure the bucket may reach: {@code budget × bucket.upper / 100}
   * @param member exposure the member may reach: {@code classTargetAmount × member.upper / 100}
   */
  public record Caps(double top, double bucket, double member) {
  }

  /**
   * The caps decision and fill of a Mean Reversion strategy both check, on the bases the rebalancing uses: the
   * investment budget is {@code equity × top.target / 100}, the class target amount
   * {@code budget × bucket.target / 100}.
   *
   * @param equity net equity in tenant currency
   * @param top    the AlgoTop, or its detached replay copy
   * @param bucket the class of the member
   * @param member the AlgoSecurity of the instrument
   * @return the three caps
   */
  public static Caps meanReversionCaps(double equity, AlgoTopAssetSecurity top, AlgoTopAssetSecurity bucket,
      AlgoTopAssetSecurity member) {
    double budget = AlgoExposureBudget.amount(equity, top.getPercentage());
    double classTargetAmount = AlgoExposureBudget.amount(budget, bucket.getPercentage());
    Range bucketRange = classRange(bucket, weight(bucket.getPercentage()), 1, true, 0);
    Range memberRange = leafRange(member, weight(member.getPercentage()), 1, true, 0);
    return new Caps(AlgoExposureBudget.amount(equity, top(top).upper()),
        AlgoExposureBudget.amount(budget, bucketRange.upper()),
        AlgoExposureBudget.amount(classTargetAmount, memberRange.upper()));
  }

  /**
   * Save validation of the limits, the part that holds whatever role the node has: each limit finite within 0..100, the
   * lower one not above the upper one, and no limit on a node without a target. The order against the target depends on
   * the role, which changes when a strategy is added or removed, so that is a readiness rule instead.
   *
   * @param node the node to be saved
   * @throws DataViolationException on lower.percentage or upper.percentage with algo.range.order
   */
  public static void validateLimits(AlgoTopAssetSecurity node) {
    Double lower = node.getLowerPercentage();
    Double upper = node.getUpperPercentage();
    if (lower != null && (node.getPercentage() == null || !Double.isFinite(lower) || lower < 0 || lower > 100)) {
      throw new DataViolationException("lower.percentage", "algo.range.order", null);
    }
    if (upper != null && (node.getPercentage() == null || !Double.isFinite(upper) || upper < 0 || upper > 100)) {
      throw new DataViolationException("upper.percentage", "algo.range.order", null);
    }
    if (lower != null && upper != null && lower > upper + RANGE_EPSILON) {
      throw new DataViolationException("lower.percentage", "algo.range.order", null);
    }
  }

  /**
   * Rescales the stored limits of a node by the factor its percentage was rescaled with, clamped to 0..100. Used when
   * sibling weights are normalised to 100 %, so a limit keeps its position relative to the target.
   *
   * @param node   the node whose limits are rescaled in place
   * @param factor the factor its percentage was multiplied with
   */
  public static void rescaleLimits(AlgoTopAssetSecurity node, double factor) {
    if (node.getLowerPercentage() != null) {
      node.setLowerPercentage(clamp(node.getLowerPercentage() * factor));
    }
    if (node.getUpperPercentage() != null) {
      node.setUpperPercentage(clamp(node.getUpperPercentage() * factor));
    }
  }

  public static double clamp(double value) {
    return Math.max(0, Math.min(100, value));
  }

  private static double weight(Float percentage) {
    return percentage == null ? 0 : percentage;
  }
}
