package grafioschtrader.service;

import java.time.LocalDateTime;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.info.BuildProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import grafioschtrader.entities.AlgoSimulationRunLog;
import grafioschtrader.repository.AlgoSimulationRunLogJpaRepository;
import grafioschtrader.service.AlgoReplayTiming.Step;

/**
 * Writes the simulation run log: one anonymous row per replay request, the data basis for a run budget that replaces
 * the day limit. It is called after the outcome of a request is settled - the final run status committed, or the
 * request refused - and writes in a transaction of its own. Nothing it does may change that outcome, so every failure
 * is logged and swallowed.
 */
@Service
public class AlgoSimulationRunLogService {

  public static final String OUTCOME_COMPLETED = "COMPLETED";
  public static final String OUTCOME_CANCELLED = "CANCELLED";
  public static final String OUTCOME_RUN_FAILED = "RUN_FAILED";
  /** The request exceeded {@code gt.simulation.max.run.trading.days}. */
  public static final String OUTCOME_REJECTED_LIMIT = "REJECTED_LIMIT";
  /** Every replay worker was busy. */
  public static final String OUTCOME_REJECTED_BUSY = "REJECTED_BUSY";

  private static final Logger log = LoggerFactory.getLogger(AlgoSimulationRunLogService.class);

  private final AlgoSimulationRunLogJpaRepository runLogs;
  private final GlobalparametersService globalparametersService;
  private final TransactionTemplate requiresNew;
  private final String version;

  public AlgoSimulationRunLogService(AlgoSimulationRunLogJpaRepository runLogs,
      GlobalparametersService globalparametersService, PlatformTransactionManager transactionManager,
      Optional<BuildProperties> buildProperties) {
    this.runLogs = runLogs;
    this.globalparametersService = globalparametersService;
    this.requiresNew = new TransactionTemplate(transactionManager);
    this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.version = buildProperties.map(BuildProperties::getVersion).orElse(null);
  }

  /**
   * Writes the row of one request and applies the retention.
   *
   * @param measurement what the request collected
   * @param outcome     one of the {@code OUTCOME_*} constants
   */
  public void record(AlgoReplayRunMeasurement measurement, String outcome) {
    try {
      measurement.stopWorker();
      AlgoSimulationRunLog row = toRow(measurement, outcome);
      requiresNew.executeWithoutResult(_ -> {
        runLogs.save(row);
        runLogs.deleteOlderThan(
            LocalDateTime.now().minusMonths(globalparametersService.getSimulationRunLogRetentionMonths()));
      });
    } catch (RuntimeException e) {
      log.warn("Cannot write the simulation run log for outcome {}", outcome, e);
    }
  }

  private AlgoSimulationRunLog toRow(AlgoReplayRunMeasurement m, String outcome) {
    AlgoSimulationRunLog row = new AlgoSimulationRunLog();
    row.setFinishedAt(LocalDateTime.now());
    row.setOutcome(outcome);
    row.setOpeningDate(m.openingDate);
    row.setEndDate(m.endDate);
    row.setTradingDaysPlanned(m.tradingDaysPlanned);
    row.setStrategyImpls(m.strategyImpls);
    row.setInstruments(m.instruments);
    row.setCurrencies(m.currencies);
    row.setSecurityAccounts(m.securityAccounts);
    row.setCashAccounts(m.cashAccounts);
    row.setAlgoClasses(m.algoClasses);
    row.setRebalancingPerYear(m.rebalancingPerYear);
    row.setCashStandingOrders(m.cashStandingOrders);
    row.setSecurityStandingOrders(m.securityStandingOrders);
    row.setApplyTaxModels(m.applyTaxModels);
    row.setGenerateBondCoupons(m.generateBondCoupons);
    row.setCustodyModelled(m.custodyModelled);
    row.setFeeModelActive(m.feeModelActive);
    row.setOpeningWithPositions(m.openingWithPositions);
    row.setOpeningTransactions(m.openingTransactions);
    row.setMeanReversionScopes(m.meanReversionScopes);
    row.setExposureSeriesDaily(m.exposureSeriesDaily);
    row.setExposureSeriesWeekly(m.exposureSeriesWeekly);
    row.setExposureSeriesMonthly(m.exposureSeriesMonthly);
    row.setMsPrepare((int) Math.min(Integer.MAX_VALUE, m.prepareNanos / 1_000_000L));
    row.setProcessors(Runtime.getRuntime().availableProcessors());
    row.setGtVersion(version);
    if (m.workerStartNanos != 0) {
      setWorker(row, m, outcome);
    }
    return row;
  }

  /** The columns only a request that reached a worker has. */
  private void setWorker(AlgoSimulationRunLog row, AlgoReplayRunMeasurement m, String outcome) {
    AlgoReplayTiming timing = m.timing;
    row.setDurationMs(m.durationMs);
    row.setMsInit(timing.millis(Step.INIT));
    row.setOverlapped(m.overlapped.get());
    if (OUTCOME_RUN_FAILED.equals(outcome)) {
      Step failed = timing.failedStep();
      row.setFailedStep(failed == null ? null : failed.name());
    }
    if (!m.stateOpened) {
      return;
    }
    row.setMsValuation(timing.millis(Step.VALUATION));
    row.setMsRebalancing(timing.millis(Step.REBALANCING));
    row.setMsExposure(timing.millis(Step.EXPOSURE));
    row.setMsMeanReversion(timing.millis(Step.MEAN_REVERSION));
    row.setMsIncome(timing.millis(Step.INCOME));
    row.setMsFinish(timing.millis(Step.FINISH));
    row.setTradingDaysDone(m.tradingDaysDone);
    row.setTimelineDates(m.timelineDates);
    row.setSecuritiesEnd(m.securitiesEnd);
    row.setCheckpoints(m.checkpoints);
    row.setExposureChecks(m.exposureChecks);
    row.setEventsWritten(m.eventsWritten);
    row.setTransactionsBooked(m.transactionsBooked);
  }
}
