import { SimulationRunStatus } from './simulation.run';
import { SimulationInitializationMode } from './simulation.tenant';

/**
 * The latest historical replay of one simulation environment with the figures derived from it, one row of the
 * comparison of all environments of the main tenant. Mirrors the backend record
 * grafioschtrader.service.SimulationComparisonRow.
 *
 * Returns, the drawdown and the win rate are in percent already and must not be scaled again, unlike the decimal
 * ratios of SimulationRunResult. Amounts are in the currency of the environment. Every figure of the result is empty
 * for a run that did not complete.
 */
export interface SimulationComparisonRow {
  idTenant: number;
  tenantName: string;
  /** Null when the strategy hierarchy of the environment no longer exists. */
  algoTopName: string | null;
  currency: string;
  initializationMode: SimulationInitializationMode | null;
  status: SimulationRunStatus;
  openingDate: string;
  endDate: string;
  /** Length of the replayed period in years of 365.25 days. */
  years: number | null;
  startedAt: string | null;
  finishedAt: string | null;
  /** Seconds the server worked on the replay; null while it runs. */
  runSeconds: number | null;
  tradingDaysTotal: number;
  tradingDaysDone: number;
  startEquity: number | null;
  endEquity: number | null;
  investedCapital: number | null;
  /** End equity less the invested capital. */
  gain: number | null;
  totalReturn: number | null;
  annualizedReturn: number | null;
  /** Negative percentage. */
  maxDrawdown: number | null;
  maxDrawdownDurationDays: number | null;
  sharpeRatio: number | null;
  /** Annualized return divided by the absolute maximum drawdown; null without a drawdown. */
  calmarRatio: number | null;
  totalTrades: number | null;
  winningTrades: number | null;
  losingTrades: number | null;
  /** Winning round trips in percent of the winning and losing ones. */
  winRate: number | null;
  applyTaxModels: boolean;
  generateBondCoupons: boolean;
  dividendPaymentDelayDays: number | null;
  /** Space separated message keys of the conventions the figures were calculated under. */
  conventions: string | null;
  paidDividends: number | null;
  dividendReceivables: number | null;
  fxMarkupPaid: number | null;
  fxUncoveredConversions: number | null;
  failureMessage: string | null;
}
