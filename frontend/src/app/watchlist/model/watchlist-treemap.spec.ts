import { describe, expect, it } from 'vitest';
import { WatchlistTreemap, WatchlistTreemapNode, watchlistTreemapNodes } from './watchlist-treemap';

function node(id: string, parentId: string | null, idSecuritycurrency: number | null = null): WatchlistTreemapNode {
  return {
    id,
    parentId,
    nodeType: idSecuritycurrency != null ? 'SECURITY' : parentId ? 'GROUP' : 'ROOT',
    label: id,
    idSecuritycurrency,
    valueMC: idSecuritycurrency ?? 0,
    totalValueMC: idSecuritycurrency ?? 0,
    changePercentage: -1,
    currency: idSecuritycurrency ? 'CHF' : null,
    timestamp: null,
    resolvedLogo: null,
    hadPosition: idSecuritycurrency === 2
  };
}

describe('Watchlist market map', () => {
  it('reorders stocks for sector hover and context menus without changing the asset class view', () => {
    const first = node('sec/1', 'grp/1', 1);
    const second = node('sec/2', 'grp/2', 2);
    const map: WatchlistTreemap = {
      period: 'DAY_1',
      mainCurrency: 'CHF',
      notApplicableCount: 0,
      excluded: [],
      nodes: [node('root', null), node('grp/1', 'root'), first, node('grp/2', 'root'), second],
      sectorGroups: [{ group: node('sector/TECHNOLOGY', 'root'), stockIds: ['sec/2', 'sec/1'] }]
    };

    const sectors = watchlistTreemapNodes(map, 'SECTOR');
    expect(sectors.map((n) => [n.id, n.parentId])).toEqual([
      ['root', null],
      ['sector/TECHNOLOGY', 'root'],
      ['sec/2', 'sector/TECHNOLOGY'],
      ['sec/1', 'sector/TECHNOLOGY']
    ]);
    expect(sectors[2]).toMatchObject({ idSecuritycurrency: 2, hadPosition: true, valueMC: 2 });
    expect(watchlistTreemapNodes(map, 'ASSETCLASS').map((n) => n.parentId)).toEqual([
      null,
      'root',
      'grp/1',
      'root',
      'grp/2'
    ]);
    expect(watchlistTreemapNodes({ ...map, sectorGroups: [] }, 'SECTOR')).toEqual(map.nodes);
  });
});
