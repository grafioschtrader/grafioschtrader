import { AlgoTop } from './algo.top';
import { AlgoAssetclass } from './algo.assetclass';

/**
 * Definition, progress and result of one historical replay of a simulation environment.
 *
 * There is at most one per environment: a repeat run restores the recorded opening state and replaces this record
 * rather than adding a second one. Every metric is optional because only a completed run has any; a cancelled, failed
 * or interrupted run leaves them empty on purpose, so that a partial replay cannot be read as a finished one.
 */
export interface SimulationRunResult {
  applyTaxModels?: boolean;
  generateBondCoupons?: boolean;
  taxIncomeSummaryJson?: string | null;
  inputAssumptionsJson?: string | null;
  idSimulationResult: number;
  idAlgoTop: number;
  openingDate: string;
  endDate: string;
  status: SimulationRunStatus;
  startedAt: string;
  finishedAt?: string | null;
  tradingDaysTotal: number;
  tradingDaysDone: number;
  /** Space separated message keys of the assumptions the figures were calculated under. */
  conventions: string;
  totalReturn?: number | null;
  annualizedReturn?: number | null;
  maxDrawdown?: number | null;
  /** Calendar days of the longest phase below a previous equity high, including one still open on the end date. */
  maxDrawdownDurationDays?: number | null;
  sharpeRatio?: number | null;
  totalTrades?: number | null;
  winningTrades?: number | null;
  losingTrades?: number | null;
  failureMessage?: string | null;
  dividendPaymentDelayDays?: number | null;
  /** Gross payments in tenant currency, using payment-date FX. */
  paidDividends?: number | null;
  fxMarkupPaid?: number | null;
  fxUncoveredConversions?: number | null;
  /** Unpaid entitlements in tenant currency at the end date. */
  dividendReceivables?: number | null;
}

/**
 * One point of the equity curve of a completed replay: a day whose closing state could be valued completely.
 */
export interface SimulationRunEquityPoint {
  /** The valued day in 'YYYY-MM-DD', the opening date for the first point. */
  date: string;
  /** Closing equity of the environment, in its currency. */
  equity: number;
  /**
   * Equity of the first point plus all deposits and withdrawals booked since. The distance to the equity is what the
   * run earned, so a deposit raises both lines and does not appear as a gain.
   */
  investedCapital: number;
}

/**
 * What the latest replay of an environment was based on. Both parts are frozen when the run is submitted, so later
 * edits of the shared strategy hierarchy change neither.
 */
export interface SimulationRunSettings {
  /** The hierarchy at submit time in the shape of the hierarchy view; empty for a run submitted before it was kept. */
  hierarchy?: { algoTop: AlgoTop; algoAssetclassList: AlgoAssetclass[] } | null;
  /** Weights the replay allocated with, keyed by hierarchy node id. */
  allocation?: SimulationRunAllocation | null;
  submittedAt: string;
}

/**
 * Original and effective weights of a replay. They differ where instruments were excluded from trading and their weight
 * was redistributed within their class.
 */
export interface SimulationRunAllocation {
  topId: number;
  topPercentage: number;
  originalClasses: { [idAlgoAssetclass: number]: number };
  originalMembers: { [idAlgoSecurity: number]: number };
  classes: { [idAlgoAssetclass: number]: number };
  members: { [idAlgoSecurity: number]: number };
  /** Explicit lower limit of the AlgoTop the replay worked with; absent when derived. */
  topLowerPercentage?: number | null;
  /** Explicit upper limit of the AlgoTop the replay worked with; absent when derived. */
  topUpperPercentage?: number | null;
  /** Explicit lower limits of the classes; a class without an entry used a derived limit. */
  classLower?: { [idAlgoAssetclass: number]: number };
  classUpper?: { [idAlgoAssetclass: number]: number };
  /** Explicit lower limits of the instruments; an instrument without an entry used a derived limit. */
  memberLower?: { [idAlgoSecurity: number]: number };
  memberUpper?: { [idAlgoSecurity: number]: number };
}

export interface SimulationFailureMessage {
  key: string;
  detail?: string;
}

/** Separates a translatable replay error key from its optional diagnostic, including legacy persisted failures. */
export function splitSimulationFailureMessage(failureMessage?: string | null): SimulationFailureMessage | undefined {
  if (!failureMessage) {
    return undefined;
  }
  const separator = failureMessage.indexOf(':');
  if (separator < 0) {
    return { key: failureMessage };
  }
  const detail = failureMessage.substring(separator + 1).trim();
  return {
    key: failureMessage.substring(0, separator).trim(),
    detail: detail && detail !== 'null' ? detail : undefined
  };
}

/**
 * Lifecycle of a historical replay.
 *
 * Corresponds to backend: grafioschtrader-common/src/main/java/grafioschtrader/types/AlgoSimulationRunStatus.java
 */
export enum SimulationRunStatus {
  RUNNING = 'RUNNING',
  COMPLETED = 'COMPLETED',
  CANCELLED = 'CANCELLED',
  RUN_FAILED = 'RUN_FAILED',
  INTERRUPTED = 'INTERRUPTED'
}

/**
 * What one row of the audit trail records.
 *
 * Corresponds to backend: grafioschtrader-common/src/main/java/grafioschtrader/types/AlgoEventType.java
 */
export enum AlgoEventType {
  CUSTODY_FEE = 'CUSTODY_FEE',
  CUSTODY_CREDIT = 'CUSTODY_CREDIT',
  OVERDRAFT_INTEREST = 'OVERDRAFT_INTEREST',
  RUN_START = 'RUN_START',
  OPENING_EXCLUDED_CLOSE = 'OPENING_EXCLUDED_CLOSE',
  ALLOCATION_PLAN = 'ALLOCATION_PLAN',
  ALLOCATION_FILL = 'ALLOCATION_FILL',
  DECISION = 'DECISION',
  FILL = 'FILL',
  BLOCKED = 'BLOCKED',
  UNAVAILABLE = 'UNAVAILABLE',
  REBALANCE_PLAN = 'REBALANCE_PLAN',
  REBALANCE_FILL = 'REBALANCE_FILL',
  FUNDING_TRANSFER = 'FUNDING_TRANSFER',
  CASH_STANDING_ORDER = 'CASH_STANDING_ORDER',
  SECURITY_STANDING_ORDER = 'SECURITY_STANDING_ORDER',
  DIVIDEND_ENTITLEMENT = 'DIVIDEND_ENTITLEMENT',
  DIVIDEND_PAYMENT = 'DIVIDEND_PAYMENT',
  MATURITY_REDEMPTION = 'MATURITY_REDEMPTION',
  TERMINAL_CLOSE = 'TERMINAL_CLOSE',
  SECURITY_ACTION = 'SECURITY_ACTION',
  RUN_END = 'RUN_END'
}

/**
 * A bounded part of the audit trail around an anchor day, newest day first. A long run writes far more entries than one
 * response can carry, so the total tells how much of the trail the window covers.
 */
export interface SimulationRunEventWindow {
  events: SimulationRunEvent[];
  totalElements: number;
}

/** One decision, execution, refusal or unavailable outcome of a replay, on the closing day it belongs to. */
export interface SimulationRunEvent {
  idAlgoEvent: number;
  idAlgoStrategy?: number;
  idSecuritycurrency?: number;
  eventDate: string;
  eventType: AlgoEventType;
  rationale?: string;
  units?: number;
  price?: number;
  amount?: number;
  currency?: string;
  details?: string;
}
