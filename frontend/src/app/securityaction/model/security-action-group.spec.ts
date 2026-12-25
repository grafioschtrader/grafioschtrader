import { describe, expect, it } from 'vitest';
import { groupByOriginalSecurity, securityAfter, statusOfGroup } from './security-action-group';
import { SecurityAction, SecurityActionType } from './security-action.model';

function action(type: SecurityActionType, from: number, to: number | null, actionDate: string): SecurityAction {
  return {
    actionType: type,
    securityOld: { idSecuritycurrency: from },
    securityNew: to == null ? null : { idSecuritycurrency: to },
    isinOld: 'ISIN' + from,
    isinNew: to == null ? null : 'ISIN' + to,
    actionDate
  } as SecurityAction;
}

describe('Security a further action starts from', () => {
  it('is the successor of an ISIN change or merger, and the parent of a spin-off', () => {
    expect(securityAfter(action('ISIN_CHANGE', 1, 2, '2021-08-02'))).toEqual({ idSecuritycurrency: 2 });
    expect(securityAfter(action('MERGER', 1, 2, '2021-08-02'))).toEqual({ idSecuritycurrency: 2 });
    expect(securityAfter(action('MERGER', 1, null, '2021-08-02'))).toEqual({ idSecuritycurrency: 1 });
    expect(securityAfter(action('SPIN_OFF', 1, null, '2021-08-02'))).toEqual({ idSecuritycurrency: 1 });
  });
});

describe('Actions by original security', () => {
  it('follows a chain of ISIN changes whatever the order of the actions', () => {
    const third = action('ISIN_CHANGE', 3, 4, '2026-06-12');
    const first = action('ISIN_CHANGE', 1, 2, '2024-12-17');
    const second = action('ISIN_CHANGE', 2, 3, '2025-06-20');
    const [group, ...others] = groupByOriginalSecurity([third, first, second]);
    expect(others).toEqual([]);
    expect(group).toEqual({
      key: '1',
      actions: [first, second, third],
      isinOriginal: 'ISIN1',
      latestIsinChange: third
    });
  });

  it('keeps the spin-offs of a security together with its later ISIN change', () => {
    const spinOff = action('SPIN_OFF', 1, null, '2023-01-04');
    const change = action('ISIN_CHANGE', 1, 2, '2024-04-02');
    const spinOffAfterwards = action('SPIN_OFF', 2, null, '2025-01-04');
    const groups = groupByOriginalSecurity([spinOffAfterwards, change, spinOff]);
    expect(groups.map((g) => g.actions)).toEqual([[spinOff, change, spinOffAfterwards]]);
    expect(groups[0].latestIsinChange).toBe(change);
  });

  it('starts a new group at the successor of a merger, which has two origins', () => {
    const mergerOfA = action('MERGER', 1, 3, '2024-01-10');
    const mergerOfB = action('MERGER', 2, 3, '2024-01-10');
    const changeOfC = action('ISIN_CHANGE', 3, 4, '2025-01-10');
    expect(groupByOriginalSecurity([mergerOfA, mergerOfB, changeOfC]).map((g) => [g.key, g.actions.length])).toEqual([
      ['1', 1],
      ['2', 1],
      ['3', 1]
    ]);
  });

  it('ends on ISIN changes that lead back to each other', () => {
    const groups = groupByOriginalSecurity([
      action('ISIN_CHANGE', 1, 2, '2024-01-10'),
      action('ISIN_CHANGE', 2, 1, '2025-01-10')
    ]);
    expect(groups.flatMap((g) => g.actions)).toHaveLength(2);
  });

  it('shows an action still to be applied on the group', () => {
    expect(statusOfGroup(['APPLIED', 'APPLICATION_OPEN', 'NOT_AFFECTED'])).toBe('APPLICATION_OPEN');
    expect(statusOfGroup(['APPLIED', 'REVERSED'])).toBe('REVERSED');
    expect(statusOfGroup(['NOT_AFFECTED'])).toBe('NOT_AFFECTED');
  });
});
