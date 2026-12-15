import type { MenuItem } from '@openng/optimus-ui/api';
import { AppHelper } from '../../lib/helper/app.helper';

/**
 * Context menu of a look-through row that names a held security: one entry opening the page of its issuer. The entry
 * is disabled when no row is selected, the row is a cash balance or the security has no product hyperlink.
 *
 * @param label - Translated text of the entry
 * @param productLinks - Product hyperlinks of the held securities, keyed by the id of the security
 * @param idSecuritycurrency - Security of the selected row, null without a selection
 * @returns The menu with its single entry
 */
export function productLinkMenu(
  label: string,
  productLinks: Record<number, string>,
  idSecuritycurrency: number | null | undefined
): MenuItem[] {
  const link = idSecuritycurrency == null ? undefined : productLinks[idSecuritycurrency];
  return [{ label, disabled: !link, command: () => AppHelper.toExternalWebpage(link, 'product') }];
}
