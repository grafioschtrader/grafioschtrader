package grafioschtrader.calendar;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;

import org.apache.commons.lang3.SerializationUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.calendar.RuleSetCheck.DateRules;
import grafioschtrader.calendar.RuleSetCheck.Finding;
import grafioschtrader.calendar.RuleSetCheck.FindingCode;
import grafioschtrader.calendar.RuleSetCheck.RuleSetChange;
import grafioschtrader.calendar.RuleSetCheck.YearComparison;
import grafioschtrader.calendar.RuleSetCheck.YearStatus;
import grafioschtrader.entities.TradingCalendarRuleSet;
import grafioschtrader.repository.TradingCalendarRuleSetJpaRepository;
import grafioschtrader.rest.GTIntegrationTestContext;

/** Checks drafts against the delivered rule sets of the test database. Everything is rolled back. */
@GTIntegrationTestContext
@Transactional
@TestPropertySource(properties = { "g.background.worker.enabled=false", "gt.startup.price.update.task=false" })
class TradingCalendarRuleSetCheckServiceTest {

  private static final String SOURCE = "https://www.exchange.example/holidays";
  private static final String[] NYSE_2027 = { "2027-01-01", "2027-01-18", "2027-02-15", "2027-03-26", "2027-05-31",
      "2027-06-18", "2027-07-05", "2027-09-06", "2027-11-25", "2027-12-24" };
  private static final LocalDate GOOD_FRIDAY = LocalDate.of(2027, 3, 26);

  @Autowired
  private TradingCalendarRuleSetCheckService checkService;
  @Autowired
  private TradingCalendarRuleSetJpaRepository ruleSets;
  @Autowired
  private JdbcTemplate jdbc;

  @Test
  @DisplayName("The published days of New York agree, one left out and one too many are named")
  void comparesPublishedYear() {
    TradingCalendarRuleSet draft = copyOf("XNYS");
    RuleSetCheck check = checkService.check(draft, List.of(published(2027, NYSE_2027)));
    assertThat(check.savable()).isTrue();
    assertThat(check.checkHash()).hasSize(64);
    assertThat(check.changes()).isEmpty();
    assertThat(check.publishedYears().getFirst().matching()).isEqualTo(10);
    assertThat(codes(check)).contains(FindingCode.YEARS_NOT_COMPARED, FindingCode.SOURCE_NOT_IN_NOTE);

    // Good Friday and New Year are missing, 27 November is published as closed, although trading is only shortened
    String[] other = Arrays.stream(NYSE_2027).filter(day -> !day.equals("2027-03-26") && !day.equals("2027-01-01"))
        .map(day -> day.equals("2027-12-24") ? "2027-11-26" : day).toArray(String[]::new);
    check = checkService.check(draft, List.of(published(2027, other)));
    YearComparison year = check.publishedYears().getFirst();
    assertThat(year.missingInRules())
        .containsExactly(new DateRules(LocalDate.of(2027, 11, 26), List.of("DayAfterThanksgiving")));
    assertThat(year.onlyInRules()).containsExactly(new DateRules(GOOD_FRIDAY, List.of("GoodFriday")),
        new DateRules(LocalDate.of(2027, 12, 24), List.of("Christmas")));
    assertThat(year.withoutEffect()).containsExactly(LocalDate.of(2027, 1, 1));
    assertThat(codes(check)).contains(FindingCode.PUBLISHED_DIFFERENCE);
    assertThat(check.savable()).isFalse();
    assertThat(check.checkHash()).isNull();
  }

  @Test
  @DisplayName("A year missing in the global calendar proves nothing, once it is added the difference shows")
  void yearMissingInGlobalCalendar() {
    jdbc.update("DELETE FROM trading_days_minus WHERE YEAR(trading_date_minus) = 2027");
    jdbc.update("DELETE FROM trading_days_plus WHERE YEAR(trading_date) = 2027");
    TradingCalendarRuleSet draft = newRuleSet(
        ruleSets.findByMic("XNYS").orElseThrow().getRuleYaml().replaceAll("(?m)^.*GoodFriday.*$", ""));
    RuleSetCheck check = checkService.check(draft, List.of(published(2027, NYSE_2027)));
    assertThat(check.publishedYears().getFirst().status()).isEqualTo(YearStatus.CALENDAR_MISSING);
    assertThat(codes(check)).contains(FindingCode.CALENDAR_YEAR_MISSING, FindingCode.NO_YEAR_COMPARED);
    assertThat(check.savable()).isFalse();

    LocalDate.of(2027, 1, 2).datesUntil(LocalDate.of(2028, 1, 1))
        .filter(day -> day.getDayOfWeek().getValue() <= DayOfWeek.FRIDAY.getValue())
        .forEach(day -> jdbc.update("INSERT INTO trading_days_plus (trading_date) VALUES (?)", day));
    check = checkService.check(draft, List.of(published(2027, NYSE_2027)));
    assertThat(codes(check)).contains(FindingCode.PUBLISHED_DIFFERENCE).doesNotContain(FindingCode.NO_YEAR_COMPARED);
    assertThat(check.publishedYears().getFirst().missingInRules()).extracting(DateRules::date)
        .containsExactly(GOOD_FRIDAY);
  }

