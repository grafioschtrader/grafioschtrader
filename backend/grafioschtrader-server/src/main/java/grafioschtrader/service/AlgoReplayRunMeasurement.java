package grafioschtrader.service;

import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Everything the simulation run log records about one replay request: its start profile, known before the first replay
 * day, and its measured outcome. One instance follows the request from {@code submit} through the worker; the worker
 * thread alone writes the outcome fields, except {@link #overlapped}, which another worker may set.
 *
 * <p>
 * A field left null is not known for the outcome the request reached. A later run budget may only use the profile
 * fields as inputs; the outcome fields explain a deviation afterwards.
 * </p>
 */
public class AlgoReplayRunMeasurement {

  // Start profile, from the request and prepare
  LocalDate openingDate;
  LocalDate endDate;
  Integer tradingDaysPlanned;
  String strategyImpls;
  Integer instruments;
  Integer currencies;
  Integer securityAccounts;
  Integer cashAccounts;
  Integer algoClasses;
  Integer rebalancingPerYear;
  Integer cashStandingOrders;
  Integer securityStandingOrders;
  Boolean applyTaxModels;
  Boolean generateBondCoupons;
  Boolean custodyModelled;
  Boolean feeModelActive;
  /** Set by prepare right before it refuses the request for exceeding the day limit. */
  boolean rejectedByLimit;

  // Start profile, derived by the worker before the first replay day
  Boolean openingWithPositions;
  Integer openingTransactions;
  Integer meanReversionScopes;
  Integer exposureSeriesDaily;
  Integer exposureSeriesWeekly;
  Integer exposureSeriesMonthly;

  // Measured outcome
  long prepareNanos;
  /** {@link System#nanoTime()} on entering the worker, 0 when no worker ran. */
  long workerStartNanos;
  /** Worker duration frozen before the row is written, null when no worker ran. */
  Long durationMs;
  /** Whether the worker built its replay state, which is when the counters below start to mean something. */
  boolean stateOpened;
  Integer tradingDaysDone;
  Integer securitiesEnd;
  int timelineDates;
  int checkpoints;
  int exposureChecks;
  int eventsWritten;
  int transactionsBooked;
  final AlgoReplayTiming timing = new AlgoReplayTiming();
  final AtomicBoolean overlapped = new AtomicBoolean();

  /** Freezes the worker duration; called once, before the row is written. */
  void stopWorker() {
    if (workerStartNanos != 0 && durationMs == null) {
      durationMs = (System.nanoTime() - workerStartNanos) / 1_000_000L;
    }
  }
}
