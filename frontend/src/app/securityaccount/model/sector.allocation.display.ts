import type { SectorAllocationRow, SectorContribution } from '../../entities/view/sector.allocation';

/** A row of the sector allocation with the NLS key of its label. */
export interface SectorAllocationDisplayRow extends SectorAllocationRow {
  /** NLS key naming the row: the sector, the macro group or the kind of reconciliation row. */
  label: string;
}

/** A contribution flattened for the drill-down table, with its weight in percent. */
export interface SectorContributionDisplayRow {
  /** Position in the list, unique within one row of the allocation. */
  rowKey: number;
  name: string;
  accountValueSecurityMC: number;
  leverageFactor: number;
  weightPercentage: number | null;
  amount: number;
  compositionKind: string | null;
  sectorAssignment: string | null;
  taxonomy: string | null;
  source: string | null;
  proxyName: string | null;
  asOfDate: string | null;
  replicationUnconfirmed: boolean;
}

/** Kind of chart that represents the rows of an allocation, or null when there is nothing to draw. */
export type SectorAllocationChartKind = 'pie' | 'bar' | null;

/**
 * NLS key naming a row of the allocation. A sector row is named by its sector, a macro row by its macro group,
 * every other row by its kind.
 *
 * @param row - A row as the server delivered it
 * @returns The key to translate
 */
export function sectorRowLabelKey(row: SectorAllocationRow): string {
  switch (row.rowType) {
    case 'SECTOR':
      return row.sector ?? row.rowType;
    case 'MACRO_GROUP':
      return row.macroGroup ?? row.rowType;
    case 'NON_EQUITY':
      return 'OTHER_ASSETS';
    default:
      return row.rowType;
  }
}

/**
 * A pie can show only shares that are all non-negative. As soon as one row, the cash or the leverage offset included,
 * is negative the rows are drawn as bars; a total of zero has no shares to draw at all.
 *
 * @param rows - Rows of the allocation
 * @param denominator - Total the rows sum to
 * @returns The chart that represents the rows
 */
export function sectorAllocationChartKind(rows: SectorAllocationRow[], denominator: number): SectorAllocationChartKind {
  if (rows.length === 0 || denominator === 0) {
    return null;
  }
  return rows.some((row) => row.amount < 0) ? 'bar' : 'pie';
}

/**
 * Flattens the contributions of one row for the drill-down table. The weight is a fraction of the instrument and is
 * shown in percent.
 *
 * @param contributions - Contributions of one row
 * @returns One display row per contribution
 */
export function sectorContributionRows(contributions: SectorContribution[]): SectorContributionDisplayRow[] {
  return contributions.map((contribution, index) => ({
    rowKey: index,
    name: contribution.name,
    accountValueSecurityMC: contribution.accountValueSecurityMC,
    leverageFactor: contribution.leverageFactor,
    weightPercentage: contribution.weight == null ? null : contribution.weight * 100,
    amount: contribution.amount,
    compositionKind: contribution.profile?.compositionKind ?? null,
    sectorAssignment: contribution.profile?.sectorAssignment ?? null,
    taxonomy: contribution.profile?.taxonomy ?? null,
    source: contribution.profile?.source ?? null,
    proxyName: contribution.profile?.proxyName ?? null,
    asOfDate: contribution.profile?.asOfDate ?? null,
    replicationUnconfirmed: contribution.profile?.replicationUnconfirmed ?? false
  }));
}
