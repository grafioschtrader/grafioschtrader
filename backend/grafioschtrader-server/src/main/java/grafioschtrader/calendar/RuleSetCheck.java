package grafioschtrader.calendar;

import java.time.LocalDate;
import java.util.List;

/**
 * The result of checking a rule set.
 *
 * @param savable        whether the draft may be saved: no error and at least one published year without a difference
 * @param checkHash      stands for everything this result rests on; saving requires it. Null when not savable
 * @param coveredFrom    first year for which the rules give closures
 * @param coveredThrough last year for which the rules give closures
 * @param publishedYears comparison with each published year
 * @param changes        the rule sets whose closures or years change, empty for a new one
 * @param closures       calculated closures of the compared years, the current one and the two that follow
 */
public record RuleSetCheck(boolean savable, String checkHash, Integer coveredFrom, Integer coveredThrough,
    List<Finding> findings, List<YearComparison> publishedYears, List<RuleSetChange> changes,
    List<YearClosures> closures) {

  public enum Severity {
    ERROR, WARNING
  }

  /** What can be wrong with a rule set, its effect on other ones or the published years. */
  public enum FindingCode {
    YAML_INVALID(Severity.ERROR), RULE_SET_EMPTY(Severity.ERROR), PARENT_UNKNOWN(Severity.ERROR),
    INHERITANCE_CYCLE(Severity.ERROR), RANGE_EMPTY(Severity.ERROR), NAME_USED(Severity.ERROR), MIC_USED(Severity.ERROR),
    PUBLISHED_DIFFERENCE(Severity.ERROR), YEAR_OUTSIDE_RANGE(Severity.ERROR), CALENDAR_YEAR_MISSING(Severity.WARNING),
    NO_YEAR_COMPARED(Severity.WARNING), MIC_UNKNOWN(Severity.WARNING),
    PARENT_CORRECTIONS_NOT_INHERITED(Severity.WARNING), CHANGED_WITHOUT_SOURCE(Severity.WARNING),
    YEARS_NOT_COMPARED(Severity.WARNING), ENUMERATION_DROPS(Severity.WARNING), RULE_WITHOUT_EFFECT(Severity.WARNING),
    WEEKLY_CLOSURE(Severity.WARNING), TOLERANCE_WIDENS(Severity.WARNING), SOURCE_NOT_IN_NOTE(Severity.WARNING);

    private final Severity severity;

    FindingCode(Severity severity) {
      this.severity = severity;
    }
  }

  /**
   * @param message in English, for the assistant
   * @param rule    name of the rule it is about, null for none
   * @param dates   the dates it is about, null for none
   */
  public record Finding(Severity severity, FindingCode code, String message, String rule, List<LocalDate> dates) {
    Finding(FindingCode code, String message, String rule, List<LocalDate> dates) {
      this(code.severity, code, message, rule, dates);
    }

    Finding(FindingCode code, String message) {
      this(code, message, null, null);
    }
  }

  /** Whether a published year could be compared. Only {@link #COMPARED} is evidence. */
  public enum YearStatus {
    COMPARED,
    /** The rule set claims nothing about this year. */
    OUTSIDE_RANGE,
    /** The global trading calendar has no day in this year, so no difference could show. */
    CALENDAR_MISSING
  }

  /** A date and the rules that close it, or only shorten it. */
  public record DateRules(LocalDate date, List<String> rules) {
  }

  /**
   * @param matching       number of days on which rules and source agree
   * @param missingInRules published, but the rules do not close; with the rules that only shorten the day
   * @param onlyInRules    closed by the rules, but not published
   * @param withoutEffect  differences on days that are no trading day for any exchange
   */
  public record YearComparison(int year, String sourceUrl, YearStatus status, int matching,
      List<DateRules> missingInRules, List<DateRules> onlyInRules, List<LocalDate> withoutEffect) {
  }

  /**
   * The effect of a draft on one stored rule set.
   *
   * @param added     days that become closures
   * @param removed   days that become trading days
   * @param exchanges the stock exchanges that use this rule set
   */
  public record RuleSetChange(Integer idTradingCalendarRuleSet, String name, String mic, Integer coveredFromBefore,
      Integer coveredThroughBefore, Integer coveredFromAfter, Integer coveredThroughAfter, List<LocalDate> added,
      List<LocalDate> removed, List<AffectedExchange> exchanges) {
  }

  /** @param stillClosed days of {@code removed} that stay closed, because a user entered them by hand */
  public record AffectedExchange(Integer idStockexchange, String name, String mic, List<LocalDate> stillClosed) {
  }

  /** @param closedByWeeklyRule number of days closed by a weekly rule alone, which are not listed */
  public record YearClosures(int year, List<DateRules> closures, int closedByWeeklyRule) {
  }

  public boolean hasErrors() {
    return findings.stream().anyMatch(finding -> finding.severity() == Severity.ERROR);
  }
}
