import { Component, computed, effect, input, untracked } from '@angular/core';
import type { SortMeta } from '@openng/optimus-ui/api';
import type { CommodityStructure } from '../../entities/view/look.through';
import { ColumnConfig, ColumnGroupConfig } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import {
  CommodityStructureDisplayRow,
  commodityStructureRows,
  compareCommodityGroups
} from '../model/look.through.display';
import { LookThroughSourceTableComponent } from './look-through-source-table.component';

/**
 * Two-level (or group-only) commodity table for the Durchblick Commodities tab. Each economic leaf and closing row
 * expands to show the contributing commodity securities and open their sector panels.
 */
@Component({
  selector: 'look-through-commodity-table',
  template: `
    <configurable-table
      [data]="rows()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="rowId"
      [customSortFn]="customSorter"
      [multiSortMeta]="multiSortMeta"
      [valueGetterFn]="valueGetter"
      [contextMenuEnabled]="false"
      [scrollable]="false"
      [expandable]="true"
      [canExpandFn]="canExpand"
      [rowClassFn]="rowClass"
      [expandedRowTemplate]="details"
      [footerValueFn]="footerValue"
      footerCellClass="row-total"
      [baseLocale]="baseLocale" />
    <ng-template #details let-row>
      <look-through-source-table
        [sources]="row.sources"
        [currency]="allocation().currency"
        [productLinks]="allocation().productLinks" />
    </ng-template>
  `,
  imports: [ConfigurableTableComponent, LookThroughSourceTableComponent]
})
export class LookThroughCommodityTableComponent extends TableConfigBase {
  readonly allocation = input.required<CommodityStructure>();

  readonly rows = computed<CommodityStructureDisplayRow[]>(() =>
    commodityStructureRows(this.allocation(), (key) => this.translateService.instant(key))
  );

  readonly rowClass = (row: CommodityStructureDisplayRow): string | null => (row.isGroupHeader ? 'fw-bold' : null);

  readonly canExpand = (row: CommodityStructureDisplayRow): boolean => row.sources.length > 0;

  override customSortMultiple(data: CommodityStructureDisplayRow[], sortMeta: SortMeta[]): void {
    data.sort((a, b) => a.typeOrder - b.typeOrder || a.rowId.localeCompare(b.rowId));
    super.customSortMultiple(data, sortMeta);
    data.sort(compareCommodityGroups);
  }

  /** The denominator closes the amounts; shares close on 100 % only for a positive denominator. */
  readonly footerValue = (field: ColumnConfig): string =>
    this.getValueColumnTotal(
      field,
      0,
      {
        amount: this.allocation().denominator,
        percentage: this.allocation().denominator > 0 ? 100 : null
      },
      null
    );

  constructor() {
    super();
    this.addColumn(DataType.String, 'groupLabel', 'COMMODITY_GROUP', true, false, {
      width: 220,
      columnGroupConfigs: [new ColumnGroupConfig(null, 'GRAND_TOTAL')]
    });
    this.addColumn(DataType.String, 'name', 'COMMODITY_TYPE', true, false, { width: 240 });
    this.addColumnFeqH(DataType.NumericInteger, 'sourceCount', true, true);
    this.addColumnFeqH(DataType.Numeric, 'amount', true, false, {
      templateName: 'greenRed',
      columnGroupConfigs: [new ColumnGroupConfig('amount')]
    });
    this.addColumn(DataType.Numeric, 'percentage', 'SHARE_OF_TOTAL_PERCENTAGE', true, false, {
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed',
      columnGroupConfigs: [new ColumnGroupConfig('percentage')]
    });
    this.addColumn(DataType.Numeric, 'percentageOfGroup', 'SHARE_OF_GROUP_PERCENTAGE', true, false, {
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed'
    });
    this.prepareTableAndTranslate();
    effect(() => {
      const allocation = this.allocation();
      const rows = this.rows();
      untracked(() => {
        const amountColumn = this.requireColumnConfigByField('amount');
        amountColumn.headerSuffix = allocation.currency;
        amountColumn.fixedCurrency = allocation.currency;
        this.requireColumnConfigByField('name').visible = !allocation.groupOnly;
        this.requireColumnConfigByField('percentageOfGroup').visible = !allocation.groupOnly;
        this.prepareTableAndTranslate();
        this.createTranslatedValueStore(rows);
      });
    });
  }
}
