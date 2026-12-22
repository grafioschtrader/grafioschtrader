import { DestroyRef, inject, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { MenuItem } from '@openng/optimus-ui/api';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import { Observable } from 'rxjs';

import { BaseSettings } from '../../lib/base.settings';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import type { IGlobalMenuAttach, PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import type { SectorConflict } from '../model/sector.admin';
import { AppHelpIds } from '../../shared/help/help.ids';
import { SectorService } from '../service/sector.service';
import type { SectorDecisionData, SectorDecisionModel } from './sector-decision-dialog.component';

/** The conflict list targets equities. The company search can also target a bond issuer. */
export interface CompanyKeyTarget {
  idEquityIssue: number | null;
  idBondIssuer?: number | null;
  issuerKey?: string | null;
  name: string | null;
  isin: string | null;
  companyKey: string | null;
  companyKeyOrigin: string | null;
  manualReason: string | null;
  mergeBlocked: boolean;
}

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

  /**
   * Equity decisions return the updated conflicts. Other tabs read their own rows again.
   */
  protected afterCompanyKeyChange(_conflicts: SectorConflict[]): void {
    this.load();
  }

  /**
   * Company key actions on an equity issue or bond issuer. Set a shared key, split the issue from a
   * proposed group, withdraw a manual key or split so the automatic proposal applies again, and retry a blocked merge
   * after a conflicting manual decision was withdrawn.
   */
  protected companyKeyMenu(selected: CompanyKeyTarget | null): MenuItem[] {
    const manual = selected?.companyKeyOrigin === 'MANUAL' || selected?.companyKeyOrigin === 'MANUAL_SPLIT';
    return [
      {
        label: 'SECTOR_SET_COMPANY_KEY' + BaseSettings.DIALOG_MENU_SUFFIX,
        disabled: !selected,
        command: () => selected && this.editCompanyKey(selected, 'companyKey')
      },
      {
        label: 'SECTOR_SPLIT_COMPANY' + BaseSettings.DIALOG_MENU_SUFFIX,
        disabled: !selected || selected.companyKeyOrigin === 'MANUAL_SPLIT',
        command: () => selected && this.editCompanyKey(selected, 'split')
      },
      {
        label: 'SECTOR_WITHDRAW_COMPANY_KEY',
        disabled: !manual,
        command: () => selected && this.saveCompanyKey(selected, null, false, null)
      },
      {
        label: 'SECTOR_RETRY_MERGE',
        disabled: !selected?.mergeBlocked,
        command: () =>
          selected?.idEquityIssue != null && this.sendCompanyKey(this.sectorService.retryMerge(selected.idEquityIssue))
      }
    ];
  }

  private editCompanyKey(row: CompanyKeyTarget, mode: 'companyKey' | 'split'): void {
    const data: SectorDecisionData = {
      mode,
      helpId: AppHelpIds.HELP_SECTOR_COMPANY,
      values: { companyKey: mode === 'companyKey' ? row.companyKey : null, manualReason: row.manualReason }
    };
    const header = mode === 'companyKey' ? 'SECTOR_SET_COMPANY_KEY' : 'SECTOR_SPLIT_COMPANY';
    import('./sector-decision-dialog.component').then((m) => {
      const ref = this.dialogService.open(m.SectorDecisionDialogComponent, {
        header: `${this.translateService.instant(header)}: ${row.name ?? row.isin ?? row.issuerKey ?? ''}`,
        data,
        width: '550px',
        modal: true,
        closable: true,
        closeOnEscape: true
      });
      ref?.onClose.pipe(takeUntilDestroyed(this.destroyRef)).subscribe((result?: Partial<SectorDecisionModel>) => {
        if (result) {
          this.saveCompanyKey(
            row,
            mode === 'companyKey' ? (result.companyKey ?? null) : null,
            mode === 'split',
            result.manualReason ?? null
          );
        }
      });
    });
  }

  private saveCompanyKey(row: CompanyKeyTarget, key: string | null, split: boolean, reason: string | null): void {
    if (row.idBondIssuer != null) {
      this.sendCompanyKey(this.sectorService.saveBondCompanyKey(row.idBondIssuer, key, split, reason));
    } else if (row.idEquityIssue != null) {
      this.sendCompanyKey(this.sectorService.saveCompanyKey(row.idEquityIssue, key, split, reason));
    }
  }

  private sendCompanyKey(request: Observable<SectorConflict[] | void>): void {
    this.loading.set(true);
    request.pipe(takeUntilDestroyed(this.destroyRef)).subscribe({
      next: (conflicts) => (conflicts ? this.afterCompanyKeyChange(conflicts) : this.load()),
      error: () => this.loading.set(false)
    });
  }

  private resetMenu(): void {
    TranslateHelper.translateMenuItems$(this.prepareMenu(this.selected()), this.translateService)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((menuItems) => {
        this.contextMenuItems.set(menuItems);
        this.activePanelService.activatePanel(this, { showMenu: this.getMenuShowOptions(), editMenu: menuItems });
      });
  }
}
