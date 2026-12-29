import { Component, input, output } from '@angular/core';
import { EditInputType } from '../../lib/datashowbase/column.config';
import { EditableTableComponent, FieldValueChangeEvent } from '../../lib/datashowbase/editable-table.component';
import { TableEditConfigBase } from '../../lib/datashowbase/table.edit.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import type { ConnectorCorrectionRow } from '../model/connector-proposal';

/**
 * The defective connectors and the corrections of securities as a whole with a checkbox and the choice of the correction per row. The
 * other columns show what the search measured for the chosen connector. The owner replaces a changed row.
 */
@Component({
  selector: 'connector-correction-table',
  imports: [EditableTableComponent],
  template: `
    <editable-table
      [data]="rows()"
      [immutableBatch]="true"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="rowKey"
      [batchMode]="true"
      [showEditColumn]="false"
      scrollHeight="60vh"
      [baseLocale]="baseLocale"
      [valueGetterFn]="valueGetter"
      [customSortFn]="customSorter"
      [multiSortMeta]="multiSortMeta"
      [contextMenuEnabled]="false"
      (fieldValueChange)="changed.emit($event)" />
  `
})
export class ConnectorCorrectionTableComponent extends TableEditConfigBase {
  readonly rows = input.required<ConnectorCorrectionRow[]>();
  /** No row can be changed while the selected ones are saved. */
  readonly saving = input(false);
  readonly changed = output<FieldValueChangeEvent<ConnectorCorrectionRow>>();

  constructor() {
    super();
    const chosen = this.addEditColumn(DataType.Boolean, 'chosen', 'SAVE', false, { width: 60, templateName: 'check' });
    chosen.cec.inputType = EditInputType.Checkbox;
    chosen.cec.canEditFn = (row: ConnectorCorrectionRow) => !this.saving() && row.connectorOption !== '';
    this.addColumnFeqH(DataType.String, 'name', true, false, { width: 220 });
    this.addColumnFeqH(DataType.String, 'isin', true, false, { width: 110 });
    this.addColumnFeqH(DataType.String, 'connectorField', true, false, { width: 130 });
    const option = this.addEditColumnFeqH(DataType.String, 'connectorOption', false, { width: 220 });
    option.cec.inputType = EditInputType.Select;
    option.cec.canEditFn = (row: ConnectorCorrectionRow) => !this.saving() && row.selectable.length > 0;
    option.cec.optionsProviderFn = (row: ConnectorCorrectionRow) => [{ key: '', value: '' }, ...row.selectable];
    option.fieldValueFN = (row: ConnectorCorrectionRow) =>
      row.selectable.find((selectable) => selectable.key === row.connectorOption)?.value ?? '';
    this.addColumnFeqH(DataType.String, 'connectorRating', true, false, { width: 220 });
    this.addColumnFeqH(DataType.String, 'saveError', true, false, { width: 220 });
    this.addColumn(DataType.Numeric, 'lastPrice', 'CONNECTOR_LAST_PRICE', true, false, {
      width: 80,
      maxFractionDigits: 5
    });
    this.addColumnFeqH(DataType.String, 'currency', true, false, { width: 60 });
    this.addColumn(DataType.DateString, 'lastDate', 'CONNECTOR_LAST_DATE', true, false, { width: 90 });
    this.addColumnFeqH(DataType.DateString, 'oldestDate', true, false, { width: 85 });
    this.addColumnFeqH(DataType.NumericShowZero, 'missingDays', true, false, {
      width: 75,
      minFractionDigits: 0,
      maxFractionDigits: 0
    });
    this.addColumnFeqH(DataType.NumericInteger, 'dividendCount', true, false, { width: 80 });
    this.addColumnFeqH(DataType.NumericShowZero, 'deviationPercent', true, false, { width: 85, maxFractionDigits: 2 });
    this.addColumnFeqH(DataType.Boolean, 'openHighLow', true, false, { width: 80, templateName: 'check' });
    this.addColumn(DataType.String, 'stockexchangeName', 'STOCKEXCHANGE', true, false, { width: 150 });
    this.addColumnFeqH(DataType.String, 'defectCause', true, false, { width: 170 });
    this.addColumnFeqH(DataType.DateString, 'lastSuccessDate', true, false, { width: 85 });
    this.addColumnFeqH(DataType.Boolean, 'changeRequest', true, false, { width: 120, templateName: 'check' });
    this.addColumnFeqH(DataType.String, 'urlExtension', true, false, { width: 200 });
    this.addColumnFeqH(DataType.String, 'sourceDomains', true, false, { width: 160 });
    this.addColumnFeqH(DataType.DateTimeString, 'checkedAt', true, false, { width: 120 });
    this.prepareTableAndTranslate();
  }
}
