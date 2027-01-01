import { Component, computed, input, output } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { TableModule } from '@openng/optimus-ui/table';
import { InputNumberModule } from '@openng/optimus-ui/inputnumber';
import { InputNumberRefreshDirective } from '../../lib/dynamic-form/components/form-input/input-number-refresh.directive';
import { FormsModule } from '@angular/forms';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import {
  SpinOffDecision,
  SpinOffPreviewAccount,
  SpinOffPreviewAccountTarget,
  SpinOffPreviewTarget
} from '../model/security-action.model';

/** A changed decision of one securities account. */
export interface SpinOffDecisionChange {
  idSecurityaccount: number;
  decision: SpinOffDecision;
}

/** A changed withheld tax of one target in one securities account. */
export interface SpinOffWithholdingChange {
  idSecurityaccount: number;
  idSecuritycurrency: number;
  taxAmount: number;
}

/**
 * Shows the proposed bookings per securities account with one decision for all targets of the account. Expanding a row
 * shows each target with units, fraction, amount, whether an own booking of it was found, and for a target taxed as a
 * distribution the field for the tax the bank withheld.
 */
@Component({
  selector: 'spin-off-preview-table',
  template: `
    <p-table [value]="rows()" dataKey="idSecurityaccount" [scrollable]="true" stripedRows>
      <ng-template #header>
        <tr>
          <th style="width: 2.5rem"></th>
          @for (field of fields; track field.field) {
            <th>{{ field.headerTranslated }}</th>
          }
          <th>{{ 'SPIN_OFF_CANDIDATES' | translate }}</th>
          <th>{{ 'SPIN_OFF_DECISION' | translate }}</th>
        </tr>
      </ng-template>
      <ng-template #body let-row let-expanded="expanded">
        <tr>
          <td>
            <button
              type="button"
              class="p-button p-button-text p-button-rounded"
              [pRowToggler]="row"
              [attr.aria-label]="'SPIN_OFF_TARGETS' | translate">
              <i [class]="expanded ? 'pi pi-chevron-down' : 'pi pi-chevron-right'"></i>
            </button>
          </td>
          @for (field of fields; track field.field) {
            <td>{{ getValueByPath(row, field) }}</td>
          }
          <td>
            @if (row.linked.length) {
              <div>{{ 'SPIN_OFF_LINKED_BOOKINGS' | translate }}:</div>
              <ul>
                @for (candidate of row.linked; track candidate.idTransaction) {
                  <li>{{ candidateText(candidate) }} · {{ candidate.type | translate }}</li>
                }
              </ul>
            }
            @if (row.parentCandidates.length) {
              <details>
                <summary>{{ 'SPIN_OFF_CANDIDATE_COUNT' | translate: { count: row.parentCandidates.length } }}</summary>
                <ul>
                  @for (candidate of row.parentCandidates; track candidate.idTransaction) {
                    <li>{{ candidateText(candidate) }} · {{ candidate.type | translate }}</li>
                  }
                </ul>
              </details>
            }
          </td>
          <td>
            <select
              class="form-select"
              [attr.aria-label]="('SPIN_OFF_DECISION' | translate) + ' ' + row.accountName"
              [value]="row.decision"
              [disabled]="busy()"
              (change)="decide(row, decision.value)"
              #decision>
              @for (option of row.linked.length ? options() : unlinkedOptions(); track option.key) {
                <option [value]="option.key" [selected]="option.key === row.decision">
                  {{ option.value | translate }}
                </option>
              }
            </select>
          </td>
        </tr>
      </ng-template>
      <ng-template #expandedrow let-row>
        <tr>
          <td [attr.colspan]="fields.length + 3">
            <table class="table table-sm mb-0">
              <thead>
                <tr>
                  <th>{{ 'NAME' | translate }}</th>
                  @for (field of targetFields; track field.field) {
                    <th>{{ field.headerTranslated }}</th>
                  }
                  <th>{{ 'SPIN_OFF_RECORDED_STATE' | translate }}</th>
                  <th>{{ 'TAX_COST' | translate }}</th>
                </tr>
              </thead>
              <tbody>
                @for (target of row.targets; track target.idSecuritycurrency) {
                  @let info = targetById().get(target.idSecuritycurrency);
                  <tr>
                    <td>{{ info?.name }}</td>
                    @for (field of targetFields; track field.field) {
                      <td>{{ getValueByPath(withCurrency(target, row), field) }}</td>
                    }
                    <td>
                      @if (target.recorded) {
                        <details>
                          <summary>{{ 'SPIN_OFF_RECORDED' | translate }}</summary>
                          <ul>
                            @for (candidate of target.candidates; track candidate.idTransaction) {
                              <li>{{ candidateText(candidate) }} · {{ candidate.type | translate }}</li>
                            }
                          </ul>
                        </details>
                      } @else {
                        {{ 'SPIN_OFF_MISSING' | translate }}
                      }
                    </td>
                    <td>
                      @if (info?.taxTreatmentDe === 'TAXABLE_DISTRIBUTION' && row.decision === 'BOOK') {
                        <p-inputNumber
                          [ngModel]="withheld()[row.idSecurityaccount + ':' + target.idSecuritycurrency] ?? null"
                          (ngModelChange)="withhold(row, target, $event)"
                          [min]="0"
                          [locale]="formLocale"
                          [maxFractionDigits]="2"
                          [disabled]="busy()"
                          [ariaLabel]="('TAX_COST' | translate) + ' ' + (info?.name ?? '')" />
                      }
                    </td>
                  </tr>
                }
              </tbody>
            </table>
          </td>
        </tr>
      </ng-template>
    </p-table>
  `,
  imports: [TableModule, TranslatePipe, InputNumberModule, InputNumberRefreshDirective, FormsModule]
})
export class SpinOffPreviewTableComponent extends TableConfigBase {
  readonly rows = input.required<SpinOffPreviewAccount[]>();
  readonly targets = input.required<SpinOffPreviewTarget[]>();
  readonly options = input.required<ValueKeyHtmlSelectOptions[]>();
  /** Withheld tax by securities account and target, keyed "idSecurityaccount:idSecuritycurrency" */
  readonly withheld = input<Record<string, number>>({});
  readonly busy = input(false);
  readonly decisionChanged = output<SpinOffDecisionChange>();
  readonly withholdingChanged = output<SpinOffWithholdingChange>();
  /** LINK is offered only where the server recognized the own bookings. */
  readonly unlinkedOptions = computed(() => this.options().filter((option) => option.key !== 'LINK'));
  readonly targetById = computed(() => new Map(this.targets().map((t) => [t.idSecuritycurrency, t])));

