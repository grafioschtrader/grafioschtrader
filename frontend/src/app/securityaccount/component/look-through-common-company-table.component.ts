import { Component, input } from '@angular/core';
import type { LookThroughCommonCompany } from '../../entities/view/look.through';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';

/** The largest companies two funds both hold, with the weight of each company in either fund. */
@Component({
  selector: 'look-through-common-company-table',
  template: `
    <configurable-table
      [data]="companies()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="name"
      [customSortFn]="customSorter"
      [multiSortMeta]="multiSortMeta"
      [valueGetterFn]="valueGetter"
      [contextMenuEnabled]="false"
      [scrollable]="false"
      [baseLocale]="baseLocale" />
  `,
  imports: [ConfigurableTableComponent]
})
export class LookThroughCommonCompanyTableComponent extends TableConfigBase {
  readonly companies = input.required<LookThroughCommonCompany[]>();

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'name', true, false, { width: 220 });
    this.addColumnFeqH(DataType.String, 'isin', true, false, { width: 100 });
    this.addColumnFeqH(DataType.String, 'companyKey', true, true);
    this.addColumnFeqH(DataType.Numeric, 'percentageA', true, false, {
      headerSuffix: '%',
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION
    });
    this.addColumnFeqH(DataType.Numeric, 'percentageB', true, false, {
      headerSuffix: '%',
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION
    });
    this.prepareTableAndTranslate();
  }
}
