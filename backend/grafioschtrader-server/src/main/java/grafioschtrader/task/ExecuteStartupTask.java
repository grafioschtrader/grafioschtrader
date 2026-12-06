package grafioschtrader.task;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.stereotype.Component;

import grafiosch.entities.Globalparameters;
import grafiosch.entities.TaskDataChange;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.task.exec.PriceDividendSplitCalendarUpdateTask;
import grafioschtrader.types.TaskTypeExtended;

/**
 * Execute Job PRICE_AND_SPLIT_DIV_CALENDAR_UPDATE_THRU when it was not executed the day before or there is no existing
 * {@link grafiosch.entities.TaskDataChange}.
 *
 * <p>
 * Can be switched off with {@code gt.startup.price.update.task=false}, which the {@code e2e} profile does: the end to
 * end suite schedules the price update itself, so that it starts at a defined point of the run and only after the
 * connector API keys have been created. Enabled whenever the property is absent, so production is unaffected.
 * </p>
 *
 * <p>
 * The price update is saved through {@link DailyRunGuard#saveClaimingLatestDue}, which claims the latest scheduled
 * instant of {@code gt.eod.cron.quotation} in the same transaction. {@link DailyRunCatchUp} therefore does not add a
 * second price update for the morning instant this task already covers.
 * </p>
 */
@Component
@ConditionalOnProperty(name = "gt.startup.price.update.task", havingValue = "true", matchIfMissing = true)
public class ExecuteStartupTask implements ApplicationListener<ApplicationReadyEvent> {

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Autowired
  private GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  private DailyRunGuard dailyRunGuard;

  @Autowired
  private PriceDividendSplitCalendarUpdateTask priceDividendSplitCalendarUpdateTask;

  @Override
  public void onApplicationEvent(ApplicationReadyEvent event) {
    Optional<Globalparameters> gpLastAppend = globalparametersJpaRepository
        .findById(GlobalParamKeyDefault.GLOB_KEY_YOUNGEST_SPLIT_APPEND_DATE);
    if (gpLastAppend.isEmpty() || gpLastAppend.get().getPropertyDate().isBefore(LocalDate.now().minusDays(1L))) {
      addDataUpdateTask(5);
    } else if (taskDataChangeJpaRepository.count() == 0) {
      var minutes = 10;
      addDataUpdateTask(minutes);
      taskDataChangeJpaRepository.save(new TaskDataChange(TaskTypeExtended.REBUILD_HOLDINGS_ALL_OR_SINGLE_TENANT,
          TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now().plusMinutes(minutes + 10), null, null));
    }
  }

  private void addDataUpdateTask(int minutes) {
    TaskDataChange taskDataChange = new TaskDataChange(TaskTypeExtended.PRICE_AND_SPLIT_DIV_CALENDAR_UPDATE_THRU,
        TaskDataExecPriority.PRIO_HIGH, LocalDateTime.now().plusMinutes(minutes), null, null);
    dailyRunGuard.saveClaimingLatestDue(priceDividendSplitCalendarUpdateTask, taskDataChange);
  }

}
