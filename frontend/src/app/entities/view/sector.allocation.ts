import type { SectorReportInfo } from './sector.report.info';

/** Source and quality of the sector distribution of one contribution. */
export interface SectorProfile {
  compositionKind: string | null;
  sectorAssignment: string | null;
  source: string | null;
  taxonomy: string | null;
  /** Security that supplies the composition; differs from the held security for a proxy. */
  idCompositionSecuritycurrency: number | null;
  proxyName: string | null;
  quality: string | null;
  asOfDate: string | null;
  replicationUnconfirmed: boolean;
  needsConfirmation: boolean;
  recomputePending: boolean;
  unidentifiedGrossWeight: number | null;
  unresolvedGrossWeight: number | null;
}

/** Contribution of one holding to a row of the sector allocation. */
export interface SectorContribution {
  idSecuritycurrency: number;
  name: string;
  accountValueSecurityMC: number;
  leverageFactor: number;
  sector: string | null;
  /** Signed fraction of the instrument; null for cash, margin instruments and the leverage offset. */
  weight: number | null;
  amount: number;
  profile: SectorProfile | null;
}

/** A sector, macro group or reconciliation row. */
export interface SectorAllocationRow {
  rowType: string;
  sector: string | null;
  macroGroup: string | null;
  amount: number;
  /** Percentage points of the denominator; null when the denominator is not positive. */
  percentage: number | null;
  contributions: SectorContribution[];
}

/** Coverage in percentage points of the gross contributions. */
export interface SectorCoverage {
  economic: number | null;
  canonical: number | null;
  categoryEstimate: number | null;
  nonEquity: number | null;
  unclassified: number | null;
}

/** Split of the account values of a tenant or portfolio across economic sectors or macro groups. */
export interface SectorAllocation extends SectorReportInfo {
  currency: string;
  rows: SectorAllocationRow[];
  denominator: number;
  coverage: SectorCoverage;
}
