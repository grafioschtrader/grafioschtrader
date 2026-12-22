import { Component } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule } from '@ngx-translate/core';
import { MenuItem } from '@openng/optimus-ui/api';
import { map, Observable } from 'rxjs';

import { BaseSettings } from '../../lib/base.settings';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { FilterType } from '../../lib/datashowbase/filter.type';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppHelpIds } from '../../shared/help/help.ids';
import type { SectorConflict } from '../model/sector.admin';
import type { SectorDecisionData, SectorDecisionModel } from './sector-decision-dialog.component';
import { SectorAdminTableBase } from './sector-admin-table.base';

/** A conflict as shown: observations and blocked listings joined into one readable line each. */
interface ConflictRow {
  idEquityIssue: number;
  name: string | null;
  isin: string | null;
  sector: string | null;
  sectorSource: string | null;
  sectorCheck: string;
  manualReason: string | null;
  mergeBlocked: boolean;
  companyKey: string | null;
  companyKeyOrigin: string | null;
  /** The other issues of a blocked merge, by name or ISIN where they are listed too. */
  mergePartners: string;
  observations: string;
  blockedListings: string;
}

/**
 * Equity issues whose sources disagree on the sector, whose merge is blocked or that have blocked listings, a tab of
 * the administrator view. Every observation is listed so the administrator can decide; setting the sector with a
 * reason resolves the conflict and recomputes the funds holding the issue. Both issues of a blocked merge are listed;
 * after a conflicting manual sector or company key was withdrawn, the merge is retried from either of them.
 */
@Component({
  template: `
    <configurable-table
      [data]="rows()"
      [loading]="loading()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="idEquityIssue"
      [selectionMode]="'single'"
      [selection]="selected()"
      (rowSelect)="onRowSelect($event)"
      (rowUnselect)="onRowUnselect()"
      [multiSortMeta]="multiSortMeta"
      [customSortFn]="customSorter"
      [valueGetterFn]="valueGetter"
      [baseLocale]="baseLocale"
      [hasFilter]="true"
      [paginator]="true"
      [rows]="rowsPerPage ?? 20"
      (pageChange)="onPage($event)"
      [containerClass]="{
        'data-container-full': true,
        'active-border': isActivated(),
        'passiv-border': !isActivated()
      }"
      [contextMenuItems]="contextMenuItems()"
      [showContextMenu]="isActivated()"
      [contextMenuAppendTo]="'body'"
      (componentClick)="onComponentClick($event)">
      <h4 caption>{{ 'SECTOR_CONFLICT' | translate }}</h4>
    </configurable-table>
  `,
  imports: [ConfigurableTableComponent, TranslateModule]
})
export class SectorConflictTableComponent extends SectorAdminTableBase<ConflictRow> {
  constructor() {
    super();
    this.rowsPerPage = 20;
    this.addColumnFeqH(DataType.String, 'name', true, false, { width: 220, filterType: FilterType.likeDataType });
    this.addColumnFeqH(DataType.String, 'isin', true, false, { filterType: FilterType.likeDataType });
    this.addColumn(DataType.String, 'sector', 'ECONOMIC_SECTOR', true, false, {
      translateValues: TranslateValue.NORMAL,
      filterType: FilterType.withOptions
    });
    this.addColumnFeqH(DataType.String, 'sectorSource', true, false, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.String, 'sectorCheck', true, false, {
      translateValues: TranslateValue.NORMAL,
      filterType: FilterType.withOptions
    });
    this.addColumnFeqH(DataType.Boolean, 'mergeBlocked', true, false, { templateName: 'check' });
    this.addColumnFeqH(DataType.String, 'mergePartners', true, false);
    this.addColumnFeqH(DataType.String, 'companyKey', true, false, { filterType: FilterType.likeDataType });
    this.addColumnFeqH(DataType.String, 'companyKeyOrigin', true, false, { translateValues: TranslateValue.NORMAL });
    this.addColumn(DataType.String, 'observations', 'SECTOR_OBSERVATIONS', true, false, { width: 320 });
    this.addColumn(DataType.String, 'blockedListings', 'SECTOR_BLOCKED_LISTINGS', true, false);
    this.addColumnFeqH(DataType.String, 'manualReason', true, false);
    this.multiSortMeta.push({ field: 'name', order: 1 });
    this.prepareTableAndTranslate();
    this.load();
  }

  protected readRows(): Observable<ConflictRow[]> {
    return this.sectorService.getConflicts().pipe(map((conflicts) => this.toRows(conflicts)));
  }

  getHelpContextId(): string {
    return AppHelpIds.HELP_SECTOR_CONFLICT;
  }

  protected keyOf(row: ConflictRow): number {
    return row.idEquityIssue;
  }

  protected prepareMenu(selected: ConflictRow | null): MenuItem[] {
    return [
      {
        label: 'SECTOR_SET_SECTOR' + BaseSettings.DIALOG_MENU_SUFFIX,
        disabled: !selected,
        command: () => selected && this.editSector(selected)
      },
      { separator: true },
      ...this.companyKeyMenu(selected)
    ];
  }

  protected override afterCompanyKeyChange(conflicts: SectorConflict[]): void {
    this.publish(this.toRows(conflicts));
  }

  private toRows(conflicts: SectorConflict[]): ConflictRow[] {
    const labels = new Map(conflicts.map((c) => [c.idEquityIssue, c.name ?? c.isin ?? String(c.idEquityIssue)]));
    return conflicts.map((c) => ({
      ...c,
      mergePartners: c.mergePartners.map((id) => labels.get(id) ?? String(id)).join(', '),
      observations: c.observations
        .map(
          (o) =>
            `${this.translateService.instant(o.source)}/${o.dataset}: ${o.rawKey ?? ''}` +
            (o.sector ? ` → ${this.translateService.instant(o.sector)}` : '')
        )
        .join('; '),
      blockedListings: c.blockedListings.map((l) => `${l.mic}:${l.symbol}`).join(', ')
    }));
  }

  private editSector(row: ConflictRow): void {
    const data: SectorDecisionData = {
      mode: 'sector',
      helpId: this.getHelpContextId(),
      values: { economicSector: row.sector, manualReason: row.manualReason }
    };
    import('./sector-decision-dialog.component').then((m) => {
      const ref = this.dialogService.open(m.SectorDecisionDialogComponent, {
        header: `${this.translateService.instant('SECTOR_SET_SECTOR')}: ${row.name ?? row.isin ?? ''}`,
        data,
        width: '550px',
        modal: true,
        closable: true,
        closeOnEscape: true
      });
      ref?.onClose.pipe(takeUntilDestroyed(this.destroyRef)).subscribe((result?: Partial<SectorDecisionModel>) => {
        if (result) {
          this.loading.set(true);
          this.sectorService
            .saveIssueSector(row.idEquityIssue, result.economicSector ?? null, result.manualReason ?? '')
            .pipe(takeUntilDestroyed(this.destroyRef))
            .subscribe({
              next: (conflicts) => this.publish(this.toRows(conflicts)),
              error: () => this.loading.set(false)
            });
        }
      });
    });
  }
}
