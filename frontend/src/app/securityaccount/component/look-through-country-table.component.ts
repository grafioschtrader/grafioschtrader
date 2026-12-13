import { Component, computed, effect, input, untracked } from '@angular/core';
import type { CountryAllocation } from '../../entities/view/look.through';
import { ColumnConfig, ColumnGroupConfig, TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import { CountryDisplayRow, countryAllocationRows } from '../model/look.through.display';
import { LookThroughSourceTableComponent } from './look-through-source-table.component';

/**
 * Countries of the positions by their amount, then the rows that close the amounts on the denominator: the part
 * without country data, the leverage offset, margin instruments and cash. A row expands to the positions behind it.
 */
@Component({
  selector: 'look-through-country-table',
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
      [expandable]="true"
      [canExpandFn]="canExpand"
      [expandedRowTemplate]="details"
      [footerValueFn]="footerValue"
      footerCellClass="row-total"
      [baseLocale]="baseLocale" />
    <ng-template #details let-row>
      <look-through-source-table [sources]="row.sources" [currency]="allocation().currency" />
    </ng-template>
  `,
  imports: [ConfigurableTableComponent, LookThroughSourceTableComponent]
})
export class LookThroughCountryTableComponent extends TableConfigBase {
  readonly allocation = input.required<CountryAllocation>();

  private readonly countryNames = new Intl.DisplayNames([this.gps.getUserLang()], { type: 'region' });

  readonly rows = computed<CountryDisplayRow[]>(() =>
    countryAllocationRows(this.allocation(), (code) => this.countryName(code))
  );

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
    this.addColumn(DataType.String, 'name', 'COUNTRY', true, false, {
      width: 220,
      columnGroupConfigs: [new ColumnGroupConfig(null, 'GRAND_TOTAL')]
    });
    this.addColumnFeqH(DataType.String, 'countryCode', false, true, { width: 50 });
    this.addColumnFeqH(DataType.String, 'rowType', true, true, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.NumericInteger, 'sourceCount', true, true);
    this.addColumnFeqH(DataType.Numeric, 'locationOfRiskAmount', true, true);
    this.addColumnFeqH(DataType.Numeric, 'amount', true, false, {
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

  /** The name of a code in the language of the user; the code itself where the browser knows no name. */
  private countryName(code: string): string {
    try {
      return this.countryNames.of(code) ?? code;
    } catch {
      return code;
    }
  }
}
