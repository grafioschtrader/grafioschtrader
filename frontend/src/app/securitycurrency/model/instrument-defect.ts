import type { DefectResearchState } from './defect-research';
import type { SecurityActionType, SpinOffTaxTreatmentDe } from '../../securityaction/model/security-action.model';
/**
 * Defects of instruments as `GET /api/securitycurrencydefect` returns them.
 *
 * Shape of the backend DTOs InstrumentDefectList, InstrumentDefectGroup and InstrumentDefect.
 */
/**
 * Whether the user may delete a defective security, which is only offered when nothing but watchlists refers to it,
 * and from how many watchlists the deletion would remove it.
 */
export interface InstrumentDeletionCheck {
  deletable: boolean;
  /** Watchlists of all tenants that contain the security */
  watchlistCount: number;
  /** Those of them that belong to other tenants */
  otherTenantWatchlistCount: number;
}

export interface InstrumentDefectList {
  /** Instruments with at least one defect, ordered by name. */
  groups: InstrumentDefectGroup[];
}

/** An instrument with its defects. An empty defect list means that the instrument has been repaired. */
export interface InstrumentDefectGroup {
  idSecuritycurrency: number;
  /** 'S' for a security, 'C' for a currency pair. */
  dtype: 'S' | 'C';
  /** Name of the security, or the currency pair in the form EUR/CHF. */
  name: string;
  /** ISIN of the security; null for a currency pair. */
  isin: string | null;
  /** Currency of the security, or the quote currency of a currency pair. */
  currency: string;
  /** Tenant of a private security; null for a public security or a currency pair. */
  idTenantPrivate: number | null;
  tickerSymbol: string | null;
  /** Hyperlink to the main trading place */
  stockexchangeLink: string | null;
  /** Hyperlink to the product of a security; null for a currency pair */
  productLink: string | null;
  /** Historical data at the data provider; "lazy" when the backend creates it on request */
  historicalUrl: string | null;
  /** Intraday data at the data provider; "lazy" when the backend creates it on request */
  intradayUrl: string | null;
  /** True when corrections can be requested, from this installation or from other GTNet instances. */
  suggestionsAvailable: boolean;
  /** True when the trading venues can be requested: a public security with an ISIN and a defective price connector. */
  venuesAvailable: boolean;
  /** Whether the cause can be researched with a language model; only an administrator gets it. */
  researchable?: boolean;
  /** Why the cause cannot be researched, missing when it can. Only an administrator gets this field. */
  researchBlock?: 'NOT_PUBLIC_ISIN' | 'ACTION_RECORDED' | 'OPEN_HINT' | 'NO_CONNECTOR_DEFECT';
  /** State of the researches into the cause, missing when there was none; only an administrator gets it. */
  research?: DefectResearchState;
  /** The known way to repair the instrument, missing when there is none. */
  solution?: DefectSolution;
  defects: InstrumentDefect[];
}

/**
 * How an instrument can be repaired. Only an administrator gets another kind than CONNECTOR.
 */
export interface DefectSolution {
  kind: 'SECURITY_ACTION' | 'END' | 'LISTING' | 'CONNECTOR' | 'NO_PRICE_DATA' | 'HINT';
  /** Name of a SecurityActionStepEvent of the missing security action; missing for a hint without known terms. */
  event?: string;
  /** Day of the security action or the end, or the first one without price data, "yyyy-MM-dd". */
  date?: string;
  /** MIC of the other stock exchange; only for LISTING. */
  mic?: string;
}

/** Fields of the price connectors, for whose defects the trading venues are shown. */
const PRICE_CONNECTOR_FIELDS = ['id_connector_history', 'id_connector_intra'];

/** Whether the trading venues can explain or repair a defect: one of a price connector. */
export function concernsPrices(defect: InstrumentDefect): boolean {
  return PRICE_CONNECTOR_FIELDS.includes(defect.field);
}

/** A place at which a security is or was traded in its currency, as a data provider lists it. */
export interface TradingVenue {
  venueKey: string;
  /** Name of the venue as the provider writes it. */
  tradingVenue: string;
  /** GT stock exchange of the venue; null when this installation has none, so that the security cannot move there. */
  idStockexchange: number | null;
  stockexchangeName: string | null;
  /** True for the stock exchange the security has now. */
  currentVenue: boolean;
  /** True when the last price is recent enough to count the security as traded there. */
  active: boolean;
  /** "yyyy-MM-dd" */
  lastPriceDate: string | null;
  lastPrice: number | null;
  volume4Weeks: number | null;
}

/** The trading venues as `GET /api/securitycurrencydefect/{id}/venues` returns them. */
export interface TradingVenueList {
  venues: TradingVenue[];
  /** Data providers that gave no answer, so that venues may be missing. */
  failedProviders: string[];
}

