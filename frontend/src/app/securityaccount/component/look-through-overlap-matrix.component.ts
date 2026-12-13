import { Component, computed, effect, input, untracked } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import type { LookThroughOverlap } from '../../entities/view/look.through';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import { LookThroughOverlapMatrixRow, lookThroughOverlapMatrix } from '../model/look.through.display';

/**
 * Company overlap of every pair of held funds in percentage points, one row and one column per fund. The diagonal is
 * the identified share of the fund, the most it can overlap with any other fund. An empty cell is a pair that cannot
 * be compared; the list below the matrix names the reason.
 */
@Component({
  selector: 'look-through-overlap-matrix',
  template: `
    <configurable-table
      [data]="rows()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="idSecuritycurrency"
      [customSortFn]="customSorter"
      [multiSortMeta]="multiSortMeta"
      [valueGetterFn]="valueGetter"
      [contextMenuEnabled]="false"
      [scrollable]="false"
      [baseLocale]="baseLocale">
      <h5 caption>{{ 'COMPANY_OVERLAP' | translate }}</h5>
    </configurable-table>
  `,
  imports: [ConfigurableTableComponent, TranslateModule]
})
export class LookThroughOverlapMatrixComponent extends TableConfigBase {
  readonly overlap = input.required<LookThroughOverlap>();

  readonly rows = computed<LookThroughOverlapMatrixRow[]>(() => lookThroughOverlapMatrix(this.overlap()));

  constructor() {
    super();
    effect(() => {
      const overlap = this.overlap();
      untracked(() => this.buildColumns(overlap));
    });
  }

  /** One column per fund, headed by the fund's name, which is no NLS key and survives the translation pass. */
  private buildColumns(overlap: LookThroughOverlap): void {
    this.removeAllColumns();
    this.addColumn(DataType.String, 'name', 'NAME', true, false, { width: 220 });
    overlap.funds.forEach((fund) =>
      this.addColumn(DataType.Numeric, `f${fund.idSecuritycurrency}`, fund.name, true, false, {
        width: 90,
        headerSuffix: '%',
        maxFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION
      })
    );
    this.translateHeadersAndColumns();
    overlap.funds.forEach((fund, index) => (this.fields[index + 1].headerTranslated = fund.name + ' %'));
    this.notifyViewChanged();
  }
}
