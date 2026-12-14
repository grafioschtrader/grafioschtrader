import { Component, effect, input, untracked } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { MenuItem } from '@openng/optimus-ui/api';
import { Observable, of } from 'rxjs';

import { TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { FilterType } from '../../lib/datashowbase/filter.type';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppHelpIds } from '../../shared/help/help.ids';
import type { SectorCompanyIssue } from '../model/sector.admin';
import { SectorAdminTableBase } from './sector-admin-table.base';

/** Shortest search text the server answers. */
const MIN_QUERY = 2;

/**
 * Equity issues and bond issuers found by the company search, ordered by company key. The administrator
 * groups them under one key, splits an issue from a proposed group or
 * withdraws such a decision so the automatic proposal applies again.
 */
@Component({
  selector: 'sector-company-table',
  template: `
    <configurable-table
      [data]="rows()"
      [loading]="loading()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="rowId"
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
      <h4 caption>{{ 'SECTOR_COMPANY_KEYS' | translate }}</h4>
    </configurable-table>
  `,
  imports: [ConfigurableTableComponent, TranslateModule]
})
export class SectorCompanyTableComponent extends SectorAdminTableBase<SectorCompanyIssue> {
  /** Start of an ISIN or company key, or part of a name. */
  readonly query = input<string | null>(null);

  constructor() {
    super();
    this.rowsPerPage = 20;
    this.addColumnFeqH(DataType.String, 'companyKey', true, false, { filterType: FilterType.likeDataType });
    this.addColumnFeqH(DataType.String, 'companyKeyOrigin', true, false, {
      translateValues: TranslateValue.NORMAL,
      filterType: FilterType.withOptions
    });
    this.addColumnFeqH(DataType.String, 'isin', true, false, { filterType: FilterType.likeDataType });
    this.addColumnFeqH(DataType.String, 'issuerKey', true, false, { filterType: FilterType.likeDataType });
    this.addColumnFeqH(DataType.String, 'name', true, false, { width: 220, filterType: FilterType.likeDataType });
    this.addColumn(DataType.String, 'sector', 'ECONOMIC_SECTOR', true, false, {
      translateValues: TranslateValue.NORMAL,
      filterType: FilterType.withOptions
    });
    this.addColumnFeqH(DataType.String, 'countryCode', true, false);
    this.addColumnFeqH(DataType.Boolean, 'mergeBlocked', true, false, { templateName: 'check' });
    this.addColumnFeqH(DataType.String, 'manualReason', true, false);
    this.prepareTableAndTranslate();
    effect(() => {
      this.query();
      untracked(() => this.load());
    });
  }

  protected readRows(): Observable<SectorCompanyIssue[]> {
    const query = this.query()?.trim() ?? '';
    return query.length < MIN_QUERY ? of([]) : this.sectorService.searchCompanyIssues(query);
  }

  getHelpContextId(): string {
    return AppHelpIds.HELP_SECTOR_CONFLICT;
  }

  protected keyOf(row: SectorCompanyIssue): string {
    return row.rowId;
  }

  protected prepareMenu(selected: SectorCompanyIssue | null): MenuItem[] {
    return this.companyKeyMenu(selected);
  }
}
