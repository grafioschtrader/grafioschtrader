/**
 * One row of the simulation run log as the backend serves it: the start profile of a replay request and its measured
 * outcome. A null value means the figure is not known for the outcome of the request, never zero. Mirrors the JSON of
 * the backend entity AlgoSimulationRunLog.
 */
export interface AlgoSimulationRunLog {
  idRunLog: number;
  finishedAt: string;
  outcome: string;
  openingDate: string;
  endDate: string;
  tradingDaysPlanned: number;
  strategyImpls: string | null;
  instruments: number | null;
  currencies: number | null;
  securityAccounts: number | null;
  cashAccounts: number | null;
  algoClasses: number | null;
  rebalancingPerYear: number | null;
  cashStandingOrders: number | null;
  securityStandingOrders: number | null;
  applyTaxModels: boolean | null;
  generateBondCoupons: boolean | null;
  custodyModelled: boolean | null;
  feeModelActive: boolean | null;
  openingWithPositions: boolean | null;
  openingTransactions: number | null;
  meanReversionScopes: number | null;
  exposureSeriesDaily: number | null;
  exposureSeriesWeekly: number | null;
  exposureSeriesMonthly: number | null;
  msPrepare: number;
  durationMs: number | null;
  msInit: number | null;
  msValuation: number | null;
  msRebalancing: number | null;
  msExposure: number | null;
  msMeanReversion: number | null;
  msIncome: number | null;
  msFinish: number | null;
  failedStep: string | null;
  tradingDaysDone: number | null;
  timelineDates: number | null;
  securitiesEnd: number | null;
  checkpoints: number | null;
  exposureChecks: number | null;
  eventsWritten: number | null;
  transactionsBooked: number | null;
  processors: number;
  overlapped: boolean | null;
  gtVersion: string | null;
}

/** A row of the log with the two figures the table derives from it. */
export interface AlgoSimulationRunLogRow extends AlgoSimulationRunLog {
  /** Worker time per evaluated trading day, null when either is unknown or no trading day was evaluated. */
  msPerTradingDay: number | null;
  /** Worker time no step accounts for, null when the worker time or a step is unknown. */
  msOther: number | null;
}

/** Derives the two computed columns of a log row. */
export function toRunLogRow(log: AlgoSimulationRunLog): AlgoSimulationRunLogRow {
  const steps = [
    log.msInit,
    log.msValuation,
    log.msRebalancing,
    log.msExposure,
    log.msMeanReversion,
    log.msIncome,
    log.msFinish
  ];
  const stepsKnown = steps.every((ms) => ms != null);
  return {
    ...log,
    msPerTradingDay:
      log.durationMs != null && log.tradingDaysDone
        ? Math.round((log.durationMs / log.tradingDaysDone) * 10) / 10
        : null,
    msOther:
      log.durationMs != null && stepsKnown
        ? log.durationMs - steps.reduce<number>((sum, ms) => sum + (ms ?? 0), 0)
        : null
  };
}
