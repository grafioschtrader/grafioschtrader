import { Component, computed, effect, input, untracked } from '@angular/core';
import type { SortMeta } from '@openng/optimus-ui/api';
import type { CountryAllocation } from '../../entities/view/look.through';
import { ColumnConfig, ColumnGroupConfig, TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import {
  CountryDisplayRow,
  compareCountryGroups,
  countryAllocationRows,
  countryNamesFor
} from '../model/look.through.display';
import { LookThroughSourceTableComponent } from './look-through-source-table.component';

/**
 * Countries by market class with signed subtotals, followed by closing rows. Each detail row expands
 * independently to its sources, even for a country that occurs in several classes.
 */
@Component({
  selector: 'look-through-country-table',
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
export class LookThroughCountryTableComponent extends TableConfigBase {
  readonly allocation = input.required<CountryAllocation>();

  private readonly countryName = countryNamesFor(this.gps.getUserLang());

  readonly rows = computed<CountryDisplayRow[]>(() =>
    countryAllocationRows(this.allocation(), this.countryName, (key) => this.translateService.instant(key))
  );

  readonly rowClass = (row: CountryDisplayRow): string | null => (row.rowType === 'MARKET_CLASS' ? 'fw-bold' : null);

  override customSortMultiple(data: CountryDisplayRow[], sortMeta: SortMeta[]): void {
    data.sort((a, b) => b.amount - a.amount || a.rowId.localeCompare(b.rowId));
    super.customSortMultiple(data, sortMeta);
    data.sort(compareCountryGroups);
  }

  readonly canExpand = (row: CountryDisplayRow): boolean => row.sources.length > 0;

  /** The denominator closes the amounts; the shares close on 100 % only for a positive denominator. */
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
    this.addColumn(DataType.String, 'assetclassLabel', 'ASSETCLASS', true, false, {
      width: 180,
      translateValues: TranslateValue.NORMAL,
      columnGroupConfigs: [new ColumnGroupConfig(null, 'GRAND_TOTAL')]
    });
    this.addColumn(DataType.String, 'name', 'COUNTRY', true, false, { width: 220 });
    this.addColumnFeqH(DataType.String, 'countryCode', false, true, { width: 50 });
    this.addColumnFeqH(DataType.NumericInteger, 'sourceCount', true, true);
    this.addColumnFeqH(DataType.Numeric, 'locationOfRiskAmount', true, true);
    this.addColumnFeqH(DataType.Numeric, 'amount', true, false, {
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
      const currency = this.allocation().currency;
      const rows = this.rows();
      untracked(() => {
        ['locationOfRiskAmount', 'amount'].forEach((field) => {
          const column = this.requireColumnConfigByField(field);
          column.headerSuffix = currency;
          column.fixedCurrency = currency;
        });
        this.prepareTableAndTranslate();
        this.createTranslatedValueStore(rows);
      });
    });
  }
}
