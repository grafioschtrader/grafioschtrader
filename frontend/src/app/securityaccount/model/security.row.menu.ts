import type { TranslateService } from '@ngx-translate/core';
import type { MenuItem } from '@openng/optimus-ui/api';
import { BaseSettings } from '../../lib/base.settings';
import { AppHelper } from '../../lib/helper/app.helper';
import type { SectorPanelLauncherService } from '../../sector/service/sector.panel.launcher.service';

/**
 * Context menu of a look-through row that names a held security: the page of its issuer and the sector classification
 * of the security. The entries are disabled when no row is selected or the row is a cash balance; the product page also
 * when the security has no product hyperlink.
 *
 * @param translateService - Translates the entry labels
 * @param sectorPanelLauncher - Opens the sector classification of the security
 * @param productLinks - Product hyperlinks of the held securities, keyed by the id of the security
 * @param idSecuritycurrency - Security of the selected row, null without a selection; a cash balance has a negative id
 * @returns The menu entries
 */
export function securityRowMenu(
  translateService: TranslateService,
  sectorPanelLauncher: SectorPanelLauncherService,
  productLinks: Record<number, string>,
  idSecuritycurrency: number | null | undefined
): MenuItem[] {
  const id = idSecuritycurrency != null && idSecuritycurrency > 0 ? idSecuritycurrency : null;
  const link = id == null ? undefined : productLinks[id];
  return [
    {
      label: translateService.instant('PRODUCT_LINK'),
      disabled: !link,
      command: () => AppHelper.toExternalWebpage(link, 'product')
    },
    {
      label: translateService.instant('SECTOR_PANEL') + BaseSettings.DIALOG_MENU_SUFFIX,
      disabled: id == null,
      command: () => id != null && sectorPanelLauncher.openPanel(id)
    }
  ];
}
