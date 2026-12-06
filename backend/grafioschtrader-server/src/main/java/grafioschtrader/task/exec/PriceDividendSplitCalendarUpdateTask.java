package grafioschtrader.task.exec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import grafiosch.BaseConstants;
import grafiosch.entities.TaskDataChange;
import grafiosch.task.ITask;
import grafiosch.types.ITaskType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.connector.calendar.SplitCalendarAppender;
import grafioschtrader.priceupdate.historyquote.BankruptSecurityFillService;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.HistoryquotePeriodJpaRepository;
import grafioschtrader.repository.HoldCashaccountDepositJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.task.DailyRunGuard;
import grafioschtrader.task.DailyScheduledTrigger;
import grafioschtrader.types.TaskTypeExtended;

/**
 * It reads the EOD day from external resources and the dividend, split calendars.
 * <p>
 * Should run on every day but Sunday is not required.
 * </p>
 * <p>
 * <b>Note:</b> This class intentionally does NOT have a class-level @Transactional annotation. Each repository method
 * manages its own transaction. This prevents a failure in one operation (e.g., concurrent historyquote modification)
 * from rolling back the entire task and causing UnexpectedRollbackException.
 * </p>
 */
@Component
public class PriceDividendSplitCalendarUpdateTask implements ITask, DailyScheduledTrigger {

  /** Property that holds the cron expression of this daily job; see {@link DailyScheduledTrigger}. */
  static final String CRON_PROPERTY = "gt.eod.cron.quotation";

  @Autowired
  private DailyRunGuard dailyRunGuard;

  private static final Logger log = LoggerFactory.getLogger(PriceDividendSplitCalendarUpdateTask.class);
  private static long TIMEOUT_IN_SECONDS = 3600;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private SplitCalendarAppender splitCalendarAppender;

  @Autowired
  private HistoryquotePeriodJpaRepository historyquotePeriodJpaRepository;

  @Autowired
  private HoldCashaccountDepositJpaRepository holdCashaccountDepositJpaRepository;

  @Autowired
  private GlobalparametersService globalparametersService;

  @Autowired
  private BankruptSecurityFillService bankruptSecurityFillService;

  @Scheduled(cron = "${" + CRON_PROPERTY + "}", zone = BaseConstants.TIME_ZONE)
  public void createPriceDividendSplitCalendarUpdateTask() {
    dailyRunGuard.enqueueOnce(this, null);
  }

  @Override
  public String getCronProperty() {
    return CRON_PROPERTY;
  }

  @Override
  public TaskDataChange createTaskDataChange() {
    return new TaskDataChange(getTaskType(), TaskDataExecPriority.PRIO_VERY_HIGH);
  }

  @Override
  public boolean isChainAnchor() {
    return true;
  }

  @Override
  public void doWork(TaskDataChange taskDataChange) {
    currencypairJpaRepository.catchAllUpCurrencypairHistoryquote();
    currencypairJpaRepository.allCurrenciesFillEmptyDaysInHistoryquote();

    if (globalparametersService.getUpdatePriceByStockexchange() == 0) {
      securityJpaRepository.catchAllUpSecurityHistoryquote(null);
    }
    // After the connectors, so a price a provider did deliver is already in place and wins, and before the quality
    // metrics below, so those see the created rows. Without this step one instrument that has gone silent removes
    // every recent day from the period performance report of everybody holding it.
    bankruptSecurityFillService.fillMarkedSecurities();
    historyquotePeriodJpaRepository.updatLastPriceFromHistoricalPeriod();
    try {
      securityJpaRepository.deleteUpdateHistoryQuality();
    } catch (CannotAcquireLockException e) {
      // Quality metrics update can fail due to concurrent historyquote modifications.
      // This is non-critical and will be retried on the next scheduled run.
      log.warn("Skipped historyquote quality update due to concurrent modification - will retry next run");
    }
    splitCalendarAppender.appendSecuritySplitsUntilToday();
    holdCashaccountDepositJpaRepository.adjustBecauseOfHistoryquotePriceChanges();
    currencypairJpaRepository.createTaskDataChangeOfEmptyHistoryqoute();
  }

  @Override
  public ITaskType getTaskType() {
    return TaskTypeExtended.PRICE_AND_SPLIT_DIV_CALENDAR_UPDATE_THRU;
  }

  @Override
  public boolean canBeInterrupted() {
    return true;
  }

  @Override
  public long getTimeoutInSeconds() {
    return TIMEOUT_IN_SECONDS;
  }

}
