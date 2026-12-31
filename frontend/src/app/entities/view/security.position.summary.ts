import type { Security } from '../security';
import type { LastpriceOrigin } from '../types/lastprice.origin';
import type { DisposalCostDetail } from './disposal.cost.detail';
import type { PositionAccountUnits } from './position.account.units';

/** One security position returned by the securities reports. */
export interface SecurityPositionSummary {
  /** Target-only row without a portfolio position or transaction history in this report. */
  comparisonOnly?: boolean;
  /**
   * Allocation comparison against the selected strategy. Only the rebalancing report fills these; every other report
   * leaves them null and simply does not show the corresponding columns.
   */
  targetPercentage: number | null;
  parentDeviation: number | null;
  securityDeviationPercentage: number | null;
  /** Lower limit of the allocation range of the instrument as a share of net equity. */
  lowerPercentage: number | null;
  /** Upper limit of the allocation range of the instrument as a share of net equity. */
  upperPercentage: number | null;
  /** The instrument lies outside its allocation range, as the server decided it. */
  outsideRange: boolean;
  actualPercentage: number | null;
  deviationPercentage: number | null;
  recommendedAction: string | null;
  recommendedAmount: number | null;
  recommendedUnits: number | null;
  /** Locale independent reason token; translated for display like any other enum valued column. */
  recommendationReason: string | null;

  mainCurrency: string;
  units: number;
  /**
   * The security accounts that hold or once held the instrument. Only the reports over all portfolios of the client
   * fill it, and not for cash accounts.
   */
  accountUnits?: PositionAccountUnits[];
  splitFactorFromBaseTransaction: number;
  transactionCost: number;
  transactionCostMC: number;
  taxCost: number;
  taxCostMC: number;
  gainLossSecurity: number;
  gainLossSecurityMC: number;
  /** Part of gainLossSecurity realized by sales; with income and unrealized it adds up to gainLossSecurity. */
  realizedGainLossSecurity: number;
  realizedGainLossSecurityMC: number;
  /** Part of gainLossSecurity from dividends and accrued interest. */
  incomeGainLossSecurity: number;
  incomeGainLossSecurityMC: number;
  /** Part of gainLossSecurity of the open position: its value less its remaining cost. */
  unrealizedGainLossSecurity: number;
  unrealizedGainLossSecurityMC: number;
  /** Share of the result caused by exchange rate movement; together with gainLossSecurityMC the total in main currency. */
  gainLossCurrencyMC: number;
  valueSecurity: number;
  valueSecurityMC: number;
  /** Share of the account value in the report total; negative for a loss making margin position, null on total <= 0. */
  shareOfTotalPercentage: number | null;
  /** Dominant sector key of the position; only the grouping by dominant sector fills it. */
  sectorGroup?: string;

  /**
   * Disposal cost estimate of the hypothetical sale, only present when gt.disposal.cost.estimate is switched on and the
   * position was estimated. Amounts without MC are in the currency of the security.
   */
  disposalTransactionCost?: number;
  disposalTaxCost?: number;
  disposalFxCost?: number;
  disposalCostMC?: number;
  valueAfterDisposalMC?: number;
  /** False when a fee model, a tax model or a matching rule was missing for a part of the estimate. */
  disposalComplete?: boolean;
  disposalDetails?: DisposalCostDetail[];

  /**
   * Where the close price of this position comes from. An instrument without intraday data is valued with its newest
   * historical closing price, which may itself have been produced by filling gaps rather than traded.
   */
  closePriceOrigin: LastpriceOrigin;

  /**
   * As getter defined
   */
  security: Security;
}
