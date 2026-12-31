package grafioschtrader.repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.context.SecurityContextHolder;

import grafiosch.BaseConstants;
import grafiosch.common.ClientClock;
import grafiosch.common.UserAccessHelper;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.dto.TradingDaysWithDateBoundaries;
import grafioschtrader.entities.TradingDaysPlus;
import grafioschtrader.types.TaskTypeExtended;
import jakarta.transaction.Transactional;

public class TradingDaysPlusJpaRepositoryImpl implements TradingDaysPlusJpaRepositoryCustom {

  @Autowired
  private TradingDaysPlusJpaRepository tradingDaysPlusJpaRepository;

  @Autowired
  private TradingDaysMinusJpaRepository tradingDaysMinusJpaRepository;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  private Map<LocalDate, Long> numberOfTradingDaysYesterdayNowMap = new ConcurrentHashMap<>();
  private LocalDate untilYesterday = null;

  @Override
  public boolean hasTradingDayBetweenUntilYesterday(LocalDate tradingDay) {
    return hasTradingDayBetweenUntilYesterday(tradingDay, ClientClock.today());
  }

  @Override
  public synchronized boolean hasTradingDayBetweenUntilYesterday(LocalDate tradingDay, LocalDate today) {
    LocalDate yesterday = today.minusDays(1);
    Long numberOfTradingDays = null;
    if (untilYesterday == null || !yesterday.equals(untilYesterday)) {
      // Map is out dated
      untilYesterday = yesterday;
      numberOfTradingDaysYesterdayNowMap.clear();
    }
    numberOfTradingDays = numberOfTradingDaysYesterdayNowMap.get(tradingDay);
    if (numberOfTradingDays == null) {
      numberOfTradingDays = tradingDaysPlusJpaRepository.countByTradingDateBetween(tradingDay, yesterday);
      numberOfTradingDaysYesterdayNowMap.put(tradingDay, numberOfTradingDays);
    }
    return numberOfTradingDays != 0;
  }

  @Override
  @Transactional()
  public TradingDaysWithDateBoundaries getTradingDaysByYear(int year) {
    LocalDate fromDate = LocalDate.of(year, 1, 1);
    LocalDate toDate = LocalDate.of(year, 12, 31);
    return new TradingDaysWithDateBoundaries(
        tradingDaysPlusJpaRepository.findByTradingDateBetweenOrderByTradingDate(fromDate, toDate).stream()
            .map(TradingDaysPlus::getTradingDate).collect(Collectors.toList()),
        null);
  }

  @Override
  public synchronized TradingDaysWithDateBoundaries save(SaveTradingDays saveTradingDays) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    if (UserAccessHelper.isAdmin(user)) {
      List<TradingDaysPlus> createTradingDaysPlusList = new ArrayList<>();
      List<TradingDaysPlus> deleteTradingDaysPlusList = new ArrayList<>();
      for (AddRemoveDay addRemoveDay : saveTradingDays.addRemoveDays) {
        if (addRemoveDay.add) {
          createTradingDaysPlusList.add(new TradingDaysPlus(addRemoveDay.date));
        } else {
          deleteTradingDaysPlusList.add(new TradingDaysPlus(addRemoveDay.date));
        }
      }
      untilYesterday = null;
      numberOfTradingDaysYesterdayNowMap.clear();
      tradingDaysPlusJpaRepository.saveAll(createTradingDaysPlusList);
      if (!deleteTradingDaysPlusList.isEmpty()) {
        tradingDaysMinusJpaRepository
            .deleteDerivedByDates(deleteTradingDaysPlusList.stream().map(TradingDaysPlus::getTradingDate).toList());
        tradingDaysPlusJpaRepository.deleteAllInBatch(deleteTradingDaysPlusList);
      }
      if (!saveTradingDays.addRemoveDays.isEmpty()) {
        enqueueRuleBasedCalendarRebuild();
      }
      return getTradingDaysByYear(saveTradingDays.year);
    } else {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }

  }

  /**
   * Schedules a full rebuild of the rule based trading calendars. The closures of an exchange are limited to the days
   * of the global calendar, and the weekly job only continues after the last day it has already covered. Without this
   * job a year that is entered before that day would never receive the closures of the exchanges. The calendars that
   * follow an index need no job, because their weekly update covers the past as well.
   */
  private void enqueueRuleBasedCalendarRebuild() {
    // The weekly job carries a marker as additional information. It is no substitute for a full rebuild.
    if (!taskDataChangeJpaRepository.existsByIdTaskAndIdEntityIsNullAndOldValueStringAndProgressStateType(
        TaskTypeExtended.CREATE_STOCK_EXCHANGE_CALENDAR_BY_RULE_SET.getValue(), null,
        ProgressStateType.PROG_WAITING.getValue())) {
      taskDataChangeJpaRepository.save(new TaskDataChange(TaskTypeExtended.CREATE_STOCK_EXCHANGE_CALENDAR_BY_RULE_SET,
          TaskDataExecPriority.PRIO_LOW, LocalDateTime.now()));
    }
  }

}
