import { describe, expect, it } from 'vitest';
import type { PositionAccountUnits } from '../../entities/view/position.account.units';
import type { SecurityPositionSummary } from '../../entities/view/security.position.summary';
import { countPortfolios, getHolders, getOmittedHolders, onePerPortfolio } from './position.split';

function account(idPortfolio: number, idSecurityaccount: number, units: number): PositionAccountUnits {
  return { idPortfolio, portfolioName: `P${idPortfolio}`, idSecurityaccount, securityaccountName: 'D', units };
}

function position(...accountUnits: PositionAccountUnits[]): SecurityPositionSummary {
  return { accountUnits } as SecurityPositionSummary;
}

describe('position split', () => {
  it('leaves out an account that sold out, unless closed positions are shown or the whole position is closed', () => {
    const partlySold = position(account(1, 11, 240), account(2, 12, 0));
    expect(getHolders(partlySold, false)).toHaveLength(1);
    expect(getHolders(partlySold, true)).toHaveLength(2);
    expect(getHolders(position(account(1, 11, 0), account(2, 12, 0)), false)).toHaveLength(2);
    expect(getHolders({} as SecurityPositionSummary, true)).toEqual([]);
  });

  it('names the former holders whose result is in the total but in no row', () => {
    const split = position(account(1, 11, 5), account(1, 12, 0), account(2, 13, 1), account(3, 14, 0));
    expect(getOmittedHolders(split, getHolders(split, false), false)).toEqual(['P3']);
    expect(getOmittedHolders(split, getHolders(split, false), true)).toEqual(['P1 / D', 'P3 / D']);
    expect(getOmittedHolders(split, getHolders(split, true), true)).toEqual([]);
  });

  it('takes two accounts of one portfolio as one portfolio', () => {
    const accounts = [account(1, 11, 5), account(1, 12, 7), account(2, 13, 1)];
    expect(countPortfolios(accounts)).toBe(2);
    expect(onePerPortfolio(accounts).map((a) => a.idSecurityaccount)).toEqual([11, 13]);
  });
});
