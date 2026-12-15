import { Component, computed, effect, input, untracked } from '@angular/core';
import type { LookThroughOverlap } from '../../entities/view/look.through';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppSettings } from '../../shared/app.settings';
import { LookThroughOverlapPairRow, lookThroughOverlapPairs } from '../model/look.through.display';
import { LookThroughCommonCompanyTableComponent } from './look-through-common-company-table.component';

/**
 * The pairs of the overlap matrix: whether they are comparable, the overlap at company and at share class level, the
 * bound neither can exceed, and on expansion the largest companies both funds hold.
 */
@Component({
  selector: 'look-through-overlap-pair-table',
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
      [expandedRowTemplate]="common"
      [baseLocale]="baseLocale" />
    <ng-template #common let-row>
      <look-through-common-company-table [companies]="row.commonCompanies" />
    </ng-template>
  `,
  imports: [ConfigurableTableComponent, LookThroughCommonCompanyTableComponent]
})
export class LookThroughOverlapPairTableComponent extends TableConfigBase {
  readonly overlap = input.required<LookThroughOverlap>();

  readonly rows = computed<LookThroughOverlapPairRow[]>(() => lookThroughOverlapPairs(this.overlap()));

  readonly canExpand = (row: LookThroughOverlapPairRow): boolean => row.commonCompanies.length > 0;

  constructor() {
    super();
    this.addColumn(DataType.String, 'nameA', 'FUND_A', true, false, { width: 200 });
    this.addColumn(DataType.String, 'nameB', 'FUND_B', true, false, { width: 200 });
    this.addColumn(DataType.String, 'status', 'STATUS', true, false, { translateValues: TranslateValue.NORMAL });
    this.addColumnFeqH(DataType.Numeric, 'companyOverlap', true, false, this.percent());
    this.addColumnFeqH(DataType.Numeric, 'issueOverlap', true, true, this.percent());
    this.addColumn(DataType.Numeric, 'bound', 'OVERLAP_BOUND', true, true, this.percent());
    this.multiSortMeta.push({ field: 'companyOverlap', order: -1 });
    this.prepareTableAndTranslate();
    effect(() => {
      const rows = this.rows();
      untracked(() => this.createTranslatedValueStore(rows));
    });
  }

  private percent(): { headerSuffix: string; fixedFractionDigits: number } {
    return { headerSuffix: '%', fixedFractionDigits: AppSettings.FID_PERCENTAGE_FRACTION };
  }
}
