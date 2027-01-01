package grafioschtrader.calendar.rule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.Collection;
import java.util.TreeSet;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import grafioschtrader.calendar.rule.HolidayRuleSet.ClosureSource;

/** Holidays moved across New Year and dates that do not exist in every year. */
class HolidayRuleSetTest {

  /** 31 December 2022 is a Saturday and 1 January 2023 a Sunday, 1 January 2028 is a Saturday. */
  private static final String NEW_YEAR = """
      rules:
        - {name: NewYearsEve, type: FIXED, month: 12, day: 31, observance: NEXT_MONDAY}
        - {name: NewYear, type: FIXED, month: 1, day: 1, observance: NEAREST_WEEKDAY}
      """;
  private static final LocalDate MOVED_TO_2023 = LocalDate.of(2023, 1, 2);
  private static final LocalDate MOVED_TO_2027 = LocalDate.of(2027, 12, 31);

  @Test
  @DisplayName("A holiday moved across New Year closes the day in the other year, unless openDates names it")
  void movedHoliday() {
    HolidayRuleSet ruleSet = HolidayRuleSetYamlParser.parse(NEW_YEAR);
    assertThat(ruleSet.closuresWithRuleName(2023)).containsEntry(MOVED_TO_2023, "NewYearsEve/NewYear");
    assertThat(ruleSet.closureDatesForYear(2022)).doesNotContain(MOVED_TO_2023);
    assertThat(ruleSet.closuresWithRuleName(2027)).containsEntry(MOVED_TO_2027, "NewYearsEve/NewYear");

    HolidayRuleSet open = HolidayRuleSetYamlParser.parse(NEW_YEAR + "openDates: [2023-01-02, 2027-12-31]\n");
    assertThat(period(open, 2000, 2030)).doesNotContain(MOVED_TO_2023, MOVED_TO_2027);
  }

  @ParameterizedTest(name = "{0} to {1}")
  @CsvSource({ "2022, 2022, true", "2023, 2027, true", "2024, 2026, false" })
  @DisplayName("A moved holiday counts if its own year or the year of the holiday is authoritative")
  void movedHolidayAtTheEndOfTheRange(int from, int through, boolean closed) {
    HolidayRuleSet ruleSet = HolidayRuleSetYamlParser
        .parse("authoritativeFrom: %d\nauthoritativeThrough: %d\n".formatted(from, through) + NEW_YEAR);
    assertThat(period(ruleSet, 2000, 2030).contains(MOVED_TO_2023)).isEqualTo(closed);
    assertThat(period(ruleSet, 2000, 2030).contains(MOVED_TO_2027)).isEqualTo(through == 2027);

    Collection<LocalDate> parts = new TreeSet<>(period(ruleSet, 2000, 2022));
    parts.addAll(period(ruleSet, 2023, 2030));
    assertThat(parts).containsExactlyElementsOf(period(ruleSet, 2000, 2030));
    assertThatThrownBy(() -> ruleSet.closuresWithRuleName(2028)).isInstanceOf(IllegalStateException.class);
  }

  @Test
  @DisplayName("Every source of a closure is kept, also with the same name")
  void sources() {
    HolidayRuleSet ruleSet = HolidayRuleSetYamlParser.parse("""
        rules:
          - {name: Closed, type: WEEKLY, dayOfWeek: FRIDAY}
          - {name: Closed, type: FIXED, month: 9, day: 23}
        additionalClosures: [2022-09-23]
        """);
    LocalDate day = LocalDate.of(2022, 9, 23);
    assertThat(ruleSet.closures(day, day).get(day)).containsExactly(new ClosureSource("Closed", HolidayRuleType.WEEKLY),
        new ClosureSource("Closed", HolidayRuleType.FIXED), new ClosureSource(HolidayRuleSet.EXPLICIT_CLOSURE, null));
  }

  @Test
  @DisplayName("29 February and a fifth weekday give no closure in a year without them")
  void datesMissingInSomeYears() {
    HolidayRuleSet ruleSet = HolidayRuleSetYamlParser.parse("""
        rules:
          - {name: LeapDay, type: FIXED, month: 2, day: 29}
          - {name: FifthMonday, type: NTH_WEEKDAY, month: 3, nth: 5, dayOfWeek: MONDAY}
        """);
    assertThat(period(ruleSet, 2024, 2027)).containsExactly(LocalDate.of(2024, 2, 29), LocalDate.of(2025, 3, 31),
        LocalDate.of(2026, 3, 30), LocalDate.of(2027, 3, 29));
    assertThat(period(ruleSet, 2023, 2023)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = { "{name: X, type: FIXED, month: 4, day: 31}", "{name: X, type: FIXED, month: 2, day: 30}",
      "{name: X, type: NTH_WEEKDAY, month: 4, nth: 0, dayOfWeek: MONDAY}",
      "{name: X, type: HIJRI, month: 10, day: 31}" })
  @DisplayName("A rule that describes no possible date is refused")
  void impossibleDates(String rule) {
    assertThatThrownBy(() -> HolidayRuleSetYamlParser.parse("rules:\n  - " + rule))
        .isInstanceOf(IllegalStateException.class).hasMessageContaining("'X'");
  }

  private static Collection<LocalDate> period(HolidayRuleSet ruleSet, int fromYear, int toYear) {
    return ruleSet.closures(LocalDate.of(fromYear, 1, 1), LocalDate.of(toYear, 12, 31)).keySet();
  }
}
