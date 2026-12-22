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
import { countryNamesFor } from '../../securityaccount/model/look.through.display';
import type { MarketClass } from '../../entities/view/look.through';
import type { MarketClassRow } from '../model/sector.admin';
import { fractionToPercent } from '../model/sector.percent';
import { SectorAdminTableBase } from './sector-admin-table.base';
import type { MarketClassDialogData } from './sector-market-class-dialog.component';

interface CountryRow extends MarketClassRow {
  country: string;
  classification: MarketClass | 'MARKET_CLASS_NONE';
}

/** Unclassified countries appear first in descending gross bond weight, as supplied by the server. */
@Component({
  template: `
    <configurable-table
      [data]="rows()"
      [loading]="loading()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="countryCode"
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
      <h4 caption>{{ 'MARKET_CLASSES' | translate }}</h4>
    </configurable-table>
  `,
  imports: [ConfigurableTableComponent, TranslateModule]
})
export class SectorMarketClassTableComponent extends SectorAdminTableBase<CountryRow> {
  private marketClasses: MarketClass[] = [];
  private readonly countryName = countryNamesFor(this.gps.getUserLang());

  constructor() {
    super();
    this.rowsPerPage = 20;
    this.addColumnFeqH(DataType.String, 'country', true, false, { filterType: FilterType.likeDataType, width: 260 });
    this.addColumn(DataType.String, 'classification', 'MARKET_CLASS', true, false, {
      translateValues: TranslateValue.NORMAL,
      filterType: FilterType.withOptions
    });
    this.addColumnFeqH(DataType.Numeric, 'bondWeight', true, false, { headerSuffix: '%', maxFractionDigits: 2 });
    this.addColumnFeqH(DataType.NumericInteger, 'bondIssuerCount', true, false);
    this.addColumnFeqH(DataType.NumericInteger, 'equityIssueCount', true, false);
    this.prepareTableAndTranslate();
    this.load();
  }

  protected readRows(): Observable<CountryRow[]> {
    return this.sectorService.getMarketClasses().pipe(
      map((overview) => {
        this.marketClasses = overview.marketClasses;
        return overview.rows.map((row): CountryRow => ({
          ...row,
          country: this.countryName(row.countryCode) + ' (' + row.countryCode + ')',
          classification: row.marketClass ?? 'MARKET_CLASS_NONE',
          bondWeight: fractionToPercent(row.bondWeight) ?? 0
        }));
      })
    );
  }

  getHelpContextId(): string {
    return AppHelpIds.HELP_SECTOR_MARKET_CLASS;
  }

  protected keyOf(row: CountryRow): string {
    return row.countryCode;
  }

  protected prepareMenu(selected: CountryRow | null): MenuItem[] {
    return [
      {
        label: 'SET_MARKET_CLASS' + BaseSettings.DIALOG_MENU_SUFFIX,
        disabled: !selected,
        command: () => selected && this.editClass(selected)
      }
    ];
  }

  private editClass(row: CountryRow): void {
    const data: MarketClassDialogData = { marketClasses: this.marketClasses, choice: row.classification };
    import('./sector-market-class-dialog.component').then((m) => {
      const ref = this.dialogService.open(m.SectorMarketClassDialogComponent, {
        header: this.translateService.instant('SET_MARKET_CLASS') + ' – ' + row.country,
        data,
        width: '500px',
        modal: true,
        closable: true,
        closeOnEscape: true
      });
      ref?.onClose
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((result?: Pick<MarketClassRow, 'marketClass'>) => {
          if (result) {
            this.sectorService
              .saveMarketClass(row.countryCode, result.marketClass)
              .pipe(takeUntilDestroyed(this.destroyRef))
              .subscribe(() => this.load());
          }
        });
    });
  }
}
