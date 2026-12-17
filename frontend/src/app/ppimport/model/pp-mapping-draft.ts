import type { PpAnalysisResult, PpImportMapping, PpInstrumentMatch, PpOption } from './pp-analysis-result';

/** Command from the selected instrument in the GT listing menu. */
export interface ListingAction {
  /** PP instrument identifier shared with the analysis. */
  id: string;
  /** Open the creation dialog when true, otherwise search existing listings. */
  create: boolean;
  toggleExclude?: boolean;
}

/** Stable identity for a row independently of sort order. */
export interface EditRow {
  excludable?: boolean;
  excluded?: boolean;
  /** Source identifier or composite connection key. */
  id: string;
  /** Label presented by the editor. */
  name: string;
}

/** Portfolio settings for a server-defined component. */
export interface GroupRow extends EditRow {
  /** Immutable identity sent back with the choices. */
  members: string[];
  /** Display names of the original accounts. */
  sourceAccounts: string;
  /** Portfolio reporting currency. */
  currency: string;
  /** Optional override of the inherited cost basis. */
  costBasisMethod: string;
  /** Selected destination key or an empty selection. */
  merge: string;
  /** Eligible destination keys returned by the analysis. */
  targets: PpOption[];
}

/** Trading and settlement settings of a source securities account. */
export interface DepotRow extends EditRow {
  /** Plan key used by the GT select editor. */
  tradingPlatformPlan: string;
  /** Cash account used for deliveries. */
  settlement: string;
  /** Permitted reference accounts. */
  accounts: PpOption[];
}

/** Server-requested disambiguation of a cash account for one currency. */
export interface ConnectionRow extends EditRow {
  /** Source depot receiving this assignment. */
  depot: string;
  /** Currency of the eligible accounts. */
  currency: string;
  /** Explicit cash account choice. */
  cashaccount: string;
  /** Alternatives in this portfolio. */
  accounts: PpOption[];
}

/** User choices and evidence shown for one security. */
export interface ListingRow extends EditRow {
  /** Whether a missing listing can be omitted. */
  watchOnly: boolean;
  feed: string;
  ticker: string;
  excluded: boolean;
  /** Source ISIN for matching. */
  isin: string;
  /** Additional identifier shown for lookup. */
  wkn: string;
  /** Currency required for a candidate. */
  currency: string;
  /** Selected GT security key. */
  candidate: string;
  /** Visible listings in the source currency. */
  options: PpOption[];
  /** Count supporting unadjusted quantities. */
  original: number;
  /** Count supporting adjusted quantities. */
  adjusted: number;
  /** Count without sufficient evidence. */
  undecided: number;
  /** Whether to offer share basis choices. */
  needsSplit: boolean;
  /** Whether to offer bond quantity choices. */
  needsBond: boolean;
  /** Selected interpretation of historical splits. */
  splitBasis: string;
  /** Selected interpretation of bond quantities. */
  bondUnits: string;
}

/** Typed column configuration independent of the Angular host. */
export interface EditColumn<T extends EditRow> {
  /** Actual property on this section's row type. */
  field: keyof T & string;
  /** Editor or display type, defaulting to read-only text. */
  kind?: 'name' | 'boolean' | 'integer';
  /** Selection source for the current row, empty when disabled. */
  options?: (row: T) => PpOption[];
}

/** A homogeneous editor with its own typed columns. */
export interface EditSection<T extends EditRow> {
  /** Current immutable snapshot supplied to the table. */
  rows: T[];
  /** Column definitions with type-checked field names. */
  columns: EditColumn<T>[];
}

/** Display state reconstructed from server options and the user's remaining choices. */
export interface PpMappingDraft {
  /** Latest evidence, independent of the initial analysis summary. */
  analysis: PpAnalysisResult;
  /** Choices for each source group. */
  portfolios: EditSection<GroupRow>;
  /** Plan and reference account editors. */
  depots: EditSection<DepotRow>;
  /** Ambiguous cash account assignments. */
  connections: EditSection<ConnectionRow>;
  /** Listing and denomination editors. */
  securities: EditSection<ListingRow>;
}

/** Map a server proposal to select keys and numeric evidence. */
function listing(s: PpInstrumentMatch): ListingRow {
  const { original, adjusted, undecided, proposal } = s.split;
  return {
    id: s.uuid,
    name: s.name,
    watchOnly: s.watchOnly,
    excludable: s.excludable,
    excluded: false,
    feed: s.isin ? '' : (s.feed ?? ''),
    ticker: s.ticker,
    isin: s.isin,
    wkn: s.wkn,
    currency: s.currency,
    candidate: String(s.candidates.find((c) => c.proposed)?.idSecuritycurrency ?? ''),
    options: s.candidates
      .filter((c) => s.currencyOpen || c.currency === s.currency)
      .map((c) => ({ key: String(c.idSecuritycurrency), value: c.name })),
    needsBond: s.bond,
    needsSplit: original + adjusted + undecided > 0,
    original,
    adjusted,
    undecided,
    splitBasis: proposal ?? '',
    bondUnits: ''
  };
}

