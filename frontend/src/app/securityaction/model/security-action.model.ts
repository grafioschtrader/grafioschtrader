import type { DefectSuggestion } from '../../securitycurrency/model/instrument-defect';
import { Security } from '../../entities/security';

export type SecurityActionType = 'ISIN_CHANGE' | 'SPIN_OFF';
export type SpinOffTaxTreatmentDe = 'UNDETERMINED' | 'COST_SPLIT' | 'TAXABLE_DISTRIBUTION' | 'ZERO_COST_BASIS';
export type SpinOffDecision = 'BOOK' | 'SKIP';
export type SpinOffHistoryBasis = 'UNDETERMINED' | 'UNADJUSTED' | 'ADJUSTED';
export type SpinOffHistoryBasisOrigin = 'REFERENCE' | 'STEP' | 'ADMINISTRATOR';
/** Setting of the history basis in the edit dialog; AUTOMATIC returns the decision to the parent refresh. */
export type SpinOffHistoryBasisSetting = 'AUTOMATIC' | 'UNADJUSTED' | 'ADJUSTED';

/**
 * The target of an allotment that the server looks up by its ISIN when the spin-off is saved. Only the trading currency
 * is sent; a complete instrument would carry nulls the server cannot map onto its primitive fields.
 */
export interface SpinOffLookupTarget {
  currency: string | null;
}

/**
 * One target security of a spin-off: a saved instrument, or, in a request, an ISIN with a lookup target that holds the
 * trading currency.
 */
export interface SpinOffAllotment {
  idSecurityActionAllotment: number | null;
  securityNew: Security | SpinOffLookupTarget | null;
  isinNew: string | null;
  fromFactor: number | null;
  toFactor: number | null;
  /** Economic share of the parent's cost, strictly between 0 and 1 */
  costAllocation: number | null;
  costAllocationSource: string | null;
  taxTreatmentDe: SpinOffTaxTreatmentDe | null;
  /** German share when it differs from the economic one */
  costAllocationDe: number | null;
}

/** The saved instrument of an allotment, null while its target is only to be looked up. */
export function savedTarget(allotment: SpinOffAllotment): Security | null {
  const target = allotment.securityNew;
  return target != null && 'idSecuritycurrency' in target && target.idSecuritycurrency != null ? target : null;
}

export interface SecurityAction {
  idSecurityAction: number | null;
  actionType: SecurityActionType;
  securityOld: Security | null;
  /** Successor of an ISIN change; null for a spin-off */
  securityNew: Security | null;
  isinOld: string | null;
  /** ISIN of the successor of an ISIN change; null for a spin-off */
  isinNew: string | null;
  actionDate: string;
  note: string | null;
  /** Split ratio of an ISIN change; null for a spin-off, whose ratios are on the allotments */
  fromFactor: number | null;
  toFactor: number | null;
  /**
   * Price per unit of the successor at which a fund merger settles the fractional units in cash; null delivers the
   * fractions. Only an ISIN change carries it.
   */
  fractionPrice?: number | null;
  /**
   * Set by the server in the answer to creating an ISIN change: a tenant holds the old security on the action date,
   * but no price for the sale and purchase pair exists, so applying it would fail.
   */
  pairPriceMissing?: boolean;
  /** Targets of a spin-off, one to ten; empty for an ISIN change */
  allotments: SpinOffAllotment[];
  /** Factor of the split the split connector reports on the action date, which GT drops; written by the server */
  providerSplitFactor?: number | null;
  historyBasis?: SpinOffHistoryBasis | null;
  historyFactor?: number | null;
  historyBasisOrigin?: SpinOffHistoryBasisOrigin | null;
  historyConnector?: string | null;
  historyUrlExtend?: string | null;
  historyBasisApplied?: boolean;
  affectedCount: number;
  appliedCount: number;
  createdBy: number | null;
  creationTime: string | null;
}

export interface SpinOffAllocationTarget {
  idSecurityNew: number;
  fromFactor: number;
  toFactor: number;
}

export interface SpinOffAllocationRequest {
  idSecurityOld: number;
  actionDate: string;
  targets: SpinOffAllocationTarget[];
}

export interface SpinOffAllocationTargetProposal {
  idSecurityNew: number;
  childClose: number | null;
  fxChildToParent: number | null;
  proposedAllocation: number | null;
}

/** Market-value allocation of every target from the first common closing-price day, null values without one. */
export interface SpinOffAllocationProposal {
  priceDate: string | null;
  parentClose: number | null;
  targets: SpinOffAllocationTargetProposal[];
}

/** One split the split connector reports around the action date of a spin-off. */
export interface SpinOffProviderSplit {
  splitDate: string;
  fromFactor: number;
  toFactor: number;
  factor: number;
  /** True when GT drops the split because a spin-off is recorded on its date */
  dropped: boolean;
}

/** Price step of a series on the action date of a spin-off. */
export interface SpinOffPriceStep {
  x: number;
  mAdj: number;
  mRaw: number | null;
}