  @Test
  @DisplayName("Without a compared year nothing can be saved")
  void withoutEvidence() {
    TradingCalendarRuleSet draft = copyOf("XSHG");
    RuleSetCheck check = checkService.check(draft, List.of());
    assertThat(check.savable()).isFalse();
    assertThat(codes(check)).contains(FindingCode.NO_YEAR_COMPARED);

    check = checkService.check(draft, List.of(published(2029, "2029-10-01")));
    assertThat(check.savable()).isFalse();
    assertThat(check.publishedYears().getFirst().status()).isEqualTo(YearStatus.OUTSIDE_RANGE);
    assertThat(codes(check)).contains(FindingCode.YEAR_OUTSIDE_RANGE);

    RuleSetCheck stored = checkService.checkStored(ruleSets.findByMic("XNYS").orElseThrow().getId(),
        List.of(published(2027, NYSE_2027)));
    assertThat(stored.hasErrors()).isFalse();
    assertThat(stored.savable()).isFalse();
  }

  @Test
  @DisplayName("A holiday on a day that is closed every week need not be published")
  void holidayOnWeeklyClosure() {
    RuleSetCheck check = checkService.check(copyOf("XSAU"),
        List.of(published(2022, "2022-02-22", "2022-04-28", "2022-05-02", "2022-05-03", "2022-05-04", "2022-05-05",
            "2022-07-07", "2022-07-11", "2022-07-12", "2022-07-13")));
    assertThat(check.publishedYears().getFirst().onlyInRules()).isEmpty();
    assertThat(check.publishedYears().getFirst().missingInRules()).isEmpty();
    assertThat(check.savable()).isTrue();
    assertThat(codes(check)).contains(FindingCode.WEEKLY_CLOSURE);
    assertThat(check.closures().getFirst().closedByWeeklyRule()).isGreaterThan(40);
  }

  @Test
  @DisplayName("A date moved from a rule of Shanghai to its corrections opens Shenzhen")
  void changeOfInheritingSet() {
    String day = "2027-02-05";
    Integer idShenzhen = ruleSets.findByMic("XSHE").orElseThrow().getId();
    TradingCalendarRuleSet draft = copyOf("XSHG");
    assertThat(draft.getRuleYaml()).containsOnlyOnce(day + ",");
    draft.setRuleYaml(draft.getRuleYaml().replace(day + ",", "") + "\nadditionalClosures: [" + day + "]\n");

    RuleSetCheck check = checkService.check(draft, List.of());
    assertThat(check.changes()).extracting(RuleSetChange::idTradingCalendarRuleSet).containsExactly(idShenzhen);
    RuleSetChange change = check.changes().getFirst();
    assertThat(change.removed()).containsExactly(LocalDate.parse(day));
    assertThat(change.added()).isEmpty();
    assertThat(change.exchanges()).allSatisfy(exchange -> assertThat(exchange.stillClosed()).isEmpty()).isNotEmpty();

    Integer idExchange = change.exchanges().getFirst().idStockexchange();
    jdbc.update("DELETE FROM trading_days_minus WHERE id_stockexchange = ? AND trading_date_minus = ?", idExchange,
        day);
    jdbc.update("INSERT INTO trading_days_minus (id_stockexchange, trading_date_minus, create_type) VALUES (?, ?, 5)",
        idExchange, day);
    check = checkService.check(draft, List.of());
    assertThat(check.changes().getFirst().exchanges().getFirst().stillClosed()).containsExactly(LocalDate.parse(day));
  }

