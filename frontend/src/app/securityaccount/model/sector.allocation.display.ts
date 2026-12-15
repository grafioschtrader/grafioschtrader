import type { SectorAllocationRow, SectorContribution } from '../../entities/view/sector.allocation';

/** Translation key of a reporting class, including an instrument without a category. */
export function assetclassLabelKey(assetclassType: string | null): string {
  return assetclassType ?? 'UNCLASSIFIED';
}

/** A row of the sector allocation with the NLS keys of its labels. */
export interface SectorAllocationDisplayRow extends SectorAllocationRow {
  /** NLS key naming the asset class of the row. */
  assetclassLabel: string;
  /** NLS key naming the row: the sector, the macro group or the kind of reconciliation row. */
  label: string;
}

/** A contribution flattened for the drill-down table, with its weight in percent. */
export interface SectorContributionDisplayRow {
  /** Position in the list, unique within one row of the allocation. */
  rowKey: number;
  /** Held security; a cash balance has a negative id. */
  idSecuritycurrency: number;
  name: string;
  /** Original sector of the contribution, shown in macro mode; null for a balance row. */
  sector: string | null;
  accountValueSecurityMC: number;
  leverageFactor: number;
  /** Signed exposure of the whole position in the reporting currency. */
  exposure: number;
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
 * Flattens the contributions of one row for the drill-down table. The weight is a fraction of the whole instrument
 * and is shown in percent; each contribution keeps its original sector, also below a macro group.
 *
 * @param contributions - Contributions of one row
 * @returns One display row per contribution
 */
export function sectorContributionRows(contributions: SectorContribution[]): SectorContributionDisplayRow[] {
  return contributions.map((contribution, index) => ({
    rowKey: index,
    idSecuritycurrency: contribution.idSecuritycurrency,
    name: contribution.name,
    sector: contribution.sector,
    accountValueSecurityMC: contribution.accountValueSecurityMC,
    leverageFactor: contribution.leverageFactor,
    exposure: contribution.exposure,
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
