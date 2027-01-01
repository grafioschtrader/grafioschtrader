package grafioschtrader.types;

import java.time.LocalDate;
import java.util.function.UnaryOperator;

/** Period over which the watchlist market map shows the price change. The names are also the keys of their labels. */
public enum WatchlistTreemapPeriod {
  /** The newest trading session, with the change stated by the price source */
  DAY_1(null),
  /** Five trading days, which are one calendar week */
  DAYS_5(today -> today.minusWeeks(1)),
  /** One calendar month */
  MONTH_1(today -> today.minusMonths(1)),
  /** Three calendar months */
  MONTHS_3(today -> today.minusMonths(3)),
  /** Six calendar months */
  MONTHS_6(today -> today.minusMonths(6)),
  /** One calendar year */
  YEAR_1(today -> today.minusYears(1));

  private final UnaryOperator<LocalDate> start;

  WatchlistTreemapPeriod(UnaryOperator<LocalDate> start) {
    this.start = start;
  }

  /** @return true when the change is calculated from a closing price at the start of the period */
  public boolean hasStartPrice() {
    return start != null;
  }

  /**
   * Returns the day whose close, or the newest one before it, is the start price.
   *
   * @param today the calendar day of the client
   * @return the first day of the period, null when the period has no start price
   */
  public LocalDate startDate(LocalDate today) {
    return start == null ? null : start.apply(today);
  }
}