/** One defective field of an instrument. */
export interface InstrumentDefect {
  /** Column name of the field, for example id_connector_history or product_link. */
  field: string;
  /** Name of a DefectCause constant. */
  cause: string;
  /** Connector id or product link before the defect. */
  oldValue: string | null;
  /**
   * Last day the field still worked, "yyyy-MM-dd": newest connector-loaded quote for historical prices, day of the
   * last update for intraday prices; null for other fields.
   */
  lastSuccessDate: string | null;
  /** URL extension of a removed connector. */
  oldUrlExtend: string | null;
  /** UTC time of detection of a stored defect, "yyyy-MM-dd HH:mm"; null for a computed defect. */
  detectedTime: string | null;
  /** Retry counter of the connector, only for RETRY_EXHAUSTED. */
  retryCount: number | null;
  /** True when the caller may dismiss this stored defect. */
  dismissible: boolean;
}

/**
 * What a suggestion repairs. Corresponds to backend:
 * grafioschtrader-server/src/main/java/grafioschtrader/defect/DefectSuggestionKind.java
 */
export enum DefectSuggestionKind {
  CONNECTOR = 'CONNECTOR',
  PRODUCT_LINK = 'PRODUCT_LINK',
  SECURITY_ACTION = 'SECURITY_ACTION',
  ACTIVE_TO_DATE = 'ACTIVE_TO_DATE'
}

/** A delivered security of a spin-off as another GTNet instance recorded it. */
export interface SecurityActionAllotmentGtnet {
  isinNew: string | null;
  currencyNew: string | null;
  fromFactor: number | null;
  toFactor: number | null;
  /** Share of the cost basis moved to the delivered security, 0 to 1. */
  costAllocation: number | null;
  costAllocationSource: string | null;
  taxTreatmentDe: SpinOffTaxTreatmentDe | null;
  /** Cost allocation under German tax law, 0 to 1. */
  costAllocationDe: number | null;
}

/** An ISIN change or spin-off another GTNet instance recorded; securities are named by ISIN and currency. */
export interface SecurityActionGtnet {
  actionType: SecurityActionType;
  /** "yyyy-MM-dd" */
  actionDate: string;
  isinOld: string;
  /** New ISIN of an ISIN change; null for a spin-off. */
  isinNew: string | null;
  currencyNew: string | null;
  fromFactor: number | null;
  toFactor: number | null;
  /** Price per successor unit at which fractions were settled; an older instance does not send it. */
  fractionPrice?: number | null;
  note: string | null;
  allotments: SecurityActionAllotmentGtnet[];
}

/**
 * A merger another GTNet instance recorded; securities are named by ISIN and currency. Its German tax treatment does
 * not travel, every instance decides it itself.
 */
export interface MergerGtnet {
  /** "yyyy-MM-dd" */
  actionDate: string;
  isinOld: string;
  /** Currency of the old security, in which the cash amount is paid. */
  currencyOld: string | null;
  /** ISIN of the successor; null for a takeover in cash only. */
  isinNew: string | null;
  currencyNew: string | null;
  /** Ratio of old to successor units, e.g. 1250 : 97; null for a takeover in cash only. */
  fromFactor: number | null;
  toFactor: number | null;
  /** Cash per old unit in the currency of the old security; null for a merger in shares only. */
  cashAmount: number | null;
  /** Price per successor unit at which fractions are settled; null delivers them. */
  fractionPrice: number | null;
  note: string | null;
}

/**
 * A correction for a defective public security, offered by other GTNet instances that load the same security or, for a
 * security that its recorded successor has replaced, by this installation, as
 * `GET /api/securitycurrencydefect/{id}/suggestions` returns it. It repairs one defective field, or it replaces or ends
 * the security with a security action or an earlier active until date.
 */
export interface DefectSuggestion {
  kind: DefectSuggestionKind;
  /** True when this installation makes the suggestion; sourceDomains is then empty. */
  local: boolean;
  /** Column name of the defective field the suggestion repairs; null for a security action and an active until date. */
  field: string | null;
  /** Domains of the GTNet instances that use this value. */
  sourceDomains: string[];
  /** Suggested connector id for a connector field, otherwise null. */
  connectorId: string | null;
  /** Suggested URL extension of the connector; null when it needs none. */
  urlExtension: string | null;
  /** Suggested product link for the field product_link, otherwise null. */
  productLink: string | null;
  /** The ISIN change or spin-off of the kind SECURITY_ACTION, otherwise null. */
  securityAction: SecurityActionGtnet | null;
  /** The merger of the kind SECURITY_ACTION, otherwise null. */
  merger: MergerGtnet | null;
  /** The earlier active until date of the kind ACTIVE_TO_DATE, "yyyy-MM-dd", otherwise null. */
  activeToDate: string | null;
}
