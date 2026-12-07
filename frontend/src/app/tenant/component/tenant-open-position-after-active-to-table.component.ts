import { Component, effect, input, output, untracked } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { Helper } from '../../lib/helper/helper';
import type { OpenPositionAfterActiveTo } from '../model/open-position-after-active-to';

/**
 * Lists the holdings of the client that are still open although their security ended. The period performance cannot
 * value any day after that end, and the calendar of missing prices marks none of these days, which the caption tells.
 */
@Component({
  selector: 'tenant-open-position-after-active-to-table',
  template: `
    <configurable-table
      [data]="openPositions()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="rowKey"
      selectionMode="single"
      [selection]="selectedRow"
      (selectionChange)="onSelectionChange($event)"
      [enableCustomSort]="true"
      [customSortFn]="customSorter"
      sortMode="multiple"
      [multiSortMeta]="multiSortMeta"
      [valueGetterFn]="valueGetter"
      [baseLocale]="baseLocale">
      <h5 caption>{{ 'MISSING_DAY_OPEN_AFTER_END' | translate }}</h5>
    </configurable-table>
  `,
  imports: [TranslateModule, ConfigurableTableComponent]
})
export class TenantOpenPositionAfterActiveToTableComponent extends TableConfigBase {
  readonly openPositions = input.required<OpenPositionAfterActiveTo[]>();
  /** Each new value clears the selection, because the parent keeps only one selected security across its tables. */
  readonly selectionReset = input(0);
  readonly changedOpenPosition = output<OpenPositionAfterActiveTo | null>();

  selectedRow: OpenPositionAfterActiveTo | null = null;

  constructor() {
    super();
    this.addColumn(DataType.String, 'security.name', 'NAME', true, false, { width: 250 });
    this.addColumn(DataType.String, 'security.isin', 'ISIN', true, false);
    this.addColumn(DataType.String, 'security.currency', 'CURRENCY', true, false);
    this.addColumn(DataType.DateString, 'security.activeToDate', 'ACTIVE_TO_DATE', true, false);
    this.addColumnFeqH(DataType.String, 'portfolioName', true, false);
    this.addColumnFeqH(DataType.String, 'securityaccountName', true, false);
    this.addColumnFeqH(DataType.Numeric, 'holdings', true, false);
    this.multiSortMeta.push({ field: 'security.name', order: 1 });
    this.prepareTableAndTranslate();

    effect(() => {
      this.selectionReset();
      untracked(() => {
        this.selectedRow = null;
        this.notifyViewChanged();
      });
    });
  }

  onSelectionChange(selection: OpenPositionAfterActiveTo | OpenPositionAfterActiveTo[] | null): void {
    this.selectedRow = Helper.singleSelection(selection);
    this.changedOpenPosition.emit(this.selectedRow);
  }
}
