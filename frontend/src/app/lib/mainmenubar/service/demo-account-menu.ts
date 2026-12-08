import { MenuItem } from '@openng/optimus-ui/api';
import { BaseSettings } from '../../base.settings';

/**
 * Translation keys of the menu entries a demo account does not see. Each of them would change a credential, delete the
 * account, create another account or a grant, or manage push devices, which the backend refuses for a demo account.
 * Switching into a client, the list of shared viewers and the export of the own data stay: they create nothing that
 * outlives the session.
 */
export const DEMO_ACCOUNT_HIDDEN_MENU_KEYS: ReadonlySet<string> = new Set([
  'PASSWORD_CHANGE',
  'SIGN_IN_SECURITY',
  'PUSH_DEVICES',
  'DELETE_MY',
  'CREATE_CLIENT',
  'SHARE_READ_ACCESS'
]);

/**
 * Removes the entries of {@link DEMO_ACCOUNT_HIDDEN_MENU_KEYS} from a menu whose labels are still untranslated keys,
 * with or without the dialog suffix {@link BaseSettings.DIALOG_MENU_SUFFIX}. Sub-menus are filtered as well.
 *
 * @param items - Menu entries before translation
 * @param demoAccount - Whether the user is a demo account; for any other user the entries are returned unchanged
 * @returns The entries a user of this kind sees
 */
export function withoutDemoRefusedEntries(items: MenuItem[], demoAccount: boolean): MenuItem[] {
  if (!demoAccount) {
    return items;
  }
  return items
    .filter((item) => !isHidden(item))
    .map((item) => (item.items ? { ...item, items: withoutDemoRefusedEntries(item.items, true) } : item));
}

function isHidden(item: MenuItem): boolean {
  const label = item.label;
  if (!label) {
    return false;
  }
  const key = label.endsWith(BaseSettings.DIALOG_MENU_SUFFIX)
    ? label.slice(0, -BaseSettings.DIALOG_MENU_SUFFIX.length)
    : label;
  return DEMO_ACCOUNT_HIDDEN_MENU_KEYS.has(key);
}
