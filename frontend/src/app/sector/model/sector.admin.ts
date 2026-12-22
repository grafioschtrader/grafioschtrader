import type { MarketClass } from '../../entities/view/look.through';

/** Country usage across all funds and issues of this installation. */
export interface MarketClassRow {
  countryCode: string;
  marketClass: MarketClass | null;
  bondWeight: number;
  bondIssuerCount: number;
  equityIssueCount: number;
}

export interface MarketClassOverview {
  rows: MarketClassRow[];
  marketClasses: MarketClass[];
}

/** One row of provider_value_map. */
export interface SectorMapping {
  source: string;
  dataset: string;
  providerKey: string;
  /** EconomicSector, HoldingType or MIC, depending on the dataset. */
  target: string;
  taxonomy: string | null;
}

/** A provider key still without a mapping. */
export interface SectorUnmappedKey {
  source: string;
  dataset: string;
  providerKey: string;
  securityCount: number;
  issueCount: number;
  /** Summed gross weight over the affected funds, as a fraction. */
  weight: number;
  examples: string[];
}

/** Mapped and unmapped provider keys, with the targets and taxonomies the backend accepts for a mapping. */
export interface SectorMappingOverview {
  mappings: SectorMapping[];
  unmapped: SectorUnmappedKey[];
  assetClassTargets: string[];
  sectorTargets: string[];
  taxonomies: string[];
  commodityGroups: string[];
  commodityTypes: string[];
}

/** The last observation of one source and dataset for an issue. */
export interface SectorObservation {
  source: string;
  dataset: string;
  rawKey: string | null;
  sector: string | null;
  asOfDate: string | null;
  attemptTime: string;
}

/** A listing blocked until its identity is checked. */
export interface SectorBlockedListing {
  mic: string;
  symbol: string;
  rawSymbol: string | null;
  source: string;
}

/** An equity issue with disagreeing sources, a blocked merge or blocked listings. */
export interface SectorConflict {
  idEquityIssue: number;
  isin: string | null;
  name: string | null;
  sector: string | null;
  sectorSource: string | null;
  sectorCheck: string;
  manualReason: string | null;
  mergeBlocked: boolean;
  /** Key grouping the share classes of one company; null when the issue stands alone. */
  companyKey: string | null;
  /** CUSIP_ISSUER for a proposal, MANUAL or MANUAL_SPLIT for a decision of the administrator. */
  companyKeyOrigin: string | null;
  /** The other issues of a blocked merge. */
  mergePartners: number[];
  observations: SectorObservation[];
  blockedListings: SectorBlockedListing[];
}

/** An equity issue or bond issuer. The row id distinguishes the two separate numeric id sequences. */
export interface SectorCompanyIssue {
  rowId: string;
  idEquityIssue: number | null;
  idBondIssuer: number | null;
  issuerKey: string | null;
  isin: string | null;
  name: string | null;
  companyKey: string | null;
  companyKeyOrigin: string | null;
  sector: string | null;
  countryCode: string | null;
  manualReason: string | null;
  mergeBlocked: boolean;
}

/** A public fund with published holdings whose replication is unconfirmed. */
export interface SectorReplicationCandidate {
  idSecuritycurrency: number;
  name: string;
  isin: string | null;
  currency: string;
  replicationOrigin: string;
  nameRule: string | null;
  asOfDate: string | null;
  heldValue: number | null;
  /** Currency of the held value, the one of the administrator's tenant. */
  heldCurrency: string;
}
