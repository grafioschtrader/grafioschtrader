import { Component, computed, effect, input, untracked } from '@angular/core';

import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import type { SectorPanelWeight } from '../model/sector.panel';
import { fractionToPercent } from '../model/sector.percent';

/** A sleeve and sector share as shown: the fraction rescaled to percent. */
interface WeightRow {
  rowKey: string;
  sleeve: string;
  sector: string;
  weight: number | null;
}

/** Published sector distribution of one security, signed percentages of the whole instrument by sleeve and sector. */
@Component({
  selector: 'sector-panel-weight-table',
  template: `
    <configurable-table
      [data]="rows()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="rowKey"
      [customSortFn]="customSorter"
      [multiSortMeta]="multiSortMeta"
      [valueGetterFn]="valueGetter"
      [contextMenuEnabled]="false"
      [scrollable]="false"
      [baseLocale]="baseLocale" />
  `,
  imports: [ConfigurableTableComponent]
})
export class SectorPanelWeightTableComponent extends TableConfigBase {
  readonly weights = input.required<SectorPanelWeight[]>();

  readonly rows = computed<WeightRow[]>(() =>
    this.weights().map((w) => ({
      rowKey: `${w.sleeve}:${w.sector}`,
      sleeve: w.sleeve,
      sector: w.sector,
      weight: fractionToPercent(w.weight)
    }))
  );

  constructor() {
    super();
    this.addColumn(DataType.String, 'sleeve', 'SLEEVE', true, false, {
      width: 180,
      translateValues: TranslateValue.NORMAL
    });
    this.addColumnFeqH(DataType.String, 'sector', true, false, { width: 220, translateValues: TranslateValue.NORMAL });
    this.addColumn(DataType.Numeric, 'weight', 'WEIGHT', true, false, { headerSuffix: '%', maxFractionDigits: 2 });
    this.multiSortMeta.push({ field: 'weight', order: -1 });
    this.prepareTableAndTranslate();
    effect(() => {
      const rows = this.rows();
      untracked(() => this.createTranslatedValueStore(rows));
    });
  }
}
