import { Component, effect, input, untracked } from '@angular/core';

import type { SecurityPositionSummary } from '../../entities/view/security.position.summary';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import type { PositionSplitRow } from '../model/position.split';

/**
 * Shows one position split by portfolio or by security account, with the columns of the holdings report it was opened
 * from. The footer repeats the row of that report.
 */
@Component({
  selector: 'position-split-table',
  template: `
    <configurable-table
      [data]="rows()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="idSplit"
      [selectionMode]="null"
      [contextMenuEnabled]="false"
      [scrollable]="false"
      [loading]="loading()"
      [customSortFn]="customSorter"
      [valueGetterFn]="valueGetter"
      [negativeValueFn]="negativeValue"
      [footerValueFn]="footerValue"
      [footerNegativeFn]="footerNegative"
      footerCellClass="row-total"
      [baseLocale]="baseLocale" />
  `,
  imports: [ConfigurableTableComponent]
})
export class PositionSplitTableComponent extends TableConfigBase {
  readonly rows = input.required<PositionSplitRow[]>();
  /** The position over all portfolios, shown as total. */
  readonly total = input.required<SecurityPositionSummary>();
  /** Columns of the holdings report, in its order. */
  readonly reportFields = input.required<ColumnConfig[]>();
  /** Adds the column naming the security account. */
  readonly perAccount = input(false);
  readonly loading = input(false);

  readonly negativeValue = (row: PositionSplitRow, field: ColumnConfig): boolean => this.isValueByPathMinus(row, field);

  readonly footerValue = (field: ColumnConfig): string => {
    switch (field.field) {
      case 'portfolioName':
        return this.translateService.instant('GRAND_TOTAL');
      case 'securityaccountName':
        return '';
      default:
        return this.getValueByPath(this.total(), field);
    }
  };

  readonly footerNegative = (field: ColumnConfig): boolean => this.isValueByPathMinus(this.total(), field);

  constructor() {
    super();
    effect(() => {
      const rows = this.rows();
      const total = this.total();
      const reportFields = this.reportFields();
      const perAccount = this.perAccount();
      untracked(() =>
        this.createColumns(
          reportFields,
          perAccount,
          rows.some((row) => row.mainCurrency !== total.mainCurrency)
        )
      );
    });
  }

  /**
   * A portfolio is evaluated in its own currency. As long as all share the currency of the client, the headers name it
   * as in the report; otherwise every row names its own.
   */
  private createColumns(reportFields: ColumnConfig[], perAccount: boolean, mixedCurrencies: boolean): void {
    this.removeAllColumns();
    this.addColumn(DataType.String, 'portfolioName', 'PORTFOLIO', true, false, { width: 140 });
    if (perAccount) {
      this.addColumn(DataType.String, 'securityaccountName', 'SECURITYACCOUNT', true, false, { width: 120 });
    }
    if (mixedCurrencies) {
      this.addColumn(DataType.String, 'mainCurrency', 'PORTFOLIO_CURRENCY', true, false, { width: 60 });
    }
    for (const field of reportFields) {
      this.fields.push(
        mixedCurrencies && field.fixedCurrency
          ? { ...field, headerSuffix: undefined, fixedCurrency: undefined, currencyPrecisionField: 'mainCurrency' }
          : { ...field }
      );
    }
    this.prepareTableAndTranslate();
  }
}
