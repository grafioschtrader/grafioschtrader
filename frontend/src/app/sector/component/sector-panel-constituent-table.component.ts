import { Component, computed, effect, input, untracked } from '@angular/core';

import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import type { SectorPanelConstituent } from '../model/sector.panel';
import { fractionToPercent } from '../model/sector.percent';

/** A constituent as shown: its shares rescaled to percent. */
interface ConstituentRow {
  idEquityIssue: number;
  name: string | null;
  isin: string | null;
  sector: string | null;
  weight: number | null;
  grossWeight: number | null;
}

/**
 * Largest constituents of the published holdings by absolute weight. The weight is signed and relative to the
 * equity part, the gross weight is the share of the whole instrument.
 */
@Component({
  selector: 'sector-panel-constituent-table',
  template: `
    <configurable-table
      [data]="rows()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="idEquityIssue"
      [customSortFn]="customSorter"
      [multiSortMeta]="multiSortMeta"
      [valueGetterFn]="valueGetter"
      [contextMenuEnabled]="false"
      [scrollable]="false"
      [baseLocale]="baseLocale" />
  `,
  imports: [ConfigurableTableComponent]
})
export class SectorPanelConstituentTableComponent extends TableConfigBase {
  readonly constituents = input.required<SectorPanelConstituent[]>();

  readonly rows = computed<ConstituentRow[]>(() =>
    this.constituents().map((c) => ({
      ...c,
      weight: fractionToPercent(c.weight),
      grossWeight: fractionToPercent(c.grossWeight)
    }))
  );

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'name', true, false, { width: 260 });
    this.addColumnFeqH(DataType.String, 'isin', true, false);
    this.addColumnFeqH(DataType.String, 'sector', true, false, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.Numeric, 'weight', true, false, { headerSuffix: '%', maxFractionDigits: 2 });
    this.addColumnFeqH(DataType.Numeric, 'grossWeight', true, false, { headerSuffix: '%', maxFractionDigits: 2 });
    this.multiSortMeta.push({ field: 'grossWeight', order: -1 });
    this.prepareTableAndTranslate();
    effect(() => {
      const rows = this.rows();
      untracked(() => this.createTranslatedValueStore(rows));
    });
  }
}