/** Provider splits and history basis of a spin-off parent around an action date. */
export interface SpinOffProviderSplits {
  splits: SpinOffProviderSplit[];
  splitsUnavailable: boolean;
  providerSplitFactor: number | null;
  spinOffFactor: number | null;
  historySourceIsSplitSource: boolean;
  historyBasis: SpinOffHistoryBasis | null;
  historyFactor: number | null;
  historyBasisOrigin: SpinOffHistoryBasisOrigin | null;
  historyConnector: string | null;
  historyUrlExtend: string | null;
  currentSource: boolean;
  storedStep: SpinOffPriceStep | null;
  deliveredStep: SpinOffPriceStep | null;
}

export interface SecurityActionApplication {
  idSecurityActionApp: number;
  securityAction: SecurityAction;
  /** System sale of an ISIN change; null for a spin-off */
  idTransactionSell: number | null;
  idTransactionBuy: number | null;
  appliedTime: string;
  reversed: boolean;
  bookedAccounts?: number;
  skippedAccounts?: number;
  /** Securities accounts in which the ISIN change had already been carried out; only set when applying it */
  alreadyPerformedCount?: number;
  /** Price of one old unit at which the pair was booked; only set when applying it and a pair was booked */
  pairPrice?: number | null;
  /** Where the price of the pair comes from */
  pairPriceSource?: IsinChangePriceSource | null;
  /** Date of the closing price the pair was priced with; null for the exchange value of the fraction price */
  pairPriceDate?: string | null;
}

/**
 * Source of the price of the sale and purchase pair of an ISIN change, tried in this order.
 * Values of the backend enum IsinChangePriceSource.
 */
export type IsinChangePriceSource = 'CLOSE_ON_ACTION_DATE' | 'FRACTION_EXCHANGE_VALUE' | 'LAST_CLOSE_BEFORE';

/** Tax withheld on the allotment of one target, in the currency of the cash account. */
export interface SpinOffWithholding {
  idSecuritycurrency: number;
  taxAmount: number;
}

export interface SpinOffAccountDecision {
  idSecurityaccount: number;
  decision: SpinOffDecision;
  withholdings: SpinOffWithholding[];
}

export interface SpinOffApplyRequest {
  planVersion: string;
  decisions: SpinOffAccountDecision[];
}

export interface SpinOffCandidate {
  idTransaction: number;
  transactionTime: string;
  idSecuritycurrency: number;
  type: string;
  units: number | null;
  quotation: number | null;
}

/** One target of the preview with the price its legs use. */
export interface SpinOffPreviewTarget {
  idSecuritycurrency: number;
  isin: string;
  name: string;
  currency: string;
  fromFactor: number;
  toFactor: number;
  priceDate: string;
  close: number;
  fxToParent: number;
  costAllocation: number;
  taxTreatmentDe: SpinOffTaxTreatmentDe;
}

/** One target in one securities account. */
export interface SpinOffPreviewAccountTarget {
  idSecuritycurrency: number;
  units: number;
  fraction: number;
  rate: number;
  amount: number;
  roundingDiff: number | null;
  recorded: boolean;
  candidates: SpinOffCandidate[];
}

export interface SpinOffPreviewAccount {
  idSecurityaccount: number;
  accountName: string;
  cashCurrency: string;
  parentUnits: number;
  parentRate: number;
  saleAmount: number;
  repurchaseAmount: number;
  targets: SpinOffPreviewAccountTarget[];
  parentCandidates: SpinOffCandidate[];
  decision: SpinOffDecision;
}

export interface SpinOffPreview {
  actionDate: string;
  parentClose: number;
  parentCurrency: string;
  planVersion: string;
  targets: SpinOffPreviewTarget[];
  accounts: SpinOffPreviewAccount[];
}

/** A child booking of the tenant's applied spin-off with the tax withheld on it. */
export interface SpinOffWithholdingRow {
  idTransaction: number;
  securityName: string;
  isin: string;
  accountName: string;
  cashCurrency: string;
  taxAmount: number;
  distribution: boolean;
}

export interface SecurityTransfer {
  idSecurityTransfer: number;
  security: Security;
  idSecurityaccountSource: number;
  idSecurityaccountTarget: number;
  transferDate: string;
  units: number;
  quotation: number;
  idTransactionSell: number;
  idTransactionBuy: number;
  note: string;
  creationTime: string;
  reversible: boolean;
}

export interface SecurityActionTreeData {
  systemActions: SecurityAction[];
  appliedByCurrentTenant: { [key: number]: SecurityActionApplication };
  clientTransfers: SecurityTransfer[];
  /**
   * IDs of the system actions that concern the current tenant. A user who is not an administrator receives only these
   * actions in systemActions.
   */
  affectedByCurrentTenant: number[];
}

/**
 * A security action another GTNet instance recorded, adopted from the instrument defects tab: the create dialog opens
 * with it instead of empty. The old or parent security is the local one the defect belongs to.
 */
export interface SecurityActionPrefill {
  securityOld: Security;
  suggestion: DefectSuggestion;
}
