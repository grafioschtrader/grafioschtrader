package grafioschtrader.evalex;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.*;

import grafioschtrader.dto.IDateCloseHighLow;

/**
 * Observation unit of an indicator period, written as optional second argument: {@code SMA(200)} counts trading days,
 * {@code SMA(40, "W")} weekly and {@code SMA(10, "M")} monthly closes. Weeks and months are calendar periods built from
 * the daily rows; the last period may still be running and then ends with the latest close.
 */
public enum IndicatorUnit {
  D(1, 252), W(7, 52), M(31, 12);

  /** Upper bound of daily rows one unit can hold; 7-day markets such as crypto fill every calendar day. */
  private final int maxRows;
  private final int periodsPerYear;

  IndicatorUnit(int maxRows, int periodsPerYear) {
    this.maxRows = maxRows;
    this.periodsPerYear = periodsPerYear;
  }

  /** Annualization factor of the volatility. */
  public int periodsPerYear() {
    return periodsPerYear;
  }

  /** Observations of this unit that a window of daily rows guarantees, whatever the trading calendar. */
  public int capacity(int dailyRows) {
    return dailyRows / maxRows;
  }

  /** The unit written in an expression, case insensitive; null when the text names no unit. */
  public static IndicatorUnit of(String text) {
    for (var unit : values())
      if (unit.name().equalsIgnoreCase(text == null ? "" : text.trim()))
        return unit;
    return null;
  }

  private LocalDate periodStart(LocalDate date) {
    return switch (this) {
    case D -> date;
    case W -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    case M -> date.withDayOfMonth(1);
    };
  }

  /**
   * One row per calendar period: its last close and the highest high and lowest low of the period, dated by the start
   * of the period so that instrument and benchmark align even when their final sessions differ. A period whose high or
   * low is missing on any day carries none, so ATR reports missing data instead of a partial range.
   */
  public List<IDateCloseHighLow> resample(List<? extends IDateCloseHighLow> daily) {
    if (this == D)
      return Collections.unmodifiableList(daily);
    List<IDateCloseHighLow> rows = new ArrayList<>();
    LocalDate period = null;
    Integer id = null;
    double close = 0;
    Double high = null, low = null;
    boolean range = true;
    for (var row : daily) {
      LocalDate start = periodStart(row.getDate());
      if (!start.equals(period)) {
        if (period != null)
          rows.add(new Period(id, period, close, range ? high : null, range ? low : null));
        period = start;
        high = low = null;
        range = true;
      }
      id = row.getIdSecuritycurrency();
      close = row.getClose();
      range &= row.getHigh() != null && row.getLow() != null;
      if (range) {
        high = high == null ? row.getHigh() : Math.max(high, row.getHigh());
        low = low == null ? row.getLow() : Math.min(low, row.getLow());
      }
    }
    if (period != null)
      rows.add(new Period(id, period, close, range ? high : null, range ? low : null));
    return Collections.unmodifiableList(rows);
  }

  private record Period(Integer getIdSecuritycurrency, LocalDate getDate, double getClose, Double getHigh,
      Double getLow) implements IDateCloseHighLow {
  }
}
