import { describe, expect, it } from 'vitest';
import { MenuItem } from '@openng/optimus-ui/api';
import { BaseSettings } from '../../base.settings';
import { withoutDemoRefusedEntries } from './demo-account-menu';

const S = BaseSettings.DIALOG_MENU_SUFFIX;

/** The settings and client entries in the shape the menu bar builds them, before translation. */
function menu(): MenuItem[] {
  return [
    { label: 'PASSWORD_CHANGE' + S },
    { label: 'NICKNAME_LOCALE_CHANGE' + S },
    { label: 'SIGN_IN_SECURITY' + S },
    { label: 'APPEARANCE', items: [{ label: 'THEME_LIGHT' }] },
    { label: 'EXPORT_DATA_SQL' },
    { label: 'DELETE_MY' },
    {
      label: 'MANAGE_CLIENT',
      items: [
        { label: 'CREATE_CLIENT' + S },
        { label: 'SWITCH_TO_CLIENT' + S },
        { label: 'SHARE_READ_ACCESS' + S },
        { label: 'MANAGE_SHARED_VIEWERS' + S }
      ]
    }
  ];
}

const labels = (items: MenuItem[]): unknown[] =>
  items.map((item) => (item.items ? [item.label, labels(item.items)] : item.label));

describe('withoutDemoRefusedEntries', () => {
  it('keeps every entry for a regular user', () => {
    const items = menu();
    expect(withoutDemoRefusedEntries(items, false)).toBe(items);
  });

  it('removes the refused entries of a demo account, also inside a sub-menu, and keeps the rest', () => {
    expect(labels(withoutDemoRefusedEntries(menu(), true))).toEqual([
      'NICKNAME_LOCALE_CHANGE' + S,
      ['APPEARANCE', ['THEME_LIGHT']],
      'EXPORT_DATA_SQL',
      ['MANAGE_CLIENT', ['SWITCH_TO_CLIENT' + S, 'MANAGE_SHARED_VIEWERS' + S]]
    ]);
  });

  it('does not take a longer key for a refused one', () => {
    expect(labels(withoutDemoRefusedEntries([{ label: 'DELETE_MY_HAS_CLIENTS' }, {}], true))).toEqual([
      'DELETE_MY_HAS_CLIENTS',
      undefined
    ]);
  });
});
