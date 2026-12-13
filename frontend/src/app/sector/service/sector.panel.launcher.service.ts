import { inject, Service } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';

import type { SectorPanelDialogData } from '../component/sector-panel-dialog.component';

/**
 * Opens the sector panel of a security from a context menu. The dialog is imported on first use, so the menus of the
 * shell do not pull the panel into the start bundle.
 */
@Service()
export class SectorPanelLauncherService {
  private readonly dialogService = inject(DialogService);
  private readonly translateService = inject(TranslateService);

  openPanel(idSecuritycurrency: number): void {
    const data: SectorPanelDialogData = { idSecuritycurrency };
    import('../component/sector-panel-dialog.component').then((m) =>
      this.dialogService.open(m.SectorPanelDialogComponent, {
        header: this.translateService.instant('SECTOR_PANEL'),
        data,
        width: '1000px',
        modal: true,
        closable: true,
        closeOnEscape: true
      })
    );
  }
}
