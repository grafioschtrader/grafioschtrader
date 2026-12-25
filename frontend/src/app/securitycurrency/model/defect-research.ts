import { DefectSuggestion, DefectSuggestionKind, InstrumentDefectGroup } from './instrument-defect';
import type { BankruptSecurityPreset } from '../../bankruptsecurity/component/bankrupt.security.call.param';

/**
 * The dialog in which an administrator takes over a proved event. Corresponds to backend:
 * grafioschtrader-common/src/main/java/grafioschtrader/types/DefectResearchTakeOver.java
 */
export enum DefectResearchTakeOver {
  ACTIVE_TO_DATE = 'ACTIVE_TO_DATE',
  NO_PRICE_DATA = 'NO_PRICE_DATA',
  EDIT = 'EDIT'
}

export type DefectResearchOutcome = 'ACTIONS' | 'EVENTS' | 'STILL_TRADED' | 'UNCLEAR';

/**
 * State of the researches into the cause of an instrument's defects. The latest task and the stored result are
 * independent of each other: a failed research leaves an earlier result in place.
 */
export interface DefectResearchState {
  /** State of the latest research while it waits or runs or after it failed. */
  state?: 'WAITING' | 'RUNNING' | 'FAILED';
  /** Message key of the reason of a failure. */
  messageKey?: string;
  /** Outcome of the stored result. */
  outcome?: DefectResearchOutcome;
  /** When the research of the stored result ended, UTC "yyyy-MM-dd HH:mm:ss". */
  finishedAt?: string;
}

/** Text of a source with its page in a PDF document. */
export interface DefectResearchQuotation {
  text: string;
  page?: number;
}

/** A public source that states an event, with the quotations GT has copied from it. */
export interface DefectResearchEvidence {
  url: string;
  title: string;
  retrievedAt: string;
  /** By what the source names the security; ticker and name do not identify it for certain. */
  identifiedBy: 'ISIN' | 'CUSIP' | 'NEW_NUMBER' | 'TICKER' | 'NAME';
  identifiers: DefectResearchQuotation;
  date: DefectResearchQuotation;
  terms: DefectResearchQuotation;
  /** ISIN of the newer number the source uses, only for NEW_NUMBER. */
  newIsin?: string;
}

/** An event of the security that at least one public source proves. */
export interface DefectResearchEvent {
  /** Name of a DefectResearchEvent constant. */
  event: string;
  /** "yyyy-MM-dd" */
  date: string;
  dateKind: 'LAST_TRADING_DAY' | 'EFFECTIVE' | 'APPROXIMATE';
  /** Exchange as the source names it, only for a removed trading line and an instrument that is still traded. */
  line?: string;
  /** Another place at which the instrument is still traded, as the source names it. */
  place?: string;
  evidence: DefectResearchEvidence[];
}

/** The security as a data provider lists it when it answers the ISIN with another one. No proof of anything. */
export interface OtherListing {
  /** Id of the data provider. */
  provider: string;
  isin: string;
  symbol?: string;
  name?: string;
  /** Page of the provider on the security. */
  url?: string;
}

/** A split that is recorded for the security. */
export interface RecordedSplit {
  /** "yyyy-MM-dd" */
  date: string;
  oldUnits: number;
  newUnits: number;
}

/** One finished research. */
export interface DefectResearchRun {
  finishedAt: string;
  outcome: DefectResearchOutcome;
  model: string;
  urls: string[];
  events: DefectResearchEvent[];
  droppedEvents: number;
  droppedSteps: number;
  openPoints?: string;
  /** What the model believes has happened. Nothing of it is checked. */
  explanation?: string;
  otherListing?: OtherListing;
  /** The recorded reverse split that may have replaced the ISIN, only beside otherListing. */
  reverseSplit?: RecordedSplit;
}

/** How an event can be taken over as things stand now, with the start values of the dialog. */
export interface DefectResearchTakeOverValues {
  /** Missing when nothing can be taken over. */
  kind?: DefectResearchTakeOver;
  activeToDate?: string;
  /** The end lies after the event, because later prices or bookings exist. */
  afterEvent: boolean;
  noTradingSince?: string;
  noDataSince?: string;
}

/** The stored result as `GET /api/securitycurrencydefect/{id}/research` returns it. */
export interface DefectResearchDetail {
  stockexchange: string;
  currency: string;
  /** The latest research with a result. */
  finding?: DefectResearchRun;
  /** One entry per event of the finding in the same order. */
  takeOvers: DefectResearchTakeOverValues[];
  /** A later research that settled nothing. */
  unclear?: DefectResearchRun;
}

/** An event the administrator takes over. */
export interface DefectResearchChoice {
  event: DefectResearchEvent;
  takeOver: DefectResearchTakeOverValues;
}

/** Largest length of the note of an instrument without price data. */
const NOTE_LENGTH = 120;

/** Whether a research of the instrument waits or runs. */
export function isDefectResearchPending(group: InstrumentDefectGroup | undefined): boolean {
  const state = group?.research?.state;
  return state === 'WAITING' || state === 'RUNNING';
}

/**
 * The values of an event as a suggestion of this installation, which the editor of a security writes into its form.
 *
 * @param takeOver a take-over of the kind ACTIVE_TO_DATE
 */
export function toEndSuggestion(takeOver: DefectResearchTakeOverValues): DefectSuggestion {
  return {
    kind: DefectSuggestionKind.ACTIVE_TO_DATE,
    local: true,
    field: null,
    sourceDomains: [],
    connectorId: null,
    urlExtension: null,
    productLink: null,
    securityAction: null,
    merger: null,
    activeToDate: takeOver.activeToDate ?? null
  };
}

/**
 * The start values of the dialog for an instrument without price data.
 *
 * @param idSecuritycurrency the security
 * @param choice             an event with a take-over of the kind NO_PRICE_DATA
 * @param eventText          translated name of the event, which the note starts with
 */
export function toBankruptPreset(
  idSecuritycurrency: number,
  { event, takeOver }: DefectResearchChoice,
  eventText: string
): BankruptSecurityPreset {
  return {
    idSecuritycurrency,
    noDataSince: takeOver.noDataSince ?? null,
    noTradingSince: takeOver.noTradingSince ?? null,
    note: `${eventText}: ${event.evidence[0]?.url ?? ''}`.slice(0, NOTE_LENGTH)
  };
}
