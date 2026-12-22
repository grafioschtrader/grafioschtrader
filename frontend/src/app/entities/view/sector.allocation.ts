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
  /**
   * Signed exposure of the whole position. For a CFD this is the notional; cash and positions outside the
   * classification repeat the account value. Repeated on every slice, including the leverage residual.
   */
  exposure: number;
  /** Original sector of this share of the position, also in macro mode; null for a balance row. */
  sector: string | null;
  /** Signed fraction of the whole instrument in this asset class and sector; null for balance rows. */
  weight: number | null;
  amount: number;
  /** Origin with the assignment of the contributing sleeve; null for cash and positions outside the classification. */
  profile: SectorProfile | null;
}

/** A signed amount within one reporting asset class, shared by the allocation tables and charts. */
export interface AllocationRow {
  /** Stable key from enum names, such as `EQUITIES/SECTOR/TECHNOLOGY`; also the node id of the chart. */
  rowId: string;
  /** Reporting asset class; null only for an instrument without a category. */
  assetclassType: string | null;
  rowType: string;
  amount: number;
  /** Percentage points of the denominator; null when the denominator is not positive. */
  percentage: number | null;
  /** Percentage points of the total of its asset class; null when that total is not positive. */
  percentageOfAssetclass: number | null;
}

/** A sector, macro group or reconciliation row within one asset class. */
export interface SectorAllocationRow extends AllocationRow {
  sector: string | null;
  macroGroup: string | null;
  contributions: SectorContribution[];
}

/** Sums of the signed leaves that treemap and sunburst draw one side at a time; the leverage residual is a note. */
export interface ChartSideAmounts {
  /** Sum of the positive leaves without the leverage residual. */
  positiveAmount: number;
  /** Signed sum of the negative leaves without the leverage residual, never positive. */
  negativeAmount: number;
  /** Signed sum of the leverage residual rows. */
  leverageResidual: number;
}

/** Signed total of the leaves of one asset class. */
export interface SectorAssetclassTotal extends ChartSideAmounts {
  assetclassType: string | null;
  amount: number;
  /** Percentage points of the denominator; null when the denominator is not positive. */
  percentage: number | null;
}

/** Coverage in percentage points of the gross exposure. */
export interface SectorCoverage {
  economic: number | null;
  canonical: number | null;
  categoryEstimate: number | null;
  sovereign: number | null;
  governmentRelated: number | null;
  corporateUnspecified: number | null;
  nonEquity: number | null;
  unclassified: number | null;
}

/** A report ordered by asset class, with one or more leaves in each class. */
export interface Allocation<T extends AllocationRow> extends SectorReportInfo {
  currency: string;
  /** Leaves ordered by asset class; together they sum to the denominator. */
  rows: T[];
  /** Totals of the asset classes in the order of the leaves. */
  assetclassTotals: SectorAssetclassTotal[];
  denominator: number;
  /** Sum of the positive leaves without the leverage residual, the positive side of treemap and sunburst. */
  positiveTotal: number;
  /** Signed sum of the negative leaves without the leverage residual, the negative side of treemap and sunburst. */
  negativeTotal: number;
  /** Signed sum of the leverage residual rows; positiveTotal + negativeTotal + leverageResidual = denominator. */
  leverageResidual: number;
}

/** Split of the account values of a tenant or portfolio across asset classes and economic sectors or macro groups. */
export interface SectorAllocation extends Allocation<SectorAllocationRow> {
  coverage: SectorCoverage;
}
