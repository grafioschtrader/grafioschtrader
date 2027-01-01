package grafioschtrader.calendar;

import java.net.URI;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.SortedMap;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import grafioschtrader.calendar.RuleSetCheck.DateRules;
import grafioschtrader.calendar.RuleSetCheck.Finding;
import grafioschtrader.calendar.RuleSetCheck.FindingCode;
import grafioschtrader.calendar.RuleSetCheck.RuleSetChange;
import grafioschtrader.calendar.RuleSetCheck.YearClosures;
import grafioschtrader.calendar.RuleSetCheck.YearComparison;
import grafioschtrader.calendar.RuleSetCheck.YearStatus;
import grafioschtrader.calendar.rule.HolidayRule;
import grafioschtrader.calendar.rule.HolidayRuleSet;
import grafioschtrader.calendar.rule.HolidayRuleSet.ClosureSource;
import grafioschtrader.calendar.rule.HolidayRuleSetYamlParser;
import grafioschtrader.calendar.rule.HolidayRuleType;
import grafioschtrader.calendar.rule.RuleSetHierarchy;
import grafioschtrader.entities.TradingCalendarRuleSet;

/**
 * Compares the closures of one rule set with the published ones and looks for what a person should know before saving.
 * The rule set is valid and everything was loaded before.
 */
class RuleSetEvaluation {

  /** From this number of enumerated closures on, a later year with fewer than half as many is suspicious. */
  private static final int MIN_ENUMERATED = 3;

  private final Integer id;
  private final RuleSetHierarchy hierarchy;
  private final HolidayRuleSet own;
  private final HolidayRuleSet effective;
  private final SortedSet<LocalDate> tradingDates;
  private final CalendarPeriod period;

  final List<Finding> findings = new ArrayList<>();
  final List<YearComparison> comparisons = new ArrayList<>();
  /** The years with {@link YearStatus#COMPARED}. */
  final SortedSet<Integer> comparedYears = new TreeSet<>();

  /**
   * @param id           the rule set to evaluate, null for a new one
   * @param hierarchy    all rule sets including this one
   * @param tradingDates the days of the global trading calendar
   */
  RuleSetEvaluation(Integer id, RuleSetHierarchy hierarchy, SortedSet<LocalDate> tradingDates) {
    this.id = id;
    this.hierarchy = hierarchy;
    this.own = HolidayRuleSetYamlParser.parse(hierarchy.get(id).getRuleYaml());
    this.effective = hierarchy.resolve(id);
    this.tradingDates = tradingDates;
    this.period = new CalendarPeriod(tradingDates.first(), tradingDates.last());
  }

  void compare(List<PublishedYear> publishedYears) {
    publishedYears.forEach(published -> {
      YearComparison comparison = compare(published);
      comparisons.add(comparison);
      addFinding(comparison);
    });
    if (comparedYears.isEmpty()) {
      findings.add(new Finding(FindingCode.NO_YEAR_COMPARED,
          "No published year was compared, so nothing proves these rules and no tool can save the draft. If the "
              + "exchange publishes no complete list, give the user the YAML and name every assumption: the user can "
              + "enter it in GT, where no published year is required."));
    }
  }

  private YearComparison compare(PublishedYear publishedYear) {
    int year = publishedYear.year();
    SortedSet<LocalDate> openWorldwide = tradingDates.subSet(LocalDate.of(year, 1, 1), LocalDate.of(year + 1, 1, 1));
    YearStatus status = !effective.isAuthoritativeForYear(year) ? YearStatus.OUTSIDE_RANGE
        : openWorldwide.isEmpty() ? YearStatus.CALENDAR_MISSING : YearStatus.COMPARED;
    if (status != YearStatus.COMPARED) {
      return new YearComparison(year, publishedYear.sourceUrl(), status, 0, List.of(), List.of(), List.of());
    }
    comparedYears.add(year);
    SortedMap<LocalDate, List<ClosureSource>> calculated = CalendarPeriod.closuresOfYear(effective, year);
    SortedMap<LocalDate, List<ClosureSource>> shortened = effective.halfDays(LocalDate.of(year, 1, 1),
        LocalDate.of(year, 12, 31));
    SortedSet<LocalDate> published = new TreeSet<>(publishedYear.closures());
    published.removeIf(CalendarPeriod::isWeekend);

    int matching = 0;
    List<DateRules> missingInRules = new ArrayList<>();
    List<DateRules> onlyInRules = new ArrayList<>();
    SortedSet<LocalDate> withoutEffect = new TreeSet<>();
    for (LocalDate date : published) {
      if (calculated.containsKey(date)) {
        matching++;
      } else if (openWorldwide.contains(date)) {
        missingInRules.add(new DateRules(date, names(shortened.getOrDefault(date, List.of()))));
      } else {
        withoutEffect.add(date);
      }
    }
    calculated.forEach((date, sources) -> {
      if (!published.contains(date)) {
        if (!openWorldwide.contains(date)) {
          withoutEffect.add(date);
        } else if (sources.stream().noneMatch(RuleSetEvaluation::isWeekly)) {
          onlyInRules.add(new DateRules(date, names(sources)));
        }
      }
    });
    return new YearComparison(year, publishedYear.sourceUrl(), status, matching, missingInRules, onlyInRules,
        List.copyOf(withoutEffect));
  }

