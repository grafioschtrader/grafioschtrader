import { Component, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule } from '@ngx-translate/core';
import { MenuItem } from '@openng/optimus-ui/api';
import { Observable } from 'rxjs';

import { BaseSettings } from '../../lib/base.settings';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { FilterType } from '../../lib/datashowbase/filter.type';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppHelpIds } from '../../shared/help/help.ids';
import type { SectorReplicationCandidate } from '../model/sector.admin';
import { SectorPanelLauncherService } from '../service/sector.panel.launcher.service';
import type { SectorDecisionData, SectorDecisionModel } from './sector-decision-dialog.component';
import { SectorAdminTableBase } from './sector-admin-table.base';

/**
 * Public funds with published holdings whose replication method is still unconfirmed, a tab of the administrator
 * view. The largest holdings across all tenants come first, valued in the administrator's currency, because a
 * synthetic fund misread as physical distorts the most there. A name that suggests a swap is marked.
 */
@Component({
  template: `
    <configurable-table
      [data]="rows()"
      [loading]="loading()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="idSecuritycurrency"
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
      <h4 caption>{{ 'SECTOR_REPLICATION_CANDIDATES' | translate }}</h4>
    </configurable-table>
  `,
  imports: [ConfigurableTableComponent, TranslateModule]
})
export class SectorReplicationTableComponent extends SectorAdminTableBase<SectorReplicationCandidate> {
  private readonly sectorPanelLauncherService = inject(SectorPanelLauncherService);

  constructor() {
    super();
    this.rowsPerPage = 20;
    this.addColumnFeqH(DataType.String, 'name', true, false, { width: 260, filterType: FilterType.likeDataType });
    this.addColumnFeqH(DataType.String, 'isin', true, false, { filterType: FilterType.likeDataType });
    this.addColumnFeqH(DataType.String, 'currency', true, false, { filterType: FilterType.withOptions });
    this.addColumnFeqH(DataType.String, 'replicationOrigin', true, false, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.String, 'nameRule', true, false, {
      translateValues: TranslateValue.NORMAL,
      filterType: FilterType.withOptions
    });
    this.addColumnFeqH(DataType.DateString, 'asOfDate', true, false);
    this.addColumn(DataType.Numeric, 'heldValue', 'HELD_VALUE', true, false, {
      currencyPrecisionField: 'heldCurrency'
    });
    this.addColumnFeqH(DataType.String, 'heldCurrency', true, false);
    this.prepareTableAndTranslate();
    this.load();
    // Setting the replication in the sector panel removes the security from this list.
    this.sectorPanelLauncherService.changed$.pipe(takeUntilDestroyed()).subscribe(() => this.load());
  }

  protected readRows(): Observable<SectorReplicationCandidate[]> {
    return this.sectorService.getReplicationCandidates();
  }

  getHelpContextId(): string {
    return AppHelpIds.HELP_SECTOR_REPLICATION;
  }

  protected keyOf(row: SectorReplicationCandidate): number {
    return row.idSecuritycurrency;
  }

  protected prepareMenu(selected: SectorReplicationCandidate | null): MenuItem[] {
    return [
      {
        label: 'SECTOR_SET_REPLICATION' + BaseSettings.DIALOG_MENU_SUFFIX,
        disabled: !selected,
        command: () => selected && this.editReplication(selected)
      },
      {
        label: 'SECTOR_PANEL' + BaseSettings.DIALOG_MENU_SUFFIX,
        disabled: !selected,
        command: () => selected && this.sectorPanelLauncherService.openPanel(selected.idSecuritycurrency)
      }
    ];
  }

  private editReplication(row: SectorReplicationCandidate): void {
    const data: SectorDecisionData = {
      mode: 'replication',
      helpId: this.getHelpContextId(),
      values: { replication: row.nameRule ?? 'PHYSICAL', aggregateSource: null }
    };
    import('./sector-decision-dialog.component').then((m) => {
      const ref = this.dialogService.open(m.SectorDecisionDialogComponent, {
        header: `${this.translateService.instant('SECTOR_SET_REPLICATION')}: ${row.name}`,
        data,
        width: '550px',
        modal: true,
        closable: true,
        closeOnEscape: true
      });
      ref?.onClose.pipe(takeUntilDestroyed(this.destroyRef)).subscribe((result?: Partial<SectorDecisionModel>) => {
        if (result?.replication) {
          const aggregateSource = result.replication === 'SYNTHETIC' ? (result.aggregateSource ?? null) : null;
          this.sectorService
            .setReplication(row.idSecuritycurrency, result.replication, aggregateSource)
            .pipe(takeUntilDestroyed(this.destroyRef))
            .subscribe(() => this.load());
        }
      });
    });
  }
}
