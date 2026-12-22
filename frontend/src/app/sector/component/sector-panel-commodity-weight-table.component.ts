import { Component, computed, effect, input, untracked } from '@angular/core';

import { TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { commodityTypeLabelKey } from '../../shared/types/commodity.type';
import type { SectorPanelCommodityWeight } from '../model/sector.panel';
import { fractionToPercent } from '../model/sector.percent';

/** A commodity group and type share as shown in the sector panel, rescaled to percent. */
interface CommodityWeightRow {
  rowKey: string;
  commodityGroup: string;
  commodityType: string;
  weight: number | null;
}

/** Published commodity distribution of one COMMODITIES security, signed percentages of the whole instrument. */
@Component({
  selector: 'sector-panel-commodity-weight-table',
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
export class SectorPanelCommodityWeightTableComponent extends TableConfigBase {
  readonly weights = input.required<SectorPanelCommodityWeight[]>();

  readonly rows = computed<CommodityWeightRow[]>(() =>
    this.weights().map((w) => ({
      rowKey: `${w.commodityGroup}:${w.commodityType}`,
      commodityGroup: w.commodityGroup,
      commodityType: commodityTypeLabelKey(w.commodityGroup, w.commodityType),
      weight: fractionToPercent(w.weight)
    }))
  );

  constructor() {
    super();
    this.addColumn(DataType.String, 'commodityGroup', 'COMMODITY_GROUP', true, false, {
      width: 200,
      translateValues: TranslateValue.NORMAL
    });
    this.addColumn(DataType.String, 'commodityType', 'COMMODITY_TYPE', true, false, {
      width: 220,
      translateValues: TranslateValue.NORMAL
    });
    this.addColumn(DataType.Numeric, 'weight', 'WEIGHT', true, false, { headerSuffix: '%', maxFractionDigits: 2 });
    this.multiSortMeta.push({ field: 'weight', order: -1 });
    this.prepareTableAndTranslate();
    effect(() => {
      const rows = this.rows();
      untracked(() => this.createTranslatedValueStore(rows));
    });
  }
}
