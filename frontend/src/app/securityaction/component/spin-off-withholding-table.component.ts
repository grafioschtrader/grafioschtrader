import { Component, effect, input, untracked, viewChild } from '@angular/core';
import { EditableTableComponent } from '../../lib/datashowbase/editable-table.component';
import { EditInputType } from '../../lib/datashowbase/column.config';
import { TableEditConfigBase } from '../../lib/datashowbase/table.edit.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { SpinOffWithholdingRow } from '../model/security-action.model';

/**
 * Editable table of the child bookings of an applied spin-off with the tax the bank withheld on each. A tax above 0 can
 * only be entered for a target taxed as a distribution; an amount recorded before a reclassification can always be set
 * back to 0.
 */
@Component({
  selector: 'spin-off-withholding-table',
  template: `
    <editable-table
      #entityTable
      [data]="rows()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="idTransaction"
      [batchMode]="true"
      [startInEditMode]="true"
      [selectionMode]="null"
      [contextMenuEnabled]="false"
      [valueGetterFn]="valueGetter"
      [customSortFn]="customSorter"
      [baseLocale]="baseLocale"
      [scrollable]="false"
      [containerClass]="''" />
  `,
  imports: [EditableTableComponent]
})
export class SpinOffWithholdingTableComponent extends TableEditConfigBase {
  readonly rows = input<SpinOffWithholdingRow[]>([]);
  readonly entityTable = viewChild<EditableTableComponent<SpinOffWithholdingRow>>('entityTable');

  constructor() {
    super();
    this.addColumn(DataType.String, 'accountName', 'SECURITYACCOUNT', true, false);
    this.addColumnFeqH(DataType.String, 'securityName', true, false);
    this.addColumnFeqH(DataType.String, 'isin', true, false);
    this.addColumn(DataType.String, 'cashCurrency', 'CURRENCY_CASHACCOUNT', true, false);
    const tax = this.addEditColumn(DataType.Numeric, 'taxAmount', 'TAX_COST', true, { width: 140 });
    tax.cec.inputType = EditInputType.InputNumber;
    tax.cec.min = 0;
    tax.cec.canEditFn = (row: SpinOffWithholdingRow) => row.distribution || row.taxAmount > 0;
    this.prepareTableAndTranslate();
    effect(() => {
      const rows = this.rows();
      untracked(() => this.createTranslatedValueStoreAndFilterField(rows));
    });
  }

  /** The rows with the amounts as edited. */
  getData(): SpinOffWithholdingRow[] {
    return this.entityTable()?.getData() ?? this.rows();
  }
}
