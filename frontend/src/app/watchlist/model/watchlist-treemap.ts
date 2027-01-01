import type { InstrumentLogoRefDto } from '../../shared/securitycurrency/instrument-logo.model';

export type WatchlistTreemapGrouping = 'ASSETCLASS' | 'SECTOR';

/** Periods of the price change in display order. The names are also the translation keys of their labels. */
export const WATCHLIST_TREEMAP_PERIODS = ['DAY_1', 'DAYS_5', 'MONTH_1', 'MONTHS_3', 'MONTHS_6', 'YEAR_1'] as const;

export type WatchlistTreemapPeriod = (typeof WATCHLIST_TREEMAP_PERIODS)[number];

/**
 * Market map of the stocks of a watchlist. Built by the backend as a flat node list; the client only maps it to a
 * Plotly treemap trace.
 */
export interface WatchlistTreemap {
  /** Period of every price change. */
  period: WatchlistTreemapPeriod;
  /** Main currency of the tenant, the currency of every area. */
  mainCurrency: string;
  /** Number of instruments of the watchlist that are no active direct stocks. */
  notApplicableCount: number;
  /** Nodes grouped by asset class with the root first. Empty when no stock can be drawn. */
  nodes: WatchlistTreemapNode[];
  /** The same stocks grouped by sector in display order, when sector classification is enabled. */
  sectorGroups?: { group: WatchlistTreemapNode; stockIds: string[] }[];
  /** Stocks that cannot be drawn. */
  excluded: WatchlistTreemapExcluded[];
}

/** Level of a node of the market map. */
export type WatchlistTreemapNodeType = 'ROOT' | 'GROUP' | 'SECURITY';

/**
 * One node of the market map.
 */
export interface WatchlistTreemapNode {
  /** Stable node id: 'root', 'grp/<idAssetClass>', 'sector/<name>' or 'sec/<idSecuritycurrency>'. */
  id: string;
  /** Id of the parent node, null for the root. */
  parentId: string | null;
  nodeType: WatchlistTreemapNodeType;
  /** Name of the stock, sector or subcategory in the language of the user. Null for the root. */
  label: string | null;
  /** Area in main currency: the market capitalisation of a stock, 0 for other nodes. */
  valueMC: number;
  /** Market capitalisation in main currency, for other nodes the sum of their stocks. */
  totalValueMC: number;
  /**
   * Price change over the period in percent; for other nodes the change of their stocks weighted by market
   * capitalisation at the start of the period.
   */
  changePercentage: number;
  /** Stock nodes only. */
  idSecuritycurrency: number | null;
  /** Stock nodes only: currency of the listing. */
  currency: string | null;
  /** Stock nodes only: time of the price. */
  timestamp: string | null;
  /** Stock nodes only: resolved company or issuer logo, null when none applies. */
  resolvedLogo: InstrumentLogoRefDto | null;
  /** Stock nodes only: whether the tenant ever held the stock; false disables the security position chart. */
  hadPosition: boolean | null;
}

/**
 * A stock of the watchlist that the market map cannot draw.
 */
export interface WatchlistTreemapExcluded {
  /** Name of the stock. */
  label: string;
  /** Translation key of the reason. */
  reasonKey: string;
}

/** Expand the sector branches in server order without changing the original asset class hierarchy. */
export function watchlistTreemapNodes(
  map: WatchlistTreemap,
  grouping: WatchlistTreemapGrouping
): WatchlistTreemapNode[] {
  if (grouping === 'ASSETCLASS' || !map.sectorGroups?.length || !map.nodes.length) {
    return map.nodes;
  }
  const byId = new Map(map.nodes.map((node) => [node.id, node]));
  const nodes = [map.nodes[0]];
  for (const { group, stockIds } of map.sectorGroups) {
    nodes.push(group);
    for (const id of stockIds) {
      const stock = byId.get(id);
      if (!stock) {
        return map.nodes;
      }
      nodes.push({ ...stock, parentId: group.id });
    }
  }
  return nodes;
}