  private void addFinding(YearComparison comparison) {
    int year = comparison.year();
    switch (comparison.status()) {
    case OUTSIDE_RANGE -> findings.add(new Finding(FindingCode.YEAR_OUTSIDE_RANGE,
        "The rules give no closures for %d: the range of the rule set \"%s\" excludes it.".formatted(year,
            limitingSet(year).getName())));
    case CALENDAR_MISSING -> findings.add(new Finding(FindingCode.CALENDAR_YEAR_MISSING,
        "The global trading calendar of GT has no days for %d. An administrator has to add this year first."
            .formatted(year)));
    case COMPARED -> {
      if (!comparison.missingInRules().isEmpty() || !comparison.onlyInRules().isEmpty()) {
        findings.add(new Finding(FindingCode.PUBLISHED_DIFFERENCE, """
            %d: %d published day(s) are missing in the rules, %d day(s) are closed by the rules only. Read the source \
            again, then correct the rule, or a single date with additionalClosures or openDates.""".formatted(year,
            comparison.missingInRules().size(), comparison.onlyInRules().size())));
      }
    }
    }
  }

  /** The rule set of the chain, root first, whose own bounds exclude a year. */
  private TradingCalendarRuleSet limitingSet(int year) {
    TradingCalendarRuleSet evaluated = hierarchy.get(id);
    return hierarchy.ancestors(id).stream()
        .filter(ruleSet -> !HolidayRuleSetYamlParser.parse(ruleSet.getRuleYaml()).isAuthoritativeForYear(year))
        .findFirst().orElse(evaluated);
  }

  /** Warnings about the rules themselves, which need no published year. */
  void addRuleWarnings() {
    for (HolidayRule rule : own.getRules()) {
      if (!hasEffect(rule)) {
        findings.add(new Finding(FindingCode.RULE_WITHOUT_EFFECT, """
            This rule gives no weekday in the whole calendar period %d to %d.""".formatted(period.from().getYear(),
            period.through().getYear()), rule.getName(), null));
      }
    }
    for (HolidayRule rule : effective.getRules()) {
      if (rule.getType() == HolidayRuleType.WEEKLY && !rule.isHalfDay()) {
        addWeeklyWarning(rule.getName(), rule.getDayOfWeek());
      }
      if (rule.getType() == HolidayRuleType.HIJRI && rule.getOffsetTolerance() > 0) {
        findings.add(new Finding(FindingCode.TOLERANCE_WIDENS, """
            With offsetTolerance %d this rule closes up to %d days instead of one. Published dates are better."""
            .formatted(rule.getOffsetTolerance(), 2 * rule.getOffsetTolerance() + 1), rule.getName(), null));
      }
    }
  }

  private boolean hasEffect(HolidayRule rule) {
    return IntStream.rangeClosed(period.from().getYear() - 1, period.through().getYear() + 1)
        .anyMatch(year -> rule.resolveIgnoringHalfDayFlag(year).stream()
            .anyMatch(date -> !CalendarPeriod.isWeekend(date) && !date.isBefore(period.from())
                && !date.isAfter(period.through())
                && (effective.isAuthoritativeForYear(year) || effective.isAuthoritativeForYear(date.getYear()))));
  }

  private void addWeeklyWarning(String ruleName, DayOfWeek dayOfWeek) {
    long days = tradingClosures().entrySet().stream().filter(entry -> entry.getKey().getDayOfWeek() == dayOfWeek
        && entry.getValue().stream().anyMatch(RuleSetEvaluation::isWeekly)).count();
    findings.add(new Finding(FindingCode.WEEKLY_CLOSURE,
        """
            Every %s is closed, %d days in the whole calendar. Published lists do not name them, so the user has to confirm \
            this."""
            .formatted(dayOfWeek, days),
        ruleName, null));
  }

  void addSourceWarnings(List<PublishedYear> publishedYears) {
    String note = own.getNote() == null ? "" : own.getNote().toLowerCase(Locale.ROOT);
    publishedYears.stream().map(published -> URI.create(published.sourceUrl()).getHost().toLowerCase(Locale.ROOT))
        .map(host -> host.startsWith("www.") ? host.substring(4) : host).distinct().filter(host -> !note.contains(host))
        .forEach(host -> findings.add(new Finding(FindingCode.SOURCE_NOT_IN_NOTE,
            "The note of the YAML does not name the source " + host + ".")));
  }

