import { Component } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateModule } from '@ngx-translate/core';
import { MenuItem } from '@openng/optimus-ui/api';
import { map, Observable } from 'rxjs';

import { TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { FilterType } from '../../lib/datashowbase/filter.type';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { BaseSettings } from '../../lib/base.settings';
import { AppHelpIds } from '../../shared/help/help.ids';
import type { SectorMapping, SectorMappingOverview } from '../model/sector.admin';
import { fractionToPercent } from '../model/sector.percent';
import { SectorAdminTableBase } from './sector-admin-table.base';
import type { SectorMappingDialogData } from './sector-mapping-dialog.component';

/** A provider key as shown: mapped keys carry a target, unmapped ones the usage that makes them worth mapping. */
interface MappingRow {
  rowKey: string;
  mapped: boolean;
  source: string;
  dataset: string;
  providerKey: string;
  target: string | null;
  taxonomy: string | null;
  securityCount: number | null;
  issueCount: number | null;
  weight: number | null;
  examples: string | null;
}

/**
 * Provider keys of the sector classification, a tab of the administrator view. Keys still without a mapping come
 * first, ordered by the gross weight they leave unclassified in public funds; mapping one recomputes the affected
 * profiles. Keys of private files never appear here.
 */
@Component({
  template: `
    <configurable-table
      [data]="rows()"
      [loading]="loading()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="rowKey"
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
      <h4 caption>{{ 'SECTOR_MAPPING' | translate }}</h4>
    </configurable-table>
  `,
  imports: [ConfigurableTableComponent, TranslateModule]
})
export class SectorMappingTableComponent extends SectorAdminTableBase<MappingRow> {
  private overview: SectorMappingOverview | null = null;

  constructor() {
    super();
    this.rowsPerPage = 20;
    this.addColumnFeqH(DataType.Boolean, 'mapped', true, false, { templateName: 'check' });
    this.addColumnFeqH(DataType.String, 'source', true, false, {
      translateValues: TranslateValue.NORMAL,
      filterType: FilterType.withOptions
    });
    this.addColumnFeqH(DataType.String, 'dataset', true, false, { filterType: FilterType.withOptions });
    this.addColumnFeqH(DataType.String, 'providerKey', true, false, {
      width: 220,
      filterType: FilterType.likeDataType
    });
    this.addColumnFeqH(DataType.String, 'target', true, false, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.String, 'taxonomy', true, false, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.NumericInteger, 'securityCount', true, false);
    this.addColumnFeqH(DataType.NumericInteger, 'issueCount', true, false);
    this.addColumn(DataType.Numeric, 'weight', 'GROSS_WEIGHT', true, false, {
      headerSuffix: '%',
      maxFractionDigits: 2
    });
    this.addColumnFeqH(DataType.String, 'examples', true, false, { width: 260 });
    this.multiSortMeta.push({ field: 'mapped', order: 1 }, { field: 'weight', order: -1 });
    this.prepareTableAndTranslate();
    this.load();
  }

  protected readRows(): Observable<MappingRow[]> {
    return this.sectorService.getMappingOverview().pipe(
      map((overview) => {
        this.overview = overview;
        return [
          ...overview.unmapped.map((u) => ({
            ...this.key(u.source, u.dataset, u.providerKey, false),
            target: null,
            taxonomy: null,
            securityCount: u.securityCount,
            issueCount: u.issueCount,
            weight: fractionToPercent(u.weight),
            examples: u.examples.join(', ')
          })),
          ...overview.mappings.map((m) => ({
            ...this.key(m.source, m.dataset, m.providerKey, true),
            target: m.target,
            taxonomy: m.taxonomy,
            securityCount: null,
            issueCount: null,
            weight: null,
            examples: null
          }))
        ];
      })
    );
  }

  getHelpContextId(): string {
    return AppHelpIds.HELP_SECTOR_MAPPING;
  }

  protected keyOf(row: MappingRow): string {
    return row.rowKey;
  }

  protected prepareMenu(selected: MappingRow | null): MenuItem[] {
    return [
      {
        label: 'SECTOR_SET_MAPPING' + BaseSettings.DIALOG_MENU_SUFFIX,
        disabled: !selected,
        command: () => selected && this.editMapping(selected)
      }
    ];
  }

  private key(
    source: string,
    dataset: string,
    providerKey: string,
    mapped: boolean
  ): Pick<MappingRow, 'rowKey' | 'mapped' | 'source' | 'dataset' | 'providerKey'> {
    return { rowKey: `${source}|${dataset}|${providerKey}`, mapped, source, dataset, providerKey };
  }

  private editMapping(row: MappingRow): void {
    const overview = this.overview;
    if (!overview) {
      return;
    }
    if (row.dataset === 'country') {
      // A country spelling the backend does not know maps to an ISO code, chosen from the country list.
      this.gps
        .getCountriesForSelectBox()
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((countries) =>
          this.openMappingDialog(row, {
            target: row.target,
            taxonomy: null,
            targets: null,
            targetOptions: countries,
            taxonomies: null
          })
        );
      return;
    }
    const exchange = row.dataset === 'exchange';
    const assetClass = row.dataset === 'assetClass';
    const commodityGroup = row.dataset === 'commodityGroup';
    const commodityType = row.dataset === 'commodityType';
    this.openMappingDialog(row, {
      target: row.target,
      taxonomy: row.taxonomy,
      targets: exchange
        ? null
        : assetClass
          ? overview.assetClassTargets
          : commodityGroup
            ? overview.commodityGroups
            : commodityType
              ? overview.commodityTypes
              : overview.sectorTargets,
      taxonomies: exchange || assetClass || commodityGroup || commodityType ? null : overview.taxonomies
    });
  }

  private openMappingDialog(row: MappingRow, data: SectorMappingDialogData): void {
    import('./sector-mapping-dialog.component').then((m) => {
      const ref = this.dialogService.open(m.SectorMappingDialogComponent, {
        header: `${this.translateService.instant('SECTOR_SET_MAPPING')}: ${row.providerKey}`,
        data,
        width: '500px',
        modal: true,
        closable: true,
        closeOnEscape: true
      });
      ref?.onClose
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((result?: { target: string; taxonomy: string | null }) => {
          if (result) {
            const mapping: SectorMapping = {
              source: row.source,
              dataset: row.dataset,
              providerKey: row.providerKey,
              target: result.target,
              taxonomy: result.taxonomy
            };
            this.sectorService
              .saveMapping(mapping)
              .pipe(takeUntilDestroyed(this.destroyRef))
              .subscribe(() => this.load());
          }
        });
    });
  }
}
