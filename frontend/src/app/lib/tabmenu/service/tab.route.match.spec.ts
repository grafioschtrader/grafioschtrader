import { describe, expect, it } from 'vitest';
import { TabItem } from '../../types/tab.item';
import { findTabByChildPath } from './tab.route.match';

const tab = (route: string): TabItem => ({ label: route.toUpperCase(), route, icon: '' });

describe('findTabByChildPath', () => {
  const tenantTabs = ['portfolio', 'depot', 'depotcash', 'portfoliotranscost', 'standingordertabmenu'].map(tab);

  it('selects the shown tab although the transaction cost chart stays open in the bottom outlet', () => {
    // URL: /mainview/(tenantTabMenu/depot//mainbottom:chartgeneralpurpose/portfoliotranscost)
    expect(findTabByChildPath(tenantTabs, 'depot')?.route).toBe('depot');
  });

  it('does not treat a route key that prefixes a segment as a match', () => {
    expect(findTabByChildPath(tenantTabs, 'depotcash')?.route).toBe('depotcash');
  });

  it('matches a tab whose child route carries further segments', () => {
    const tabs = ['securityaccountsummary', 'securityaccountimport'].map(tab);
    expect(findTabByChildPath(tabs, 'securityaccountsummary/5')?.route).toBe('securityaccountsummary');
  });

  it('returns no tab without a child route or for a foreign child path', () => {
    expect(findTabByChildPath(tenantTabs, null)).toBeUndefined();
    expect(findTabByChildPath(tenantTabs, 'chartgeneralpurpose/portfoliotranscost')).toBeUndefined();
  });
});
