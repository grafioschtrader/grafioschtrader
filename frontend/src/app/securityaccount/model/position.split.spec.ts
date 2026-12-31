import { describe, expect, it } from 'vitest';
import type { PositionAccountUnits } from '../../entities/view/position.account.units';
import type { SecurityPositionSummary } from '../../entities/view/security.position.summary';
import { countPortfolios, getHolders, onePerPortfolio } from './position.split';

function account(idPortfolio: number, idSecurityaccount: number, units: number): PositionAccountUnits {
  return { idPortfolio, portfolioName: `P${idPortfolio}`, idSecurityaccount, securityaccountName: 'D', units };
}

function position(...accountUnits: PositionAccountUnits[]): SecurityPositionSummary {
  return { accountUnits } as SecurityPositionSummary;
}

describe('position split', () => {
  it('does not count an account that sold out, unless the whole position is closed', () => {
    expect(getHolders(position(account(1, 11, 240), account(2, 12, 0)))).toHaveLength(1);
    expect(getHolders(position(account(1, 11, 0), account(2, 12, 0)))).toHaveLength(2);
    expect(getHolders({} as SecurityPositionSummary)).toEqual([]);
  });

  it('takes two accounts of one portfolio as one portfolio', () => {
    const accounts = [account(1, 11, 5), account(1, 12, 7), account(2, 13, 1)];
    expect(countPortfolios(accounts)).toBe(2);
    expect(onePerPortfolio(accounts).map((a) => a.idSecurityaccount)).toEqual([11, 13]);
  });
});
