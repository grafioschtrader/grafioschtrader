package grafioschtrader.service;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.Securitysplit;

/**
 * The conversion of an ISIN change, applied exactly once although it can be recorded twice: as ratio of the action and
 * as split of the old security, which providers often publish for the same event.
 * <p>
 * The event split is a split of the old security within {@value #EVENT_SPLIT_DAYS} calendar days of the action date
 * with the ratio of the action, up to the rounding of a provider; an action without a ratio takes any split in this
 * window. The effective ratio is that of the action, otherwise that of the event split, otherwise 1 : 1. Units of the
 * old security are always counted in the share basis of the action date, so an event split dated on or before it has
 * converted them already and the successor is bought 1 : 1. In every other case the effective ratio converts.
 * </p>
 *
 * @param fromFactor       old units of the effective ratio
 * @param toFactor         new units of the effective ratio
 * @param eventSplitDate   date of the event split, null when none is stored
 * @param containedInUnits whether the units on the action date already contain the conversion
 */
public record SecurityActionTerms(int fromFactor, int toFactor, LocalDate eventSplitDate, boolean containedInUnits) {

  /** Calendar days before and after the action date in which a split counts as the event of the ISIN change. */
  public static final int EVENT_SPLIT_DAYS = 5;

  /**
   * Relative difference up to which two ratios count as the same. Providers derive a ratio from rounded prices or
   * units, so 15 : 4 is also published as 500 : 133, which is 0.25 % more.
   */
  private static final double RATIO_TOLERANCE = 0.005;

  /**
   * Determines the conversion of an ISIN change.
   *
   * @param action the ISIN change; its date and ratio are read
   * @param splits the splits of the old security
   * @return the effective ratio and whether the units on the action date already contain it
   */
  public static SecurityActionTerms of(SecurityAction action, List<Securitysplit> splits) {
    Optional<Securitysplit> eventSplit = splits.stream().filter(split -> isEventSplit(action, split))
        .min(Comparator.comparingLong(split -> daysFromAction(action, split)));
    LocalDate eventDate = eventSplit.map(Securitysplit::getSplitDate).orElse(null);
    boolean contained = eventDate != null && !eventDate.isAfter(action.getActionDate());
    if (hasRatio(action)) {
      return new SecurityActionTerms(action.getFromFactor(), action.getToFactor(), eventDate, contained);
    }
    return eventSplit
        .map(split -> new SecurityActionTerms(split.getFromFactor(), split.getToFactor(), eventDate, contained))
        .orElseGet(() -> new SecurityActionTerms(1, 1, null, false));
  }

  /**
   * Whether a split of the old security expresses the event of the ISIN change.
   *
   * @param action the ISIN change
   * @param split  a split of the old security
   * @return true when it lies within the window and matches the ratio of the action, if the action has one
   */
  public static boolean isEventSplit(SecurityAction action, Securitysplit split) {
    return withinWindow(action, split)
        && (!hasRatio(action) || sameRatio(action.getFromFactor(), action.getToFactor(), split));
  }

  /**
   * Whether a split of the successor repeats the event of the ISIN change. The successor usually keeps the ticker of
   * the old security, so its provider reports the event for it as well; its units are bought in the new basis.
   *
   * @param action the ISIN change
   * @param split  a split of the successor
   * @return true when it lies within the window and has the effective ratio
   */
  public boolean isRepeatedBySuccessorSplit(SecurityAction action, Securitysplit split) {
    return withinWindow(action, split) && sameRatio(fromFactor, toFactor, split);
  }

  /**
   * Converts units of the old security into units of the successor.
   *
   * @param units units in the share basis of the action date
   * @return the units of the successor
   */
  public double convertUnits(double units) {
    return containedInUnits ? units : units * toFactor / fromFactor;
  }

  /**
   * Converts the price of one old unit into the price of one successor unit of the same total value.
   *
   * @param price price of one old unit in the share basis of the action date
   * @return the price of one unit of the successor
   */
  public double convertPrice(double price) {
    return containedInUnits ? price : price * fromFactor / toFactor;
  }

  private static boolean hasRatio(SecurityAction action) {
    return action.getFromFactor() != null && action.getToFactor() != null;
  }

  private static boolean sameRatio(int from, int to, Securitysplit split) {
    return sameRatio(from, to, split.getFromFactor(), split.getToFactor());
  }

  /** Compares two ratios without reducing them: a / b equals c / d when a * d equals b * c, up to the tolerance. */
  static boolean sameRatio(int from, int to, int otherFrom, int otherTo) {
    double left = (double) from * otherTo;
    double right = (double) to * otherFrom;
    return Math.abs(left - right) <= RATIO_TOLERANCE * Math.max(left, right);
  }

  private static boolean withinWindow(SecurityAction action, Securitysplit split) {
    return daysFromAction(action, split) <= EVENT_SPLIT_DAYS;
  }

  private static long daysFromAction(SecurityAction action, Securitysplit split) {
    return Math.abs(ChronoUnit.DAYS.between(action.getActionDate(), split.getSplitDate()));
  }
}
