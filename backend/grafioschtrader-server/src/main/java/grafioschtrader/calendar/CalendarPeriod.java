package grafioschtrader.calendar;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.SortedMap;

import grafioschtrader.calendar.rule.HolidayRuleSet;
import grafioschtrader.calendar.rule.HolidayRuleSet.ClosureSource;
import grafioschtrader.calendar.rule.HolidayRuleType;

/**
 * The period for which the global trading calendar has days and the part of it that a rule set covers.
 *
 * @param from    first day of {@code trading_days_plus}
 * @param through its last day
 */
public record CalendarPeriod(LocalDate from, LocalDate through) {

  /**
   * @param ruleSet a rule set merged with the sets it extends
   * @return first authoritative year within this period, null when there is none
   */
  public Integer coveredFrom(HolidayRuleSet ruleSet) {
    int first = firstCovered(ruleSet);
    return first > lastCovered(ruleSet) ? null : first;
  }

  /** The counterpart of {@link #coveredFrom(HolidayRuleSet)} for the last year. */
  public Integer coveredThrough(HolidayRuleSet ruleSet) {
    int last = lastCovered(ruleSet);
    return firstCovered(ruleSet) > last ? null : last;
  }

  private int firstCovered(HolidayRuleSet ruleSet) {
    return ruleSet.getAuthoritativeFrom() == null ? from.getYear()
        : Math.max(from.getYear(), ruleSet.getAuthoritativeFrom());
  }

  private int lastCovered(HolidayRuleSet ruleSet) {
    return ruleSet.getAuthoritativeThrough() == null ? through.getYear()
        : Math.min(through.getYear(), ruleSet.getAuthoritativeThrough());
  }

  /** The closures of a whole year, without those on a weekend that a rule set lists by date. */
  static SortedMap<LocalDate, List<ClosureSource>> closuresOfYear(HolidayRuleSet ruleSet, int year) {
    var closures = ruleSet.closures(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31));
    closures.keySet().removeIf(CalendarPeriod::isWeekend);
    return closures;
  }

  /**
   * Counts the closures of a year that are listed by date. Where an exchange announces its holidays yearly, a low
   * number in a later year shows that they are still missing.
   */
  public static int countEnumeratedClosures(HolidayRuleSet ruleSet, int year) {
    return (int) closuresOfYear(ruleSet, year).values().stream().filter(sources -> sources.stream()
        .anyMatch(source -> source.type() == null || source.type() == HolidayRuleType.EXPLICIT_DATES)).count();
  }

  static boolean isWeekend(LocalDate date) {
    return date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
  }
}
