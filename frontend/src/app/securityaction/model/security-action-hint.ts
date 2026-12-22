import { Security } from '../../entities/security';
import { SecurityActionType } from './security-action.model';

export type SecurityActionHintState = 'OPEN' | 'READY' | 'NEEDS_INPUT' | 'RECORDED' | 'DISMISSED' | 'OBSOLETE';

/** Why an administrator dismisses a hint, in the order of the menu. */
export const HINT_REASONS = ['NO_SECURITY_ACTION', 'WRONG_HINT', 'INSTRUMENT_NOT_USED'] as const;
export type SecurityActionHintReason = (typeof HINT_REASONS)[number];

/** The states of a hint that still needs a decision. */
const UNSETTLED_STATES: SecurityActionHintState[] = ['OPEN', 'READY', 'NEEDS_INPUT'];

/** One hint to a missing security action; there is at most one per instrument. */
export interface SecurityActionHintRow {
  idSecurityActionHint: number;
  idSecuritycurrency: number;
  name: string;
  tickerSymbol: string | null;
  currency: string;
  isinOld: string;
  /** ISIN a data provider redirects to; it may skip a step. */
  isinTarget: string | null;
  sources: string[];
  firstSeen: string;
  lastSeen: string;
  occurrences: number;
  state: SecurityActionHintState;
  revision: number;
  reason: SecurityActionHintReason | null;
  stillReported: boolean;
}

export interface SecurityActionHintList {
  hints: SecurityActionHintRow[];
  total: number;
  /** Number of hints that need a decision, whatever the filter. */
  unsettled: number;
}

export interface SecurityActionStepAllotment {
  isinNew: string;
  currencyNew: string;
  fromFactor: number | null;
  toFactor: number | null;
  costAllocation: number | null;
}

export interface SecurityActionStep {
  event: string;
  actionDate: string | null;
  isinOld: string;
  isinNew: string | null;
  currencyOld: string;
  currencyNew: string | null;
  fromFactor: number | null;
  toFactor: number | null;
  fractionPrice: number | null;
  cashAmount: number | null;
  allotments: SecurityActionStepAllotment[];
  origins: string[];
}

export interface SecurityActionStepView {
  key: string;
  step: SecurityActionStep;
  recorded: boolean;
  next: boolean;
}

/** The values of the next form; sources that disagree give one draft each. */
export interface SecurityActionDraft {
  stepKey: string;
  actionType: SecurityActionType;
  actionDate: string | null;
  isinNew: string | null;
  currencyNew: string | null;
  fromFactor: number | null;
  toFactor: number | null;
  fractionPrice: number | null;
  cashAmount: number | null;
  allotments: SecurityActionStepAllotment[];
  origins: string[];
  eventSplitDate: string | null;
  eventSplitFromFactor: number | null;
  eventSplitToFactor: number | null;
}

export interface SecurityActionHintDetail {
  hint: SecurityActionHintRow;
  steps: SecurityActionStepView[];
  questions: string[];
  recorded: SecurityActionStep[];
  drafts: SecurityActionDraft[];
}

/** Opens the create dialog for a hint: with the draft of the next step, or without one to complete it by hand. */
export interface HintPrefill {
  securityOld: Security;
  detail: SecurityActionHintDetail;
}

/** The hint a recording settles; the server refuses it when the hint has changed since. */
export interface HintReference {
  hintId: number;
  hintRevision: number;
  /** Null when the values were entered by hand. */
  hintStep: string | null;
}

export function isUnsettled(hint: SecurityActionHintRow): boolean {
  return UNSETTLED_STATES.includes(hint.state);
}

/** The label of the event of a step; the actions GT records share their labels with the dialogs. */
export function eventKey(event: string): string {
  return event === 'REVERSE_SPLIT' || event === 'NAME_CHANGE' ? 'HINT_STEP_' + event : event;
}

/** The values of a form that a proposal can fill in, each with its label. */
export const PROPOSED_FIELDS: Record<string, string> = {
  actionDate: 'ACTION_DATE',
  isinNew: 'ISIN_NEW',
  successorCurrency: 'SUCCESSOR_CURRENCY',
  cashAmount: 'CASH_AMOUNT',
  fromFactor: 'FROM_FACTOR',
  toFactor: 'TO_FACTOR',
  fractionPrice: 'FRACTION_PRICE'
};

/**
 * Names the values the user has changed compared with a proposal.
 *
 * @param proposed the proposed values, dates as "yyyy-MM-dd"
 * @param entered the values of the form in the same notation
 * @returns the label keys of the changed fields, in the order of the form
 */
export function changedFields(proposed: Record<string, unknown>, entered: Record<string, unknown>): string[] {
  return Object.keys(PROPOSED_FIELDS)
    .filter((field) => (proposed[field] || null) !== (entered[field] || null))
    .map((field) => PROPOSED_FIELDS[field]);
}
