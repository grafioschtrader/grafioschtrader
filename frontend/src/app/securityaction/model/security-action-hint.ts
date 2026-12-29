import { Security } from '../../entities/security';
import type { RecordedSplit } from '../../securitycurrency/model/defect-research';
import { SecurityActionPrefill, SecurityActionType, SpinOffTaxTreatmentDe } from './security-action.model';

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
  /** The latest research while it runs or after it failed. */
  research: SecurityActionResearchRun | null;
  /** Outcome of the latest finished research; it stays when a later one fails. */
  researchOutcome: SecurityActionResearch['outcome'] | null;
  /** The latest recording in the background while it runs or after it failed. */
  recording: SecurityActionHintRecording | null;
  /** Date of a recorded spin-off that has to be deleted before the next ISIN change can be recorded. */
  blockingSpinOff: string | null;
  /** True when what is recorded contradicts the reports; the hint then shows a plan and no next step. */
  needsResolution: boolean;
}

/** A step of the plan that resolves a contradiction; kind and actor are text keys. */
export interface HintResolutionStep {
  kind: string;
  actor: string;
  done: boolean;
  /** Finished and all actions of a step that has several, null for a step without. */
  completed: number | null;
  total: number | null;
  /** Clients that still have to act, null when the step is not up to them. */
  clients: number | null;
  simulations: number | null;
  /** Applications that cannot be reversed at the moment. */
  obstacles: number | null;
  /** The actions that are still open in this step. */
  actions: SecurityActionStep[];
}

/** How a contradiction between recorded and reported actions is resolved, calculated on every request. */
export interface HintResolution {
  hint: SecurityActionHintRow;
  questions: string[];
  recorded: SecurityActionStep[];
  reported: SecurityActionStep[];
  steps: HintResolutionStep[];
}

/** A recording in the background that has not succeeded; a successful one has settled the hint. */
export interface SecurityActionHintRecording {
  state: 'WAITING' | 'RUNNING' | 'FAILED';
  /** Message key of the reason of a failure. */
  messageKey: string | null;
}

/** A hint whose next step can be recorded without a form. */
export interface RecordableHint {
  hint: SecurityActionHintRow;
  /** The next step and the known ones that follow it without a gap. */
  steps: RecordableStep[];
}

/** One step with whom it concerns, as numbers without names. */
export interface RecordableStep {
  draft: SecurityActionDraft;
  isinOld: string;
  currencyOld: string;
  /** Tenants that held the security on the day before. */
  holders: number;
  /** Tenants that have to apply an ISIN change; null for another action. */
  concerned: number | null;
  /** True while the numbers are derived from a predecessor, because the steps before are not recorded yet. */
  provisional: boolean;
  /** Day of the latest delivered price when the old security ends although it was delivered after the action date. */
  deliveredAfter: string | null;
}

/** A hint chosen for recording, as the administrator has seen it. */
export interface HintRecordRequest {
  idHint: number;
  revision: number;
  stepKey: string;
  /** Number of consecutive steps to record, from this step on. */
  steps: number;
  /** The tax treatment of every target of the chosen spin-offs. */
  taxes: HintTaxChoice[];
}

/** The German tax treatment chosen for one target of a spin-off. */
export interface HintTaxChoice {
  stepKey: string;
  isinNew: string;
  currencyNew: string;
  /** Null as long as nothing is chosen; the step cannot be recorded then. */
  taxTreatmentDe: SpinOffTaxTreatmentDe | null;
  costAllocationDe: number | null;
}

/** One step of a hint in the dialog that records several of them. */
export interface HintChainStep {
  idHint: number;
  /** Position in the chain, 0 for the next step of the hint. */
  position: number;
}

/** Numbers of steps. */
export interface HintRecordStart {
  started: number;
  /** Those of hints that have changed in the meantime and were left out. */
  changed: number;
}

/** A research that is not finished; a finished one has left its outcome in the hint. */
export interface SecurityActionResearchRun {
  state: 'WAITING' | 'RUNNING' | 'FAILED';
  /** Message key of the reason of a failure. */
  messageKey: string | null;
}

