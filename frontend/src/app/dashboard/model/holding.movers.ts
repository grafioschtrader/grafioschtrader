/** The three periods a movers card offers. The codes come from the server and are translated for display. */
export type HoldingMoversBranchType = 'INTRADAY' | 'LAST_TRADING_DAY' | 'CHOSEN_DATE';

/** Which of the two orderings of a branch a table shows. */
export type HoldingMoversRanking = 'byPercentage' | 'byAmount';

/** Direction of the net position of a row. The codes come from the server and are translated for display. */
export type HoldingMoversDirection = 'LONG' | 'SHORT';

/**
 * One position within a branch: an instrument across all portfolios, or in one portfolio when the card separates them.
 * The two dates are the ones actually used; when they differ from the dates the branch names, the row covers a longer
 * span than its branch and says so through {@link substitute}.
 */
export interface HoldingMoversRow {
  idSecuritycurrency: number;
  /** Portfolio of the row when the card separates portfolios, otherwise null. */
  idPortfolio: number | null;
  portfolioName: string | null;
  name: string;
  currency: string;
  /** Split adjusted net units, negative for a short position; with the value per point for CFD and forex. */
  units: number;
  direction: HoldingMoversDirection;
  /** CFD or forex position, whose direction is always shown. */
  marginInstrument: boolean;
  price: number;
  previousPrice: number;
  /** Move in percent seen from the net position, so a falling price is a gain of a short position. */
  changePercentage: number;
  amountMC: number;
  /** Gain or loss of the open position since entry in the tenant currency, null when it cannot be determined. */
  openGainLossMC: number | null;
  /** Open gain or loss in percent of the cost basis of the open units, null when it cannot be determined. */
  openGainLossPercentage: number | null;
  usedDate: string | null;
  usedPreviousDate: string | null;
  substitute: boolean;
}

/**
 * One period of the card, with what it could rank and what it had to leave out, so a short list is never mistaken for a
 * quiet market.
 */
export interface HoldingMoversBranch {
  branch: HoldingMoversBranchType;
  date: string | null;
  previousDate: string | null;
  asOf: string | null;
  rankedCount: number;
  substituteCount: number;
  omittedCount: number;
  /** Translation key explaining an empty branch - a weekend or holiday is not a fault - or null when it has rows. */
  reasonKey: string | null;
  byPercentage: HoldingMoversRow[];
  byAmount: HoldingMoversRow[];
}

/**
 * The card payload: the currency every amount is in, the requested row count, whether a row stands for an instrument in
 * one portfolio, and the branches in display order.
 */
export interface HoldingMovers {
  currency: string;
  topN: number;
  groupByPortfolio: boolean;
  branches: HoldingMoversBranch[];
}

/**
 * Whether the direction of a row is worth showing: always for CFD and forex, otherwise only for a short position,
 * because a long position is what a reader assumes.
 */
export function showDirection(row: HoldingMoversRow): boolean {
  return row.marginInstrument || row.direction === 'SHORT';
}

/** Key that tells two rows apart, also when the same instrument appears once per portfolio. */
export function rowKey(row: HoldingMoversRow): string {
  return `${row.idSecuritycurrency}:${row.idPortfolio ?? ''}`;
}
