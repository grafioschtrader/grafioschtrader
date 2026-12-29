import { Component, input } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { TableModule } from '@openng/optimus-ui/table';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { IsinChangePreviewAccount } from '../model/security-action.model';

/** What applying an ISIN change does in each securities account of the tenant. The user has nothing to decide here. */
@Component({
  selector: 'isin-change-preview-table',
  imports: [TableModule, TranslatePipe],
  template: `
    <p-table [value]="rows()" dataKey="idSecurityaccount" [scrollable]="true" stripedRows>
      <ng-template #header>
        <tr>
          @for (field of fields; track field.field) {
            <th>{{ field.headerTranslated }}</th>
          }
          <th>{{ 'SPIN_OFF_CANDIDATES' | translate }}</th>
          <th>{{ 'ISIN_CHANGE_STEP' | translate }}</th>
        </tr>
      </ng-template>
      <ng-template #body let-row>
        <tr>
          @for (field of fields; track field.field) {
            <td>{{ getValueByPath(row, field) }}</td>
          }
          <td>
            @for (candidate of row.recognized; track candidate.idTransaction) {
              <div>
                {{ candidate.type | translate }} · {{ getValueByPath(candidate, timeField) }} ·
                {{ getValueByPath(candidate, unitsField) }} × {{ getValueByPath(candidate, priceField) }}
              </div>
            }
          </td>
          <td>{{ row.step | translate }}</td>
        </tr>
      </ng-template>
    </p-table>
  `
})
export class IsinChangePreviewTableComponent extends TableConfigBase {
  readonly rows = input.required<IsinChangePreviewAccount[]>();
  private readonly precision = { maxFractionDigits: this.gps.getMaxFractionDigits() };
  readonly timeField = ShowRecordConfigBase.createColumnConfig(DataType.DateTimeString, 'transactionTime', null);
  readonly unitsField = ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'units', null);
  readonly priceField = ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'quotation', null, true, false, {
    unitPrice: true,
    ...this.precision
  });

  constructor() {
    super();
    this.addColumn(DataType.String, 'accountName', 'SECURITYACCOUNT', true, false);
    this.addColumnFeqH(DataType.Numeric, 'units', true, false);
    this.addColumn(DataType.Numeric, 'newUnits', 'SUCCESSOR_UNITS', true, false, this.precision);
    this.addColumn(DataType.Numeric, 'fraction', 'SPIN_OFF_FRACTION', true, false, this.precision);
    this.addColumn(DataType.String, 'cashCurrency', 'CURRENCY_CASHACCOUNT', true, false);
    this.addColumnFeqH(DataType.Numeric, 'amount', true, false, { currencyPrecisionField: 'cashCurrency' });
    this.addColumnFeqH(DataType.NumericInteger, 'movedTransactions', true, false);
    this.translateHeadersAndColumns();
  }
}
