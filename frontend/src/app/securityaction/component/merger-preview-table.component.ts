import { Component, computed, input, output } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { TableModule } from '@openng/optimus-ui/table';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { MergerDecision, MergerPreviewAccount, MergerApplyRequest } from '../model/security-action.model';

/** The proposed transactions and the tenant's choice for each entitled securities account. */
@Component({
  selector: 'merger-preview-table',
  imports: [TableModule, TranslatePipe],
  template: `
    <p-table [value]="accounts()" dataKey="idSecurityaccount" [scrollable]="true" stripedRows>
      <ng-template #header>
        <tr>
          @for (field of fields; track field.field) {
            <th>{{ field.headerTranslated }}</th>
          }
          <th>{{ 'SPIN_OFF_CANDIDATES' | translate }}</th>
          <th>{{ 'SPIN_OFF_DECISION' | translate }}</th>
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
          <td>
            <select
              class="form-select"
              #choice
              [attr.aria-label]="('SPIN_OFF_DECISION' | translate) + ' ' + row.accountName"
              [disabled]="busy()"
              (change)="decide(row, choice.value)">
              @for (option of row.options; track option.key) {
                <option
                  [value]="option.key"
                  [selected]="option.key === (decisions()[row.idSecurityaccount] ?? row.decision)">
                  {{ option.value | translate }}
                </option>
              }
            </select>
          </td>
        </tr>
      </ng-template>
    </p-table>
  `
})
export class MergerPreviewTableComponent extends TableConfigBase {
  readonly rows = input.required<MergerPreviewAccount[]>();
  readonly options = input.required<ValueKeyHtmlSelectOptions[]>();
  readonly decisions = input.required<Partial<Record<number, MergerDecision>>>();
  readonly busy = input(false);
  readonly decisionChanged = output<MergerApplyRequest['decisions'][number]>();
  readonly accounts = computed(() =>
    this.rows().map((row) => ({
      ...row,
      options: this.options().filter((option) => option.key !== 'LINK' || row.decision === 'LINK'),
      recognized: row.candidates.filter((c) => c.idTransaction === row.linkSale || c.idTransaction === row.linkPurchase)
    }))
  );
  readonly timeField = ShowRecordConfigBase.createColumnConfig(DataType.DateTimeString, 'transactionTime', null);
  readonly unitsField = ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'units', null);
  readonly priceField = ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'quotation', null, true, false, {
    unitPrice: true,
    maxFractionDigits: this.gps.getMaxFractionDigits()
  });

  /** All cash legs are in the account currency, even when the successor trades in a different one. */
  constructor() {
    super();
    this.addColumn(DataType.String, 'accountName', 'SECURITYACCOUNT', true, false);
    this.addColumn(DataType.String, 'cashCurrency', 'CURRENCY_CASHACCOUNT', true, false);
    this.addColumnFeqH(DataType.Numeric, 'units', true, false);
    this.addColumnFeqH(DataType.NumericShowZero, 'successorUnits', true, false, {
      maxFractionDigits: this.gps.getMaxFractionDigits()
    });
    this.addColumn(DataType.NumericShowZero, 'fraction', 'SPIN_OFF_FRACTION', true, false, {
      maxFractionDigits: this.gps.getMaxFractionDigits()
    });
    const money = { currencyPrecisionField: 'cashCurrency' };
    for (const field of ['cashPart', 'saleAmount', 'purchaseAmount', 'fractionAmount']) {
      this.addColumnFeqH(DataType.NumericShowZero, field, true, false, money);
    }
    this.addColumn(DataType.Numeric, 'roundingDiff', 'CASHACCOUNT_ROUNDING_DIFF', true, false, money);
    this.translateHeadersAndColumns();
  }

  /** Keep the original proposal so LINK remains available if the user switches away and back. */
  decide(row: MergerPreviewAccount, decision: string): void {
    if (decision === 'BOOK' || decision === 'SKIP' || (decision === 'LINK' && row.decision === 'LINK')) {
      this.decisionChanged.emit({ idSecurityaccount: row.idSecurityaccount, decision });
    }
  }
}
