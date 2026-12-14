/** Decisions per security that govern which composition is loaded. */
export interface SectorPanelConfig {
  replication: string;
  replicationOrigin: string;
  aggregateSource: string | null;
  idProxySecuritycurrency: number | null;
  proxyName: string | null;
  proxyOrigin: string | null;
  issuerSource: string | null;
  issuerRef: string | null;
  needsConfirmation: boolean;
  /** UTC time of a pending refresh request. */
  refreshRequestedTime: string | null;
}

/** Published state of the security. */
export interface SectorPanelProfile {
  source: string;
  compositionKind: string;
  sectorAssignment: string;
  idCompositionSecuritycurrency: number | null;
  compositionName: string | null;
  compositionSource: string | null;
  quality: string;
  asOfDate: string | null;
  publishedDate: string | null;
  fetchedTime: string | null;
  computedTime: string | null;
  grossWeight: number | null;
  equityWeight: number | null;
  identifiedWeight: number | null;
  nonEquityWeight: number | null;
  unresolvedGrossWeight: number | null;
  unidentifiedGrossWeight: number | null;
  recomputePending: boolean;
  manualReason: string | null;
  manualUser: string | null;
}

/** Share of one economic sector within one asset class sleeve, a signed fraction. */
export interface SectorPanelWeight {
  sleeve: string;
  sector: string;
  weight: number;
}

/** One signed sector weight within a sleeve submitted in a manual distribution. */
export interface SectorDistributionEntry {
  sleeve: string;
  sector: string;
  weight: number;
}

/** One constituent of the published holdings. */
export interface SectorPanelConstituent {
  idEquityIssue: number;
  isin: string | null;
  name: string | null;
  sector: string | null;
  weight: number;
  grossWeight: number;
}

/** Last attempt of one source and dataset. */
export interface SectorPanelAttempt {
  source: string;
  dataset: string;
  attemptTime: string;
  outcome: string;
  httpStatus: number | null;
  reason: string | null;
  asOfDate: string | null;
  unmappedCount: number;
  unresolvedCount: number;
  retryCount: number;
  nextDue: string | null;
}

/** Canonical classification of the equity issue of a public direct share. */
export interface SectorPanelIssue {
  idEquityIssue: number;
  sector: string | null;
  sectorSource: string | null;
  sectorCheck: string;
  sectorAsOf: string | null;
  manualReason: string | null;
}

/** Panel actions the caller may perform; the backend checks them again. */
export interface SectorPanelPermissions {
  issuerReference: boolean;
  replication: boolean;
  refresh: boolean;
  proxy: boolean;
  distribution: boolean;
  holdingsFile: boolean;
  removeManual: boolean;
  confirm: boolean;
  issueSector: boolean;
  bondIssuer: boolean;
}

/** Configured limits for the import of a private security. */
export interface SectorPanelLimits {
  fileMaxRows: number;
  fileMaxNewIssues: number;
  tenantMaxRows: number;
  holdingsRowsPerDay: number | null;
  holdingsRowsToday: number;
  distributionsPerDay: number | null;
  distributionsToday: number;
}

/** The sector panel of one security, as the backend returns it. */
export interface SectorPanel {
  idSecuritycurrency: number;
  name: string;
  isin: string | null;
  privateSecurity: boolean;
  leverageFactor: number;
  directEquity: boolean;
  directBond: boolean;
  assetclassType: string;
  derived: boolean;
  config: SectorPanelConfig | null;
  profile: SectorPanelProfile | null;
  weights: SectorPanelWeight[];
  topConstituents: SectorPanelConstituent[];
  constituentCount: number;
  attempts: SectorPanelAttempt[];
  issue: SectorPanelIssue | null;
  /** A private name is carried without a shared issuer id or key. */
  bondIssuer: { idBondIssuer: number | null; issuerKey: string | null; name: string | null } | null;
  replicationUnconfirmed: boolean;
  shortWarning: boolean;
  permissions: SectorPanelPermissions;
  limits: SectorPanelLimits | null;
}

/** A security that may supply the composition of another. */
export interface SectorProxyCandidate {
  idSecuritycurrency: number;
  name: string;
  isin: string | null;
  currency: string;
}
