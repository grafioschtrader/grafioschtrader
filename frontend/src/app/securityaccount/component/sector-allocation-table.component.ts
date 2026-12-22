import { Component, computed, effect, input, untracked } from '@angular/core';
import type { SectorAllocation } from '../../entities/view/sector.allocation';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { ColumnConfig, ColumnGroupConfig, TranslateValue } from '../../lib/datashowbase/column.config';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import { assetclassLabelKey, SectorAllocationDisplayRow, sectorRowLabelKey } from '../model/sector.allocation.display';
import { SectorContributionTableComponent } from './sector-contribution-table.component';

/**
 * One flat row per leaf of the allocation in the order of the server: by asset class, within a class the sectors or
 * macro groups, then debt categories, other assets, unclassified and the reconciliation rows. All leaves together sum to the
 * denominator in the footer; the class totals are shown by the chart. A row expands to the positions that contribute
 * to that branch only, so the Technology rows of the equities and of the bonds expand independently.
 */
@Component({
  selector: 'sector-allocation-table',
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
      [expandedRowTemplate]="contributions"
      [footerValueFn]="footerValue"
      footerCellClass="row-total"
      [baseLocale]="baseLocale" />
    <ng-template #contributions let-row>
      <sector-contribution-table
        [contributions]="row.contributions"
        [currency]="allocation().currency"
        [showSector]="row.rowType === 'MACRO_GROUP'"
        [productLinks]="allocation().productLinks" />
    </ng-template>
  `,
  imports: [ConfigurableTableComponent, SectorContributionTableComponent]
})
export class SectorAllocationTableComponent extends TableConfigBase {
  readonly allocation = input.required<SectorAllocation>();

  /** Display rows; copies, so the label keys are not written into the response. */
  readonly rows = computed<SectorAllocationDisplayRow[]>(() =>
    this.allocation().rows.map((row) => ({
      ...row,
      assetclassLabel: assetclassLabelKey(row.assetclassType),
      label: sectorRowLabelKey(row)
    }))
  );

  /** The denominator closes the amounts; the shares close on 100 % only for a positive denominator. */
  readonly footerValue = (field: ColumnConfig): string =>
    this.getValueColumnTotal(
      field,
      0,
      { amount: this.allocation().denominator, percentage: this.totalPercentage() },
      null
    );

  constructor() {
    super();
    this.addColumn(DataType.String, 'assetclassLabel', 'ASSETCLASS', true, false, {
      width: 180,
      translateValues: TranslateValue.NORMAL,
      columnGroupConfigs: [new ColumnGroupConfig(null, 'GRAND_TOTAL')]
    });
    this.addColumn(DataType.String, 'label', 'SECTOR', true, false, {
      width: 240,
      translateValues: TranslateValue.NORMAL
    });
    this.addColumn(DataType.Numeric, 'amount', 'AMOUNT', true, false, {
      templateName: 'greenRed',
      columnGroupConfigs: [new ColumnGroupConfig('amount')]
    });
    this.addColumn(DataType.Numeric, 'percentage', 'SHARE_OF_TOTAL_PERCENTAGE', true, false, {
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed',
      columnGroupConfigs: [new ColumnGroupConfig('percentage')]
    });
    this.addColumn(DataType.Numeric, 'percentageOfAssetclass', 'SHARE_OF_ASSETCLASS_PERCENTAGE', true, false, {
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed'
    });
    this.prepareTableAndTranslate();
    effect(() => {
      const allocation = this.allocation();
      const rows = this.rows();
      untracked(() => {
        const amount = this.requireColumnConfigByField('amount');
        amount.headerSuffix = allocation.currency;
        amount.fixedCurrency = allocation.currency;
        this.prepareTableAndTranslate();
        this.createTranslatedValueStore(rows);
      });
    });
  }

  private totalPercentage(): number | null {
    return this.allocation().denominator > 0 ? 100 : null;
  }
}
