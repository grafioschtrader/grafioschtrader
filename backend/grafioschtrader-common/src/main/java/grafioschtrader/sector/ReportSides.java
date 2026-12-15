package grafioschtrader.sector;

import grafioschtrader.types.ReportRowType;

/**
 * Splits the signed leaves of an allocation into the two sides that the treemap and sunburst draw one at a time. A leaf
 * is already the net sum of its long and short contributions; a positive leaf belongs to the positive side, a negative
 * one to the negative side, and a leaf of 0 to neither. The leverage residual reconciles account value and exposure and
 * is no exposure itself, so it is kept apart and named in a note instead of being drawn as a tile.
 *
 * <p>
 * The three sums always add up to the signed total of the leaves that were added.
 * </p>
 */
public final class ReportSides {
  private double positive;
  private double negative;
  private double leverageResidual;

  /**
   * Adds one leaf.
   *
   * @param rowType kind of the leaf; {@link ReportRowType#LEVERAGE_RESIDUAL} goes to the residual
   * @param amount  signed net amount of the leaf in the reporting currency
   */
  public void add(ReportRowType rowType, double amount) {
    if (rowType == ReportRowType.LEVERAGE_RESIDUAL) {
      leverageResidual += amount;
    } else if (amount > 0) {
      positive += amount;
    } else if (amount < 0) {
      negative += amount;
    }
  }

  /**
   * Adds the sides of a part, such as one asset class, to this total.
   *
   * @param part sides of the part
   */
  public void add(ReportSides part) {
    positive += part.positive;
    negative += part.negative;
    leverageResidual += part.leverageResidual;
  }

  /** Sum of the positive leaves without the leverage residual, never negative. */
  public double positive() {
    return positive;
  }

  /** Sum of the negative leaves without the leverage residual, never positive. */
  public double negative() {
    return negative;
  }

  /** Signed sum of the leverage residual rows. */
  public double leverageResidual() {
    return leverageResidual;
  }
}
