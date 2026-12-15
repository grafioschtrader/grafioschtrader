/**
 * Defects of instruments as `GET /api/securitycurrencydefect` returns them.
 *
 * Shape of the backend DTOs InstrumentDefectList, InstrumentDefectGroup and InstrumentDefect.
 */
export interface InstrumentDefectList {
  /** Instruments with at least one defect, ordered by name. */
  groups: InstrumentDefectGroup[];
  /** True when other GTNet instances can suggest corrections for the defects of public securities. */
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
  /** Hyperlink to the main trading place */
  stockexchangeLink: string | null;
  /** Hyperlink to the product of a security; null for a currency pair */
  productLink: string | null;
  /** Historical data at the data provider; "lazy" when the backend creates it on request */
  historicalUrl: string | null;
  /** Intraday data at the data provider; "lazy" when the backend creates it on request */
  intradayUrl: string | null;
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
 * A correction for one defect of a public security, offered by other GTNet instances that load the same security,
 * as `GET /api/securitycurrencydefect/{id}/suggestions` returns it.
 */
export interface DefectSuggestion {
  /** Column name of the defective field the suggestion repairs. */
  field: string;
  /** Domains of the GTNet instances that use this value. */
  sourceDomains: string[];
  /** Suggested connector id for a connector field, otherwise null. */
  connectorId: string | null;
  /** Suggested URL extension of the connector; null when it needs none. */
  urlExtension: string | null;
  /** Suggested product link for the field product_link, otherwise null. */
  productLink: string | null;
}
