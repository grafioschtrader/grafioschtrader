import { Component, OnInit, inject, input, signal } from '@angular/core';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { forkJoin } from 'rxjs';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { SimpleFormEditBase } from '../../lib/edit/simple.form.edit.base';
import { AppHelper } from '../../lib/helper/app.helper';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { HelpIds } from '../../lib/help/help.ids';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { MergerApplyRequest, MergerDecision, MergerPreview } from '../model/security-action.model';
import { SecurityActionService } from '../service/security-action.service';
import { MergerPreviewTableComponent } from './merger-preview-table.component';

/** Confirms the server's versioned merger preview with a separate decision for each securities account. */
@Component({
  selector: 'merger-apply-dialog',
  imports: [DialogModule, TranslatePipe, MergerPreviewTableComponent, SignalDynamicFormComponent],
  template: `
    <p-dialog
      [header]="'APPLY_MERGER' | translate"
      [visible]="visibleDialog()"
      [style]="{ width: '90rem', maxWidth: '96vw' }"
      [modal]="true"
      (onShow)="onShow($event)"
      (onHide)="onHide($event)">
      @if (preview(); as data) {
        @for (field of summaryFields; track field.field) {
          @if (formatValue(data, field); as value) {
            <div class="row">
              <div class="col-md-5 showlabel text-end">{{ field.headerKey | translate }}:</div>
              <div class="col-md-7 nopadding wrap">{{ value }}</div>
            </div>
          }
        }
        <merger-preview-table
          [rows]="data.accounts"
          [options]="options()"
          [decisions]="decisions()"
          [busy]="busy()"
          (decisionChanged)="setDecision($event)" />
      }
      @if (busy()) {
        <p role="status">{{ 'MERGER_LOADING' | translate }}</p>
      }
      <signal-dynamic-form [config]="config" [formConfig]="formConfig" (submitBt)="apply()" />
    </p-dialog>
  `
})
export class MergerApplyDialogComponent
  extends SimpleFormEditBase<SignalDynamicFormComponent<Record<string, never>>>
  implements OnInit
{
  readonly actionId = input.required<number>();
  readonly preview = signal<MergerPreview | null>(null);
  readonly options = signal<ValueKeyHtmlSelectOptions[]>([]);
  readonly decisions = signal<Partial<Record<number, MergerDecision>>>({});
  readonly busy = signal(false);
  private readonly actions = inject(SecurityActionService);
  private readonly toast = inject(MessageToastService);
  private readonly translateService = inject(TranslateService);
  private readonly precision = { maxFractionDigits: this.gps.getMaxFractionDigits() };
  readonly summaryFields = [
    ShowRecordConfigBase.createColumnConfig(DataType.DateString, 'actionDate', 'ACTION_DATE'),
    ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'cashAmount', 'CASH_AMOUNT', true, false, this.precision),
    ShowRecordConfigBase.createColumnConfig(DataType.String, 'successorName', 'SUCCESSOR_NAME'),
    ShowRecordConfigBase.createColumnConfig(DataType.NumericInteger, 'fromFactor', 'FROM_FACTOR'),
    ShowRecordConfigBase.createColumnConfig(DataType.NumericInteger, 'toFactor', 'TO_FACTOR'),
    ShowRecordConfigBase.createColumnConfig(
      DataType.Numeric,
      'successorClose',
      'SUCCESSOR_CLOSE',
      true,
      false,
      this.precision
    ),
    ShowRecordConfigBase.createColumnConfig(DataType.DateString, 'successorPriceDate', 'SUCCESSOR_PRICE_DATE'),
    ShowRecordConfigBase.createColumnConfig(
      DataType.Numeric,
      'fractionPrice',
      'FRACTION_PRICE',
      true,
      false,
      this.precision
    )
  ];

  /** Opens the help page for the merger workflow. */
  constructor() {
    super(HelpIds.HELP_BASEDATA_SECURITY_ACTION_MERGER);
  }

  ngOnInit(): void {
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 4, this.helpLink.bind(this));
    this.config = [DynamicFieldHelper.createSubmitButton('APPLY_MERGER')];
  }

  protected override initialize(): void {
    this.load();
  }

  /** Show only applicable terms, in the trading currency of the respective instrument. */
  formatValue(data: MergerPreview, field: ColumnConfig): string {
    const value = AppHelper.getValueByPathWithField(this.gps, this.translateService, data, field, field.field);
    if (!value) return '';
    switch (field.field) {
      case 'cashAmount':
        return value + ' ' + data.oldCurrency;
      case 'successorName':
        return [value, data.successorIsin].filter(Boolean).join(' · ');
      case 'fractionPrice':
      case 'successorClose':
        return value + ' ' + data.successorCurrency;
      default:
        return value;
    }
  }

  setDecision(change: MergerApplyRequest['decisions'][number]): void {
    this.decisions.update((values) => ({ ...values, [change.idSecurityaccount]: change.decision }));
  }

  /** Submit only the confirmed plan version and choices. Reload a refused plan for a fresh review. */
  apply(): void {
    const data = this.preview();
    if (this.busy() || !data?.accounts.length) return;
    this.setBusy(true);
    const decisions = data.accounts.map(({ idSecurityaccount, decision }) => ({
      idSecurityaccount,
      decision: this.decisions()[idSecurityaccount] ?? decision
    }));
    this.actions
      .applyMerger(this.actionId(), { planVersion: data.planVersion, decisions })
      .pipe(this.untilDialogClosed())
      .subscribe({
        next: (application) => {
          this.toast.showMessageI18n(InfoLevelType.SUCCESS, 'APPLY_MERGER_SUCCESS', {
            booked: application.bookedAccounts ?? 0,
            skipped: application.skippedAccounts ?? 0
          });
          this.closeDialog.emit(new ProcessedActionData(ProcessedAction.CREATED));
        },
        error: () => this.load()
      });
  }

  private load(): void {
    this.preview.set(null);
    this.decisions.set({});
    this.setBusy(true);
    forkJoin({ preview: this.actions.previewMerger(this.actionId()), options: this.actions.getMergerDecisions() })
      .pipe(this.untilDialogClosed())
      .subscribe({
        next: ({ preview, options }) => {
          this.options.set(options);
          this.preview.set(preview);
          this.setBusy(false);
        },
        error: () => this.setBusy(false)
      });
  }

  private setBusy(busy: boolean): void {
    this.busy.set(busy);
    if (!busy) this.form().enableSubmit();
    this.form().setButtonState('submit', { disabled: busy || !this.preview()?.accounts.length });
  }
}
