import { Component, computed, effect, input, untracked } from '@angular/core';
import type { SectorAllocation } from '../../entities/view/sector.allocation';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { ColumnConfig, ColumnGroupConfig, TranslateValue } from '../../lib/datashowbase/column.config';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import { SectorAllocationDisplayRow, sectorRowLabelKey } from '../model/sector.allocation.display';
import { SectorContributionTableComponent } from './sector-contribution-table.component';

/**
 * Rows of the sector allocation in the order of the server: the sectors or macro groups, then non-equity,
 * unclassified and the reconciliation rows. All rows together sum to the denominator in the footer. A row expands to
 * the positions that contribute to it.
 */
@Component({
  selector: 'sector-allocation-table',
  template: `
    <configurable-table
      [data]="rows()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="label"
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
      <sector-contribution-table [contributions]="row.contributions" [currency]="allocation().currency" />
    </ng-template>
  `,
  imports: [ConfigurableTableComponent, SectorContributionTableComponent]
})
export class SectorAllocationTableComponent extends TableConfigBase {
  readonly allocation = input.required<SectorAllocation>();

  /** Display rows; copies, so the label key is not written into the response. */
  readonly rows = computed<SectorAllocationDisplayRow[]>(() =>
    this.allocation().rows.map((row) => ({ ...row, label: sectorRowLabelKey(row) }))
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
    this.addColumn(DataType.String, 'label', 'SECTOR', true, false, {
      width: 240,
      translateValues: TranslateValue.NORMAL,
      columnGroupConfigs: [new ColumnGroupConfig(null, 'GRAND_TOTAL')]
    });
    this.addColumn(DataType.Numeric, 'amount', 'AMOUNT', true, false, {
      templateName: 'greenRed',
      columnGroupConfigs: [new ColumnGroupConfig('amount')]
    });
    this.addColumn(DataType.Numeric, 'percentage', 'SHARE_OF_TOTAL_PERCENTAGE', true, false, {
      maxFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed',
      columnGroupConfigs: [new ColumnGroupConfig('percentage')]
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
