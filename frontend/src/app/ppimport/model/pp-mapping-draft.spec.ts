import { describe, expect, it } from 'vitest';
import type { PpAnalysisResult } from './pp-analysis-result';
import { createDraft, mapping, replaceRow } from './pp-mapping-draft';

function draft() {
  const account = (uuid: string, depot = false) => ({
    uuid,
    name: uuid,
    depot,
    currency: 'EUR',
    negative: false,
    retired: false,
    balance: null,
    reference: null,
    platform: null,
    completion: null
  });
  const analysis: PpAnalysisResult = {
    format: 'binary',
    zone: null,
    version: 69,
    baseCurrency: 'EUR',
    options: {
      plans: [],
      methods: [],
      splits: [],
      bonds: [],
      layout: {
        groups: [
          { id: 'a', members: ['a', 'd'], merge: null, targets: [] },
          { id: 'b', members: ['b'], merge: 'a', targets: [{ key: 'a', value: 'Main' }] }
        ],
        depots: [{ id: 'd', name: 'Depot', settlement: 'b', accounts: [] }],
        connections: [{ depot: 'd', currency: 'EUR', name: 'Depot', cash: 'b', accounts: [] }]
      }
    },
    counts: [],
    findings: [],
    ignored: [],
    missingPairs: [],
    shortfalls: [],
    securities: ['watch', 'trade', 'mapped'].map((uuid) => ({
      uuid,
      name: uuid,
      currency: 'EUR',
      isin: '',
      ticker: '',
      wkn: '',
      bond: false,
      feed: null,
      excludable: false,
      watchOnly: uuid !== 'trade',
      ratios: [],
      targetCurrency: '',
      candidates: uuid === 'mapped' ? [{ name: 'GT', currency: 'EUR', proposed: true, idSecuritycurrency: 17 }] : [],
      split: { original: 0, adjusted: 0, undecided: 0, proposal: null }
    })),
    portfolios: [
      { name: 'Main', currency: 'EUR', frequentCurrency: null, accounts: [account('d', true), account('a')] },
      { name: 'Other', currency: 'EUR', frequentCurrency: null, accounts: [account('b')] }
    ]
  };
  return createDraft(analysis, []);
}
describe('Portfolio Performance mapping', () => {
  it('omits unassigned watchlist members without dropping required bookings', () => {
    const d = draft();
    expect(d.securities.rows[0].watchOnly).toBe(true);
    expect(mapping(d).securities.map((s) => [s.uuid, s.idSecuritycurrency])).toEqual([
      ['trade', null],
      ['mapped', 17]
    ]);
  });
  it('encodes the server-provided identities even when the user sorts rows', () => {
    const d = draft();
    const sorted = { ...d, portfolios: { ...d.portfolios, rows: [...d.portfolios.rows].reverse() } };
    expect(mapping(sorted).groups[0]).toMatchObject({ members: ['b'], merge: ['a', 'd'] });
    expect(d.portfolios.rows[0].id).toBe('a');
  });
  it('publishes an edit without mutating the original snapshot', () => {
    const d = draft();
    const old = Object.freeze(d.depots.rows[0]);
    const next = replaceRow(d.depots, { ...old, tradingPlatformPlan: '7' });
    expect(next.rows).not.toBe(d.depots.rows);
    expect(old.tradingPlatformPlan).toBe('');
    expect(mapping({ ...d, depots: next }).depots[0]).toMatchObject({ plan: 7, connected: ['b'], settlement: 'b' });
  });
  it('accepts server changes to dependent choices while preserving unrelated edits', () => {
    const d = draft();
    const depots = replaceRow(d.depots, { ...d.depots.rows[0], tradingPlatformPlan: '8' });
    const options = d.analysis.options;
    const layout = { ...options.layout, connections: [], depots: [{ ...options.layout.depots[0], settlement: null }] };
    const refreshed = createDraft({ ...d.analysis, options: { ...options, layout } }, [], { ...d, depots });
    expect(mapping(refreshed).depots[0]).toMatchObject({ plan: 8, connected: [], settlement: null });
    expect(d.connections.rows).toHaveLength(1);
  });
});
