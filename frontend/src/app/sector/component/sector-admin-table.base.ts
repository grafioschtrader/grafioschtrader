import { DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MenuItem } from '@openng/optimus-ui/api';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import { Observable } from 'rxjs';

import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import type { IGlobalMenuAttach, PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { SectorService } from '../service/sector.service';

/**
 * Common part of the sector tabs of the administrator view: loading the rows, keeping the selected row across a
 * reload, and publishing the actions on the selected row as context menu and in the menu bar.
 */
export abstract class SectorAdminTableBase<T extends object> extends TableConfigBase implements IGlobalMenuAttach {
  protected readonly sectorService = inject(SectorService);
  protected readonly dialogService = inject(DialogService);
  protected readonly destroyRef = inject(DestroyRef);
  private readonly activePanelService = inject(ActivePanelService);

  readonly rows = signal<T[]>([]);
  readonly selected = signal<T | null>(null);
  readonly contextMenuItems = signal<MenuItem[]>([]);
  readonly loading = signal(false);

  /** Reads all rows of the tab. */
  protected abstract readRows(): Observable<T[]>;

  /** Actions on the selected row, untranslated; null when no row is selected. */
  protected abstract prepareMenu(selected: T | null): MenuItem[];

  /** Identity of a row, to find the selected row again after a reload. */
  protected abstract keyOf(row: T): string | number;

  load(): void {
    this.loading.set(true);
    this.readRows()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({ next: (rows) => this.publish(rows), error: () => this.loading.set(false) });
  }

  /** Shows rows the backend returned, for instance after a save that answers with the whole list. */
  protected publish(rows: T[]): void {
    this.createTranslatedValueStoreAndFilterField(rows);
    this.prepareFilter(rows);
    const previous = this.selected();
    const previousKey = previous ? this.keyOf(previous) : null;
    this.rows.set(rows);
    this.selected.set(previousKey == null ? null : (rows.find((row) => this.keyOf(row) === previousKey) ?? null));
    this.loading.set(false);
    if (this.isActivated()) {
      this.resetMenu();
    }
  }

  onRowSelect(event: { data?: T }): void {
    this.selected.set(event.data ?? null);
    this.resetMenu();
  }

  onRowUnselect(): void {
    this.selected.set(null);
    this.resetMenu();
  }

  onComponentClick(event: PanelClickEvent): void {
    if (!event[this.consumedGT]) {
      this.resetMenu();
    }
  }

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  hideContextMenu(): void {}

  callMeDeactivate(): void {}

  /** Help page of the tab. */
  abstract getHelpContextId(): string;

  private resetMenu(): void {
    TranslateHelper.translateMenuItems$(this.prepareMenu(this.selected()), this.translateService)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((menuItems) => {
        this.contextMenuItems.set(menuItems);
        this.activePanelService.activatePanel(this, { showMenu: this.getMenuShowOptions(), editMenu: menuItems });
      });
  }
}
