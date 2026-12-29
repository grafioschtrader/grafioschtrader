import { Component, computed, input } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { TableModule } from '@openng/optimus-ui/table';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { deliveredBy, eventKey, HintResolution, SecurityActionStep, statedBy } from '../model/security-action-hint';

/** Compares the terms GT has recorded with those of the sources, one row each. */
@Component({
  selector: 'contradicting-terms-table',
  imports: [TableModule, TranslatePipe],
  template: `
    <p-table [value]="rows()" [scrollable]="true" stripedRows>
      <ng-template #caption>
        <strong>{{ 'RESOLUTION_TERMS' | translate }}</strong>
      </ng-template>
      <ng-template #header>
        <tr>
          @for (field of fields; track field.field) {
            <th>{{ field.headerTranslated }}</th>
          }
        </tr>
      </ng-template>
      <ng-template #body let-row>
        <tr>
          @for (field of fields; track field.field) {
            <td>{{ getValueByPath(row, field) }}</td>
          }
        </tr>
      </ng-template>
    </p-table>
  `
})
export class ContradictingTermsTableComponent extends TableConfigBase {
  readonly resolution = input.required<HintResolution>();

  readonly rows = computed(() => {
    const row = (step: SecurityActionStep, termsSource: string) => ({
      ...step,
      termsSource,
      stepEvent: this.translateService.instant(eventKey(step.event)),
      // The cash amount has a column of its own
      deliveredSecurities: deliveredBy({ ...step, cashAmount: null }, () => '')
    });
    const { recorded, reported } = this.resolution();
    return [
      ...recorded.map((step) => row(step, this.translateService.instant('RESOLUTION_OWN_TERMS'))),
      ...reported.map((step) => row(step, statedBy(step)))
    ];
  });

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'termsSource', true, false);
    this.addColumnFeqH(DataType.DateString, 'actionDate', true, false);
    this.addColumn(DataType.String, 'stepEvent', 'SECURITY_ACTION', true, false);
    this.addColumnFeqH(DataType.String, 'deliveredSecurities', true, false);
    this.addColumnFeqH(DataType.Numeric, 'cashAmount', true, false, { maxFractionDigits: 6 });
    this.translateHeadersAndColumns();
  }
}