/**
 * Reconcile a fresh analysis with the editable values by stable ID. Only the inspected listing loses its old evidence.
 * @param analysis Latest server-calculated layout and instrument choices.
 * @param currencies Available GT reporting currencies.
 * @param previous Draft before an inspection or merge.
 * @param inspected UUID whose split and bond evidence was refreshed.
 * @returns A new snapshot without modifying the previous one.
 */
export function createDraft(
  analysis: PpAnalysisResult,
  currencies: PpOption[],
  previous?: PpMappingDraft,
  inspected?: string
): PpMappingDraft {
  const { layout, methods, plans, splits, bonds } = analysis.options;
  const previousGroups = new Map(previous?.portfolios.rows.map((row) => [row.id, row]));
  const groups = layout.groups.map((g, index) => {
    const proposal = analysis.portfolios[index];
    const old = previousGroups.get(g.id);
    return {
      ...g,
      targets: g.targets.map((t) => ({ ...t, value: previousGroups.get(t.key)?.name ?? t.value })),
      name: old?.name ?? proposal.name,
      currency: old?.currency ?? proposal.currency,
      costBasisMethod: old?.costBasisMethod ?? '',
      merge: g.merge ?? '',
      sourceAccounts: proposal.accounts.map((a) => (a.platform ? a.name + ' (' + a.platform + ')' : a.name)).join(', ')
    };
  });
  const oldListings = new Map(previous?.securities.rows.map((row) => [row.id, row]));
  return {
    analysis,
    portfolios: {
      rows: groups,
      columns: [
        { field: 'sourceAccounts' },
        { field: 'name', kind: 'name' },
        { field: 'currency', options: () => currencies },
        { field: 'costBasisMethod', options: () => methods },
        { field: 'merge', options: (r) => r.targets }
      ]
    },
    depots: {
      rows: layout.depots.map((d) => ({
        ...d,
        settlement: d.settlement ?? '',
        tradingPlatformPlan: previous?.depots.rows.find((r) => r.id === d.id)?.tradingPlatformPlan ?? ''
      })),
      columns: [
        { field: 'name' },
        { field: 'tradingPlatformPlan', options: () => plans },
        { field: 'settlement', options: (r) => r.accounts }
      ]
    },
    connections: {
      rows: layout.connections.map((c) => ({
        ...c,
        id: JSON.stringify([c.depot, c.currency]),
        cashaccount: c.cash ?? ''
      })),
      columns: [{ field: 'name' }, { field: 'currency' }, { field: 'cashaccount', options: (r) => r.accounts }]
    },
    securities: {
      rows: analysis.securities.map((s) =>
        s.uuid === inspected ? listing(s) : (oldListings.get(s.uuid) ?? listing(s))
      ),
      columns: [
        { field: 'name' },
        { field: 'watchOnly', kind: 'boolean' },
        { field: 'isin' },
        ...(analysis.securities.some((s) => s.excludable)
          ? ([{ field: 'feed' }, { field: 'ticker' }, { field: 'excluded', kind: 'boolean' }] as const)
          : []),
        { field: 'wkn' },
        { field: 'currency' },
        { field: 'candidate', options: (r) => (r.excluded ? [] : r.options) },
        { field: 'original', kind: 'integer' },
        { field: 'adjusted', kind: 'integer' },
        { field: 'undecided', kind: 'integer' },
        { field: 'splitBasis', options: (r) => (!r.excluded && r.needsSplit ? splits : []) },
        { field: 'bondUnits', options: (r) => (!r.excluded && r.needsBond ? bonds : []) }
      ]
    }
  };
}

/**
 * Replace one edited row, preserving all other choices.
 * @param section A single typed editor.
 * @param row Replacement published by the table.
 * @returns A section with a new row array.
 */
export function replaceRow<T extends EditRow>(section: EditSection<T>, row: T): EditSection<T> {
  return { ...section, rows: section.rows.map((old) => (old.id === row.id ? row : old)) };
}

/**
 * Encode editor keys for the REST request. Group membership and allowed destinations come from the server.
 * @param draft Current editor snapshot.
 * @returns The choices submitted for inspection, dry run or import.
 */
export function mapping(draft: PpMappingDraft): PpImportMapping {
  const groups = new Map(draft.portfolios.rows.map((g) => [g.id, g.members]));
  return {
    groups: draft.portfolios.rows.map((r) => ({
      members: r.members,
      name: r.name,
      currency: r.currency,
      method: r.costBasisMethod || null,
      merge: groups.get(r.merge) ?? null
    })),
    depots: draft.depots.rows.map((r) => ({
      uuid: r.id,
      plan: Number(r.tradingPlatformPlan) || null,
      settlement: r.settlement || null,
      connected: draft.connections.rows.filter((c) => c.depot === r.id && c.cashaccount).map((c) => c.cashaccount)
    })),
    securities: draft.securities.rows
      .filter((r) => !r.watchOnly || r.candidate)
      .map((r) => ({
        uuid: r.id,
        exclude: r.excluded,
        idSecuritycurrency: r.excluded ? null : Number(r.candidate) || null,
        split: r.excluded ? null : r.splitBasis || null,
        bond: r.excluded ? null : r.bondUnits || null
      }))
  };
}
