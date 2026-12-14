import { Component, effect, input, untracked } from '@angular/core';
import type { LookThroughIssue } from '../../entities/view/look.through';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';

/**
 * The equity issues and bond issuers of a company grouped by its company key, each with its kind, sector and part of
 * the direct, indirect and total amount of the company.
 */
@Component({
  selector: 'look-through-issue-table',
  template: `
    <configurable-table
      [data]="issues()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="rowId"
      [customSortFn]="customSorter"
      [multiSortMeta]="multiSortMeta"
      [valueGetterFn]="valueGetter"
      [contextMenuEnabled]="false"
      [scrollable]="false"
      [baseLocale]="baseLocale" />
  `,
  imports: [ConfigurableTableComponent]
})
export class LookThroughIssueTableComponent extends TableConfigBase {
  readonly issues = input.required<LookThroughIssue[]>();
  /** Main currency of the report. */
  readonly currency = input.required<string>();

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'rowType', true, false, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.String, 'isin', true, true, { width: 100 });
    this.addColumnFeqH(DataType.String, 'name', true, false, { width: 220 });
    this.addColumn(DataType.String, 'sector', 'ECONOMIC_SECTOR', true, false, {
      translateValues: TranslateValue.NORMAL
    });
    this.addColumnFeqH(DataType.String, 'countryCode', true, true, { width: 50 });
    this.addColumnFeqH(DataType.Numeric, 'direct', true, false, { templateName: 'greenRed' });
    this.addColumnFeqH(DataType.Numeric, 'throughFunds', true, false, { templateName: 'greenRed' });
    this.addColumnFeqH(DataType.Numeric, 'amount', true, false, { templateName: 'greenRed' });
    this.prepareTableAndTranslate();
    effect(() => {
      const currency = this.currency();
      const issues = this.issues();
      untracked(() => {
        ['direct', 'throughFunds', 'amount'].forEach((field) => {
          const column = this.requireColumnConfigByField(field);
          column.headerSuffix = currency;
          column.fixedCurrency = currency;
        });
        this.prepareTableAndTranslate();
        this.createTranslatedValueStore(issues);
      });
    });
  }
}