  /** Warnings about covered years without a published list. */
  void addYearWarnings() {
    Integer from = period.coveredFrom(effective);
    if (from == null) {
      return;
    }
    List<Integer> covered = IntStream.rangeClosed(from, period.coveredThrough(effective)).boxed().toList();
    List<Integer> notCompared = covered.stream().filter(year -> !comparedYears.contains(year)).toList();
    if (!notCompared.isEmpty()) {
      findings.add(new Finding(FindingCode.YEARS_NOT_COMPARED,
          "Calculated, but not compared with a published list: " + ranges(notCompared) + "."));
    }
    if (comparedYears.isEmpty()) {
      return;
    }
    int last = comparedYears.last();
    int expected = CalendarPeriod.countEnumeratedClosures(effective, last);
    if (expected >= MIN_ENUMERATED) {
      covered.stream().filter(year -> year > last).forEach(year -> {
        int enumerated = CalendarPeriod.countEnumeratedClosures(effective, year);
        if (enumerated * 2 < expected) {
          findings.add(new Finding(FindingCode.ENUMERATION_DROPS, """
              %d lists %d closures by date, %d only %d. Announced holidays are probably missing there; otherwise end \
              the range with authoritativeThrough.""".formatted(last, expected, year, enumerated)));
        }
      });
    }
  }

  /**
   * Corrections of the parent apply to the parent alone. Only those are reported that make a difference for this set.
   */
  void addParentCorrections() {
    Integer idParent = hierarchy.get(id).getIdExtendsRuleSet();
    if (idParent == null) {
      return;
    }
    HolidayRuleSet parent = HolidayRuleSetYamlParser.parse(hierarchy.get(idParent).getRuleYaml());
    SortedMap<LocalDate, List<ClosureSource>> closures = tradingClosures();
    SortedSet<LocalDate> dates = new TreeSet<>();
    parent.getAdditionalClosures().stream().filter(date -> !closures.containsKey(date)).forEach(dates::add);
    parent.getOpenDates().stream().filter(closures::containsKey).forEach(dates::add);
    dates.removeIf(date -> !tradingDates.contains(date) || !effective.isAuthoritativeForYear(date.getYear())
        || comparedYears.contains(date.getYear()));
    if (!dates.isEmpty()) {
      findings.add(new Finding(FindingCode.PARENT_CORRECTIONS_NOT_INHERITED, """
          On these dates additionalClosures or openDates of the extended set correct its calendar. They are not \
          inherited: repeat those that apply here as well.""", null, List.copyOf(dates)));
    }
  }

  void addUnprovenChange(RuleSetChange change) {
    List<Integer> years = Stream.concat(change.added().stream(), change.removed().stream()).map(LocalDate::getYear)
        .distinct().filter(year -> !comparedYears.contains(year)).sorted().toList();
    if (!years.isEmpty()) {
      findings.add(new Finding(FindingCode.CHANGED_WITHOUT_SOURCE,
          "The closures change in years without a published list: " + ranges(years) + ". See changes."));
    }
  }

  /** The closures that the calendar build would write. */
  SortedMap<LocalDate, List<ClosureSource>> tradingClosures() {
    return tradingClosures(effective, tradingDates);
  }

  static SortedMap<LocalDate, List<ClosureSource>> tradingClosures(HolidayRuleSet ruleSet,
      SortedSet<LocalDate> tradingDates) {
    SortedMap<LocalDate, List<ClosureSource>> closures = ruleSet.closures(tradingDates.first(), tradingDates.last());
    closures.keySet().retainAll(tradingDates);
    return closures;
  }

  List<YearClosures> closures(int currentYear) {
    Set<Integer> years = new TreeSet<>(comparedYears);
    IntStream.rangeClosed(currentYear, currentYear + 2).filter(effective::isAuthoritativeForYear).forEach(years::add);
    return years.stream().map(year -> {
      SortedMap<LocalDate, List<ClosureSource>> closures = new TreeMap<>(
          CalendarPeriod.closuresOfYear(effective, year));
      int all = closures.size();
      closures.values().removeIf(sources -> sources.stream().allMatch(RuleSetEvaluation::isWeekly));
      return new YearClosures(year,
          closures.entrySet().stream().map(entry -> new DateRules(entry.getKey(), names(entry.getValue()))).toList(),
          all - closures.size());
    }).toList();
  }

  CalendarPeriod period() {
    return period;
  }

  HolidayRuleSet effective() {
    return effective;
  }

  private static boolean isWeekly(ClosureSource source) {
    return source.type() == HolidayRuleType.WEEKLY;
  }

  private static List<String> names(List<ClosureSource> sources) {
    return sources.stream().map(ClosureSource::ruleName).toList();
  }

  /** Shortens 2000, 2001, 2002, 2005 to "2000-2002, 2005". */
  static String ranges(Collection<Integer> sortedYears) {
    List<int[]> ranges = new ArrayList<>();
    for (int year : sortedYears) {
      if (!ranges.isEmpty() && ranges.getLast()[1] == year - 1) {
        ranges.getLast()[1] = year;
      } else {
        ranges.add(new int[] { year, year });
      }
    }
    return ranges.stream().map(range -> range[0] == range[1] ? "" + range[0] : range[0] + "-" + range[1])
        .collect(Collectors.joining(", "));
  }
}
