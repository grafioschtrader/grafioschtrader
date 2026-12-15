import { Component, computed, effect, input, untracked } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import type { LookThroughClassAmount } from '../../entities/view/look.through';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import { assetclassLabelKey } from '../model/sector.allocation.display';

interface ClassAmountDisplayRow extends LookThroughClassAmount {
  assetclassLabel: string;
}

/**
 * Exposure of one company across reporting asset classes: shown as the other classes in the BY_ASSETCLASS detail and as
 * the full class breakdown in the BY_COMPANY detail.
 */
@Component({
  selector: 'look-through-class-amount-table',
  template: `
    <configurable-table
      [data]="rows()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="assetclassLabel"
      [customSortFn]="customSorter"
      [multiSortMeta]="multiSortMeta"
      [valueGetterFn]="valueGetter"
      [contextMenuEnabled]="false"
      [scrollable]="false"
      [baseLocale]="baseLocale">
      <h6 caption>{{ captionKey() | translate }}</h6>
    </configurable-table>
  `,
  imports: [ConfigurableTableComponent, TranslateModule]
})
export class LookThroughClassAmountTableComponent extends TableConfigBase {
  readonly classAmounts = input.required<LookThroughClassAmount[]>();
  /** Main currency of the report. */
  readonly currency = input.required<string>();
  /** Translation key of the table caption. */
  readonly captionKey = input.required<string>();

  readonly rows = computed<ClassAmountDisplayRow[]>(() =>
    this.classAmounts().map((entry) => ({
      ...entry,
      assetclassLabel: assetclassLabelKey(entry.assetclassType)
    }))
  );

  constructor() {
    super();
    this.addColumn(DataType.String, 'assetclassLabel', 'ASSETCLASS', true, false, {
      width: 220,
      translateValues: TranslateValue.NORMAL
    });
    this.addColumnFeqH(DataType.Numeric, 'amount', true, false, { templateName: 'greenRed' });
    this.addColumn(DataType.Numeric, 'percentage', 'SHARE_OF_TOTAL_PERCENTAGE', true, false, {
      fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION,
      templateName: 'greenRed'
    });
    this.prepareTableAndTranslate();
    effect(() => {
      const currency = this.currency();
      const rows = this.rows();
      untracked(() => {
        const amount = this.requireColumnConfigByField('amount');
        amount.headerSuffix = currency;
        amount.fixedCurrency = currency;
        this.prepareTableAndTranslate();
        this.createTranslatedValueStore(rows);
      });
    });
  }
}