  @Test
  @DisplayName("A rule with the name of an inherited one does not switch it off, openDates cancels its date")
  void inheritedRule() {
    TradingCalendarRuleSet draft = newRuleSet("""
        rules:
          - {name: GoodFriday, type: EASTER_RELATIVE, offset: -2, validTo: 2010}
        """);
    draft.setIdExtendsRuleSet(ruleSets.findByMic("XETR").orElseThrow().getId());
    assertThat(closures2027(draft)).contains(GOOD_FRIDAY);
    assertThat(codes(checkService.check(draft, List.of()))).contains(FindingCode.PARENT_CORRECTIONS_NOT_INHERITED);

    draft.setRuleYaml(draft.getRuleYaml() + "openDates: [" + GOOD_FRIDAY + "]\n");
    assertThat(closures2027(draft)).isNotEmpty().doesNotContain(GOOD_FRIDAY);
  }

  @Test
  @DisplayName("Invalid drafts are refused with the reason and the rule set in the way")
  void invalidDrafts() {
    assertThat(
        codes(checkService.check(newRuleSet("rules:\n  - {name: X, type: FIXED, month: 4, day: 31}"), List.of())))
            .containsOnly(FindingCode.YAML_INVALID);
    assertThat(codes(checkService.check(newRuleSet(null), List.of()))).contains(FindingCode.RULE_SET_EMPTY);

    TradingCalendarRuleSet draft = newRuleSet("additionalClosures: [2027-03-26]");
    draft.setIdExtendsRuleSet(-1);
    assertThat(codes(checkService.check(draft, List.of()))).containsExactly(FindingCode.PARENT_UNKNOWN);

    TradingCalendarRuleSet shanghai = ruleSets.findByMic("XSHG").orElseThrow();
    draft = copyOf("XSHG");
    draft.setIdExtendsRuleSet(ruleSets.findByMic("XSHE").orElseThrow().getId());
    assertThat(codes(checkService.check(draft, List.of()))).containsExactly(FindingCode.INHERITANCE_CYCLE);

    draft = newRuleSet("authoritativeFrom: 2029");
    draft.setIdExtendsRuleSet(shanghai.getId());
    assertThat(codes(checkService.check(draft, List.of()))).containsExactly(FindingCode.RANGE_EMPTY);

    draft = newRuleSet("additionalClosures: [2027-03-26]");
    draft.setName(shanghai.getName());
    draft.setMic("XSHG");
    assertThat(checkService.check(draft, List.of()).findings())
        .filteredOn(finding -> finding.code() == FindingCode.NAME_USED || finding.code() == FindingCode.MIC_USED)
        .hasSize(2)
        .allSatisfy(finding -> assertThat(finding.message()).contains("idTradingCalendarRuleSet " + shanghai.getId()));
  }

  @Test
  @DisplayName("A year whose announced holidays are missing and a rule that never closes are noticed")
  void suspiciousRules() {
    RuleSetCheck check = checkService.check(newRuleSet("""
        rules:
          - {name: Never, type: FIXED, month: 5, day: 1, validTo: 1990}
          - {name: Eid, type: HIJRI, month: 10, day: 1, offsetTolerance: 1}
        additionalClosures: [2027-02-08, 2027-02-09, 2027-09-15]
        """), List.of(published(2027, "2027-02-08", "2027-02-09", "2027-09-15")));
    assertThat(codes(check)).contains(FindingCode.ENUMERATION_DROPS, FindingCode.RULE_WITHOUT_EFFECT,
        FindingCode.TOLERANCE_WIDENS);
    assertThat(check.findings()).filteredOn(finding -> finding.code() == FindingCode.RULE_WITHOUT_EFFECT)
        .extracting(Finding::rule).containsExactly("Never");
  }

  private List<LocalDate> closures2027(TradingCalendarRuleSet draft) {
    return checkService.check(draft, List.of(published(2027, "2027-03-29"))).closures().stream()
        .filter(year -> year.year() == 2027).flatMap(year -> year.closures().stream()).map(DateRules::date).toList();
  }

  private TradingCalendarRuleSet copyOf(String mic) {
    return SerializationUtils.clone(ruleSets.findByMic(mic).orElseThrow());
  }

  private static TradingCalendarRuleSet newRuleSet(String ruleYaml) {
    var ruleSet = new TradingCalendarRuleSet();
    ruleSet.setName("Check service test");
    ruleSet.setRuleYaml(ruleYaml);
    return ruleSet;
  }

  private static PublishedYear published(int year, String... days) {
    return new PublishedYear(year, SOURCE, Arrays.stream(days).map(LocalDate::parse).toList());
  }

  private static List<FindingCode> codes(RuleSetCheck check) {
    return check.findings().stream().map(Finding::code).toList();
  }
}
