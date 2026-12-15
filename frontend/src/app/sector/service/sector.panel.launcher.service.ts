import { inject, Service } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import { Observable, Subject, take } from 'rxjs';

import type { SectorPanelDialogData } from '../component/sector-panel-dialog.component';

/**
 * Opens the sector panel of a security from a context menu. The dialog is imported on first use, so the menus of the
 * shell do not pull the panel into the start bundle. A view that shows sector data listens to {@link changed$} and
 * reads its data again when a panel it opened was closed after a change.
 */
@Service()
export class SectorPanelLauncherService {
  private readonly dialogService = inject(DialogService);
  private readonly translateService = inject(TranslateService);
  private readonly changedSubject = new Subject<number>();

  /**
   * Emits the id of a security whose sector panel was closed after a decision, an upload or a refresh was saved in it,
   * for example a new proxy. A panel closed without a change emits nothing.
   */
  readonly changed$: Observable<number> = this.changedSubject.asObservable();

  openPanel(idSecuritycurrency: number): void {
    const data: SectorPanelDialogData = { idSecuritycurrency, changed: false };
    import('../component/sector-panel-dialog.component').then((m) => {
      const ref = this.dialogService.open(m.SectorPanelDialogComponent, {
        header: this.translateService.instant('SECTOR_PANEL'),
        data,
        width: '1000px',
        modal: true,
        closable: true,
        closeOnEscape: true
      });
      ref?.onClose.pipe(take(1)).subscribe(() => data.changed && this.changedSubject.next(idSecuritycurrency));
    });
  }
}
