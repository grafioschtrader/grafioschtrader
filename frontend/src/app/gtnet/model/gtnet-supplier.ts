import type { GNet, GNetSupplierDetail } from '../../lib/gnet/model/gnet';

/**
 * Interface for GTNet exchange fields on Securitycurrency entities.
 * These fields are now directly on Security and Currencypair entities.
 */
export interface GTNetExchangeFields {
  gtNetLastpriceRecv?: boolean;
  gtNetHistoricalRecv?: boolean;
  gtNetLastpriceSend?: boolean;
  gtNetHistoricalSend?: boolean;
  gtNetLastModifiedTime?: string;
}

/**
 * Historical price data quality settings for a supplier detail entry.
 */
export interface GTNetSupplierDetailHist {
  retryHistoryLoad?: number;
  historyMinDate?: string;
  historyMaxDate?: string;
  ohlPercentage?: number;
}

/**
 * Intraday price settings for a supplier detail entry.
 */
export interface GTNetSupplierDetailLast {
  retryIntraLoad?: number;
  sTimestamp?: string;
}

/**
 * Combines a GNetSupplierDetail with its optional settings.
 * For HISTORICAL_PRICES entries, histSettings is populated; for LAST_PRICE entries, lastSettings is populated.
 */
export interface GTNetSupplierDetailWithSettings {
  detail: GNetSupplierDetail;
  histSettings?: GTNetSupplierDetailHist;
  lastSettings?: GTNetSupplierDetailLast;
}

/**
 * Combined DTO for supplier with details, used in expandable rows.
 * Contains the GTNet domain information (with domainRemoteName and config)
 * along with a list of detail entries with settings for price types offered.
 */
export interface GTNetSupplierWithDetails {
  gnet: GNet;
  details: GTNetSupplierDetailWithSettings[];
}

/**
 * DTO containing securities or currency pairs with their GTNet exchange configurations.
 * The GTNet fields are now directly on the Securitycurrency entities.
 */
export interface GTSecuritiyCurrencyExchange {
  securitiescurrenciesList: any[];
  idSecuritycurrenies: number[];
}
