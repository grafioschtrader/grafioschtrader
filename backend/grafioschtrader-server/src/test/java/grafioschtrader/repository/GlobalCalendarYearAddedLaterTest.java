package grafioschtrader.repository;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.Role;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ProgressStateType;
import grafioschtrader.MigrationSections;
import grafioschtrader.repository.TradingDaysBase.AddRemoveDay;
import grafioschtrader.repository.TradingDaysBase.SaveTradingDays;
import grafioschtrader.rest.GTIntegrationTestContext;
import grafioschtrader.task.exec.CreateStockexchangeTradingDaysMinusByRuleSetTask;
import grafioschtrader.types.TaskTypeExtended;
import jakarta.persistence.EntityManager;

/**
 * A year that enters the global trading calendar after the calendars of the stock exchanges were calculated beyond it.
 * The holidays of the exchanges stayed missing for such a year, because the weekly job only continues after the last
 * day it has covered. Everything is rolled back.
 */
@GTIntegrationTestContext
@Transactional
@TestPropertySource(properties = { "g.background.worker.enabled=false", "gt.startup.price.update.task=false" })
class GlobalCalendarYearAddedLaterTest {

  private static final String MIGRATION = "src/main/resources/db/migration/V0_41_4__rebuild_rule_based_calendars.sql";
  private static final byte TASK = TaskTypeExtended.CREATE_STOCK_EXCHANGE_CALENDAR_BY_RULE_SET.getValue();
  private static final int YEAR = 2027;
  private static final LocalDate GOOD_FRIDAY = LocalDate.of(YEAR, 3, 26);

  @Autowired
  private JdbcTemplate jdbc;
  @Autowired
  private EntityManager em;
  @Autowired
  private TradingDaysPlusJpaRepository globalCalendar;
  @Autowired
  private TaskDataChangeJpaRepository tasks;
  @Autowired
  private CreateStockexchangeTradingDaysMinusByRuleSetTask calendarTask;

  @BeforeEach
  void yearIsMissingAlthoughCalculatedBeyondIt() {
    jdbc.update("DELETE FROM task_data_change WHERE id_task = ? AND progress_state = 0", TASK);
    jdbc.update("DELETE FROM trading_days_minus WHERE YEAR(trading_date_minus) = ?", YEAR);
    jdbc.update("DELETE FROM trading_days_plus WHERE YEAR(trading_date) = ?", YEAR);
    jdbc.update("UPDATE stockexchange SET max_calendar_upd_date = '2030-12-31' "
        + "WHERE id_trading_calendar_rule_set IS NOT NULL");
    User admin = new User();
    admin.setRoles(List.of(new Role(Role.ROLE_ADMIN)));
    var authentication = new UsernamePasswordAuthenticationToken("admin", "unused");
    authentication.setDetails(admin);
    SecurityContextHolder.getContext().setAuthentication(authentication);
  }

  @AfterEach
  void logout() {
    SecurityContextHolder.clearContext();
  }

  @Test
  @DisplayName("Saving the year gives the exchanges their holidays, although the weekly job already waits")
  void savedYearReceivesHolidays() {
    calendarTask.createCreateStockexchangeTradingDaysMinusByRuleSetTask();
    runWaitingTasks();
    saveWeekdays(YEAR);
    assertThat(closedExchanges(GOOD_FRIDAY)).isZero();

    calendarTask.createCreateStockexchangeTradingDaysMinusByRuleSetTask();
    saveWeekdays(YEAR);
    assertThat(waitingTasks()).as("one full rebuild beside the weekly job").hasSize(2);
    runWaitingTasks();

    assertThat(closedOn("XSWX", GOOD_FRIDAY)).isTrue();
    assertThat(closedOn("XNYS", GOOD_FRIDAY)).isTrue();
    assertThat(closedOn("XSWX", GOOD_FRIDAY.minusDays(1))).isFalse();
  }

  @Test
  @DisplayName("A holiday of the exchanges can be taken out of the global calendar")
  void holidayLeavesGlobalCalendar() {
    saveWeekdays(YEAR);
    runWaitingTasks();
    assertThat(closedExchanges(GOOD_FRIDAY)).isPositive();

    save(YEAR, List.of(change(GOOD_FRIDAY, false)));
    runWaitingTasks();

    assertThat(closedExchanges(GOOD_FRIDAY)).isZero();
    assertThat(globalCalendar.getTradingDaysByYear(YEAR).dates).doesNotContain(GOOD_FRIDAY)
        .contains(GOOD_FRIDAY.minusDays(1));
  }

  @Test
  @DisplayName("The migration closes the gap of an existing installation and requests the job only once")
  void migrationRequestsRebuild() throws IOException {
    jdbc.update("INSERT INTO trading_days_plus (trading_date) VALUES (?), (?)", GOOD_FRIDAY, GOOD_FRIDAY.minusDays(1));
    String section = MigrationSections.read(MIGRATION, "rebuild_rule_based_calendars");
    jdbc.execute(section);
    jdbc.execute(section);
    assertThat(waitingTasks()).hasSize(1);

    runWaitingTasks();

    assertThat(closedOn("XSWX", GOOD_FRIDAY)).isTrue();
    assertThat(closedOn("XSWX", GOOD_FRIDAY.minusDays(1))).isFalse();
  }

  private void saveWeekdays(int year) {
    save(year, LocalDate.of(year, 1, 1).datesUntil(LocalDate.of(year + 1, 1, 1))
        .filter(d -> d.getDayOfWeek().getValue() <= DayOfWeek.FRIDAY.getValue()).map(d -> change(d, true)).toList());
  }

  private void save(int year, List<AddRemoveDay> changes) {
    SaveTradingDays saveTradingDays = new SaveTradingDays();
    saveTradingDays.year = year;
    saveTradingDays.addRemoveDays = changes;
    globalCalendar.save(saveTradingDays);
    em.flush();
    em.clear();
  }

  private static AddRemoveDay change(LocalDate date, boolean add) {
    AddRemoveDay addRemoveDay = new AddRemoveDay();
    addRemoveDay.date = date;
    addRemoveDay.add = add;
    return addRemoveDay;
  }

  private List<TaskDataChange> waitingTasks() {
    em.flush();
    return tasks.findByIdTaskIn(List.of(TASK)).stream()
        .filter(t -> t.getProgressStateType() == ProgressStateType.PROG_WAITING).toList();
  }

  private void runWaitingTasks() {
    for (TaskDataChange task : waitingTasks()) {
      calendarTask.doWork(task);
      task.setProgressStateType(ProgressStateType.PROG_PROCESSED);
    }
    em.flush();
    em.clear();
  }

  private boolean closedOn(String mic, LocalDate date) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM trading_days_minus m JOIN stockexchange e "
            + "ON e.id_stockexchange = m.id_stockexchange WHERE e.mic = ? AND m.trading_date_minus = ?",
        Integer.class, mic, date) == 1;
  }

  private int closedExchanges(LocalDate date) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM trading_days_minus WHERE trading_date_minus = ?", Integer.class,
        date);
  }
}
