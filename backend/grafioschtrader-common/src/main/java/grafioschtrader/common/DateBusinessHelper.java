package grafioschtrader.common;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

import grafioschtrader.GlobalConstants;

public class DateBusinessHelper {

  public static LocalDate getOldestTradingDayAsLocalDate() {
    return LocalDate.parse(GlobalConstants.OLDEST_TRADING_DAY);
  }

  public static LocalDateTime getOldestTradingDayAsLocalDateTime() {
    return LocalDateTime.of(getOldestTradingDayAsLocalDate(), LocalTime.MIDNIGHT);
  }

  /**
   * Converts the date column of a native query row.
   *
   * @param value the value of the driver
   * @return the date, null for any other value
   */
  public static LocalDate toLocalDate(Object value) {
    return switch (value) {
    case LocalDate date -> date;
    case java.sql.Date date -> date.toLocalDate();
    case null, default -> null;
    };
  }

}
