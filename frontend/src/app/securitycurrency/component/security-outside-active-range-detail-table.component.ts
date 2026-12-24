import { Component, effect, input, output, untracked } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { MenuItem } from '@openng/optimus-ui/api';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { Helper } from '../../lib/helper/helper';
import type { OutsideActiveRangeDetail } from '../model/security-outside-active-range';

/**
 * Transactions outside the active range and positions still open after the end of the selected security, per client
 * with the users a notice reaches. These are the facts the notice reports, so the administrator sees what the client
 * will read.
 */
@Component({
  selector: 'security-outside-active-range-detail-table',
  template: `
    <configurable-table
      [data]="rows()"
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
      [baseLocale]="baseLocale"
      [loading]="loading()"
      [contextMenuEnabled]="true"
      [contextMenuItems]="contextMenuItems()"
      [contextMenuAppendTo]="'body'"
      [showContextMenu]="activated()">
      <h5 caption>{{ caption() }}</h5>
    </configurable-table>
  `,
  imports: [TranslateModule, ConfigurableTableComponent]
})
export class SecurityOutsideActiveRangeDetailTableComponent extends TableConfigBase {
  readonly rows = input.required<OutsideActiveRangeDetail[]>();
  /** Name of the selected security, shown as caption. */
  readonly caption = input('');
  readonly loading = input(false);
  readonly contextMenuItems = input<MenuItem[]>([]);
  /** Whether the hosting panel is active; only then the context menu opens. */
  readonly activated = input(false);
  readonly changedDetail = output<OutsideActiveRangeDetail | null>();

  selectedRow: OutsideActiveRangeDetail | null = null;

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'tenantName', true, false);
    this.addColumn(DataType.String, 'nicknames', 'NICKNAME', true, false);
    this.addColumn(DataType.String, 'kind', 'ACTIVE_RANGE_DEVIATION_KIND', true, false, {
      translateValues: TranslateValue.NORMAL
    });
    this.addColumn(DataType.DateString, 'date', 'TRANSACTION_DATE', true, false);
    this.addColumnFeqH(DataType.String, 'transactionType', true, false, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.Numeric, 'units', true, false);
    this.addColumn(DataType.Numeric, 'quotation', 'PRICE', true, false, { unitPrice: true });
    this.addColumnFeqH(DataType.String, 'portfolioName', true, false);
    this.addColumnFeqH(DataType.String, 'securityaccountName', true, false);
    this.multiSortMeta.push({ field: 'tenantName', order: 1 }, { field: 'date', order: 1 });
    this.prepareTableAndTranslate();

    effect(() => {
      const rows = this.rows();
      untracked(() => {
        this.createTranslatedValueStore(rows);
        const key = this.selectedRow?.rowKey;
        this.selectedRow = rows.find((row) => row.rowKey === key) ?? null;
        this.notifyViewChanged();
      });
    });
  }

  onSelectionChange(selection: OutsideActiveRangeDetail | OutsideActiveRangeDetail[] | null): void {
    this.selectedRow = Helper.singleSelection(selection);
    this.changedDetail.emit(this.selectedRow);
  }
}