  /** Columns of the targets of an expanded account. */
  readonly targetFields = [
    ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'units', 'SPIN_OFF_CHILD_UNITS'),
    ShowRecordConfigBase.createColumnConfig(DataType.NumericShowZero, 'fraction', 'SPIN_OFF_FRACTION'),
    ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'rate', 'SPIN_OFF_CHILD_FX', true, false, {
      maxFractionDigits: this.gps.getMaxFractionDigits()
    }),
    ShowRecordConfigBase.createColumnConfig(DataType.NumericShowZero, 'amount', 'SPIN_OFF_CHILD', true, false, {
      currencyPrecisionField: 'cashCurrency'
    }),
    ShowRecordConfigBase.createColumnConfig(
      DataType.Numeric,
      'roundingDiff',
      'CASHACCOUNT_ROUNDING_DIFF',
      true,
      false,
      {
        currencyPrecisionField: 'cashCurrency'
      }
    )
  ];
  private readonly candidateTimeField = ShowRecordConfigBase.createColumnConfig(
    DataType.DateTimeString,
    'transactionTime',
    null
  );
  private readonly candidateUnitsField = ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'units', null);

  constructor() {
    super();
    this.addColumn(DataType.String, 'accountName', 'SECURITYACCOUNT', true, false);
    this.addColumn(DataType.Numeric, 'parentUnits', 'SPIN_OFF_PARENT_UNITS', true, false);
    this.addColumn(DataType.String, 'cashCurrency', 'CURRENCY_CASHACCOUNT', true, false);
    // Exchange rate with the precision of the exchange rate column of the transaction tables
    this.addColumn(DataType.Numeric, 'parentRate', 'SPIN_OFF_PARENT_FX', true, false, {
      maxFractionDigits: this.gps.getMaxFractionDigits()
    });
    this.addColumn(DataType.NumericShowZero, 'saleAmount', 'SPIN_OFF_SALE', true, false, {
      currencyPrecisionField: 'cashCurrency'
    });
    this.addColumn(DataType.NumericShowZero, 'repurchaseAmount', 'SPIN_OFF_REPURCHASE', true, false, {
      currencyPrecisionField: 'cashCurrency'
    });
    this.translateHeadersAndColumns();
    this.translateService
      .get(this.targetFields.map((field) => field.headerKey).filter((key): key is string => !!key))
      .subscribe((translations: Record<string, string>) => {
        this.targetFields.forEach((field) => (field.headerTranslated = translations[field.headerKey ?? '']));
        this.notifyViewChanged();
      });
  }

  /** A target row with the cash currency of its account, which sets the precision of its amounts. */
  withCurrency(target: SpinOffPreviewAccountTarget, row: SpinOffPreviewAccount): object {
    return { ...target, cashCurrency: row.cashCurrency };
  }

  candidateText(candidate: { transactionTime: string; units: number | null }): string {
    const time = this.getValueByPath(candidate, this.candidateTimeField);
    return candidate.units == null ? time : time + ' · ' + this.getValueByPath(candidate, this.candidateUnitsField);
  }

  decide(row: SpinOffPreviewAccount, decision: string): void {
    if (decision === 'BOOK' || decision === 'SKIP' || (decision === 'LINK' && row.linked.length)) {
      this.decisionChanged.emit({ idSecurityaccount: row.idSecurityaccount, decision });
    }
  }

  withhold(row: SpinOffPreviewAccount, target: SpinOffPreviewAccountTarget, taxAmount: number | null): void {
    this.withholdingChanged.emit({
      idSecurityaccount: row.idSecurityaccount,
      idSecuritycurrency: target.idSecuritycurrency,
      taxAmount: taxAmount ?? 0
    });
  }
}
