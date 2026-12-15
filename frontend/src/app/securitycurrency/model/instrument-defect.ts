/**
 * Defects of instruments as `GET /api/securitycurrencydefect` returns them.
 *
 * Shape of the backend DTOs InstrumentDefectList, InstrumentDefectGroup and InstrumentDefect.
 */
export interface InstrumentDefectList {
  /** Instruments with at least one defect, ordered by name. */
  groups: InstrumentDefectGroup[];
  /** True when GTNet offers suggestions for at least one defect; not used before GTNet suggestions exist. */
  gtnetSuggestionsAvailable: boolean;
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
  defects: InstrumentDefect[];
}

/** One defective field of an instrument. */
export interface InstrumentDefect {
  /** Column name of the field, for example id_connector_history or product_link. */
  field: string;
  /** Name of a DefectCause constant. */
  cause: string;
  /** Connector id or product link before the defect. */
  oldValue: string | null;
  /** URL extension of a removed connector. */
  oldUrlExtend: string | null;
  /** UTC time of detection of a stored defect, "yyyy-MM-dd HH:mm"; null for a computed defect. */
  detectedTime: string | null;
  /** Retry counter of the connector, only for RETRY_EXHAUSTED. */
  retryCount: number | null;
  /** True when the caller may dismiss this stored defect. */
  dismissible: boolean;
}
