import { describe, expect, it } from 'vitest';
import { CreateType, Securitysplit } from '../../entities/dividend.split';
import { withPeerSplits, withSplit } from './split-entry';

describe('withSplit', () => {
  const row = (splitDate: string, fromFactor: number, toFactor: number): Securitysplit =>
    Object.assign(new Securitysplit(), { splitDate, fromFactor, toFactor, createType: CreateType.CONNECTOR_CREATED });
  const terms = (rows: Securitysplit[]) => rows.map((r) => `${r.splitDate} ${r.fromFactor}:${r.toFactor}`);

  it('adds the split as one of the user and leaves the rows read from the server unchanged', () => {
    const stored = [row('2020-08-31', 1, 4)];
    const rows = withSplit(stored, { splitDate: '2024-06-10', fromFactor: 1, toFactor: 10 });
    expect(terms(rows)).toEqual(['2020-08-31 1:4', '2024-06-10 1:10']);
    expect(rows[1].createType).toBe(CreateType.ADD_MODIFIED_USER);
    expect(terms(stored)).toEqual(['2020-08-31 1:4']);
  });

  it('replaces a stored split of the same day, because a day has one split only', () => {
    const rows = withSplit([row('2024-06-10', 10, 1)], { splitDate: '2024-06-10', fromFactor: 1, toFactor: 10 });
    expect(terms(rows)).toEqual(['2024-06-10 1:10']);
  });
});

describe('withPeerSplits', () => {
  const row = (splitDate: string | Date, fromFactor: number, toFactor: number, createType: CreateType): Securitysplit =>
    Object.assign(new Securitysplit(), { splitDate, fromFactor, toFactor, createType });
  const terms = (rows: Securitysplit[]) => rows.map((r) => `${r.fromFactor}:${r.toFactor} ${r.createType}`);

  it('replaces the splits of the peer chosen before and keeps the one of the user on its day', () => {
    const rows = [
      row('2014-06-09', 1, 7, CreateType.CONNECTOR_CREATED),
      row(new Date(2024, 5, 10), 1, 10, CreateType.ADD_MODIFIED_USER)
    ];
    const result = withPeerSplits(rows, [
      { splitDate: '2021-07-20', fromFactor: 1, toFactor: 4 },
      { splitDate: '2024-06-10', fromFactor: 10, toFactor: 1 }
    ]);
    expect(terms(result)).toEqual([`1:10 ${CreateType.ADD_MODIFIED_USER}`, `1:4 ${CreateType.CONNECTOR_CREATED}`]);
  });
});