/** What a research costs and passes on, shown before it is started. */
export interface SecurityActionResearchOffer {
  possible: boolean;
  reasonKey: string | null;
  providers: string[];
  payingTenant: string | null;
  maxModelCalls: number;
  maxSearches: number;
  /** Label keys of the values that go to the search service. */
  searchFields: string[];
  /** Label keys of the values that go to the language model in addition. */
  modelFields: string[];
}

/** Outcome of the latest finished research of a hint. */
export interface SecurityActionResearch {
  outcome: 'ACTIONS' | 'NO_ACTION' | 'UNCLEAR';
  finishedAt: string;
  /** Missing when the notices of Nasdaq sufficed and no language model was asked. */
  model?: string;
  urls: string[];
  /** Steps of the language model that no source has proved. */
  droppedSteps: number;
  openPoints?: string;
}

/** A public source of a step with the quotations GT has copied from it. */
export interface SecurityActionEvidence {
  url: string;
  title: string;
  retrievedAt: string;
  /** Page of a PDF document. */
  page?: number;
  identifiers: string;
  date?: string;
  terms?: string;
  fractionsInCash: boolean;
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

/** A target in the form of a spin-off, with the tax treatment its sources agree on. */
export interface SecurityActionDraftAllotment extends SecurityActionStepAllotment {
  taxTreatmentDe: SpinOffTaxTreatmentDe | null;
  costAllocationDe: number | null;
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
  evidence?: SecurityActionEvidence[];
  /** Name of the successor of a merger as long as its ISIN is unknown. */
  successorName?: string;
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
  allotments: SecurityActionDraftAllotment[];
  origins: string[];
  evidence?: SecurityActionEvidence[];
  eventSplitDate: string | null;
  eventSplitFromFactor: number | null;
  eventSplitToFactor: number | null;
}

/** A split that keeps the ISIN as the next step; it is entered in the security dialog and is no security action. */
export interface SecurityActionSplitDraft {
  stepKey: string;
  event: string;
  splitDate: string;
  fromFactor: number;
  toFactor: number;
  evidence?: SecurityActionEvidence[];
}

export interface SecurityActionHintDetail {
  hint: SecurityActionHintRow;
  steps: SecurityActionStepView[];
  questions: string[];
  recorded: SecurityActionStep[];
  drafts: SecurityActionDraft[];
  /** One entry per variant when the next step is a split with date and ratio that the security can have. */
  splitDrafts: SecurityActionSplitDraft[];
  research: SecurityActionResearch | null;
  /** The recorded split that has probably replaced the ISIN; null when the hint has another reason or knows a step. */
  reverseSplit: RecordedSplit | null;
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

/** True while a research of the hint waits for its turn or runs. */
export function isResearching(hint: SecurityActionHintRow): boolean {
  return hint.research != null && hint.research.state !== 'FAILED';
}

/** True while a recording of the hint waits for its turn or runs. */
export function isRecording(hint: SecurityActionHintRow): boolean {
  return hint.recording != null && hint.recording.state !== 'FAILED';
}

/**
 * Extends a choice of steps so that no chain has a gap, because a step can only be recorded after the one before
 * it. Ticking a step takes the earlier ones of its chain with it, clearing one also clears the later ones.
 *
 * @param rows all steps that can be chosen
 * @param before the choice before the click, without gaps
 * @param after the choice after the click
 * @returns the rows that are chosen, without gaps
 */
export function completeChains<T extends HintChainStep>(rows: T[], before: T[], after: T[]): T[] {
  const cleared = before.filter((row) => !after.includes(row));
  return rows.filter((row) => {
    const sameChain = (other: T): boolean => other.idHint === row.idHint;
    const clearedHere = cleared.filter(sameChain);
    return clearedHere.length
      ? before.includes(row) && clearedHere.every((other) => other.position > row.position)
      : after.some((other) => sameChain(other) && other.position >= row.position);
  });
}

/** The tax treatments of the targets of a spin-off before the administrator has chosen any. */
export function taxesOf(draft: Pick<SecurityActionDraft, 'stepKey' | 'allotments'>): HintTaxChoice[] {
  return draft.allotments.map(({ isinNew, currencyNew, taxTreatmentDe, costAllocationDe }) => ({
    stepKey: draft.stepKey,
    isinNew,
    currencyNew,
    taxTreatmentDe,
    costAllocationDe
  }));
}

/**
 * Chooses the tax treatment of a target. The share the sources state belongs to their treatment and is dropped with it.
 *
 * @param stated the treatment the sources agree on
 * @param treatment the chosen one
 * @returns the choice for the server
 */
export function chooseTax(stated: HintTaxChoice, treatment: SpinOffTaxTreatmentDe): HintTaxChoice {
  return {
    ...stated,
    taxTreatmentDe: treatment,
    costAllocationDe: treatment === stated.taxTreatmentDe ? stated.costAllocationDe : null
  };
}

/** Who states the values of a draft: the GTNet peers and the publishers of the public sources. */
export function statedBy(draft: Pick<SecurityActionDraft, 'origins' | 'evidence'>): string {
  return [...new Set([...draft.origins, ...(draft.evidence ?? []).map((source) => hostOf(source.url))])].join(', ');
}

/** The host of an address, by which a user recognizes the publisher. */
export function hostOf(url: string): string {
  return URL.canParse(url) ? new URL(url).hostname : url;
}

/**
 * The ratios of a step for a sentence that names the old and the new units.
 *
 * @param step a step or the draft of the form
 * @returns the ratio of the step, or that of every target of a spin-off with its ISIN
 */
export function statedRatios(
  step: Pick<SecurityActionStep, 'fromFactor' | 'toFactor' | 'allotments'>
): { isin: string | null; from: number; to: number }[] {
  return [
    { isin: null, from: step.fromFactor, to: step.toFactor },
    ...step.allotments.map((target) => ({ isin: target.isinNew, from: target.fromFactor, to: target.toFactor }))
  ].filter(
    (ratio): ratio is { isin: string | null; from: number; to: number } => ratio.from != null && ratio.to != null
  );
}

/** True for a split that keeps the ISIN. */
export function isSplitEvent(event: string): boolean {
  return event === 'SPLIT' || event === 'REVERSE_SPLIT';
}

/**
 * Tells whether a hint continues with a split, for which the security dialog is the form.
 *
 * @param prefill what a dialog is opened with
 * @returns the hint if its next step is a split, otherwise null
 */
export function splitHintOf(prefill: SecurityActionPrefill): HintPrefill | null {
  return 'detail' in prefill && prefill.detail.steps.some((view) => view.next && isSplitEvent(view.step.event))
    ? prefill
    : null;
}

/** Identifies the next step of a hint, undefined when it has none. */
export function nextStepKey(detail: SecurityActionHintDetail): string | undefined {
  return detail.steps.find((view) => view.next)?.key;
}

/** The instruments a step delivers with their ratios and the cash amount, for example "CH0012345678 CHF (8:1)". */
export function deliveredBy(step: SecurityActionStep, formatCash: (step: SecurityActionStep) => string): string {
  const ratio = (t: { fromFactor: number | null; toFactor: number | null }): string =>
    t.fromFactor == null || t.toFactor == null ? '' : ` (${t.fromFactor}:${t.toFactor})`;
  const delivered = [step, ...step.allotments]
    .filter((t) => t.isinNew)
    .map((t) => [t.isinNew, t.currencyNew].filter(Boolean).join(' ') + ratio(t));
  if (step.successorName) {
    delivered.push(step.successorName + ratio(step));
  }
  if (step.cashAmount != null) {
    delivered.push(formatCash(step) + ' ' + step.currencyOld);
  }
  return delivered.length ? delivered.join(' + ') : ratio(step).trim();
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
