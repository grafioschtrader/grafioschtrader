import { Component, computed, effect, input, untracked } from '@angular/core';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { SpinOffPreviewTarget } from '../model/security-action.model';

/** The targets of a spin-off preview with the ratio, the close and the rates their legs use. */
@Component({
  selector: 'spin-off-preview-target-table',
  template: `
    <configurable-table
      [data]="displayRows()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="idSecuritycurrency"
      [customSortFn]="customSorter"
      [multiSortMeta]="multiSortMeta"
      [valueGetterFn]="valueGetter"
      [baseLocale]="baseLocale"
      [scrollable]="false" />
  `,
  imports: [ConfigurableTableComponent]
})
export class SpinOffPreviewTargetTableComponent extends TableConfigBase {
  readonly targets = input.required<SpinOffPreviewTarget[]>();
  /** Copies of the targets with the allocation as percentage. */
  readonly displayRows = computed(() =>
    this.targets().map((t) => ({ ...t, costAllocationPercent: t.costAllocation * 100 }))
  );

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'name', true, false);
    this.addColumnFeqH(DataType.String, 'isin', true, false);
    this.addColumnFeqH(DataType.String, 'currency', true, false);
    this.addColumnFeqH(DataType.NumericInteger, 'fromFactor', true, false);
    this.addColumnFeqH(DataType.NumericInteger, 'toFactor', true, false);
    this.addColumn(DataType.DateString, 'priceDate', 'SPIN_OFF_CHILD_PRICE_DATE', true, false);
    this.addColumn(DataType.Numeric, 'close', 'SPIN_OFF_CHILD_CLOSE', true, false, {
      unitPrice: true,
      maxFractionDigits: this.gps.getMaxFractionDigits()
    });
    this.addColumn(DataType.Numeric, 'fxToParent', 'SPIN_OFF_CHILD_TO_PARENT_FX', true, false, {
      maxFractionDigits: this.gps.getMaxFractionDigits()
    });
    this.addColumn(DataType.Numeric, 'costAllocationPercent', 'COST_ALLOCATION', true, false, {
      headerSuffix: '%',
      maxFractionDigits: 4
    });
    this.addColumnFeqH(DataType.String, 'taxTreatmentDe', true, false, { translateValues: TranslateValue.NORMAL });
    this.prepareTableAndTranslate();
    effect(() => {
      const rows = this.displayRows();
      untracked(() => this.createTranslatedValueStoreAndFilterField(rows));
    });
  }
}
