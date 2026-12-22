import { describe, expect, it } from 'vitest';
import { CreateType, Securitysplit } from '../../entities/dividend.split';
import { withSplit } from './split-entry';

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
