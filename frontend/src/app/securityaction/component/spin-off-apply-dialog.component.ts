import { Component, OnInit, inject, input, signal } from '@angular/core';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ConfirmationService } from '@openng/optimus-ui/api';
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
import { SpinOffAccountDecision, SpinOffDecision, SpinOffPreview } from '../model/security-action.model';
import { SecurityActionService } from '../service/security-action.service';
import {
  SpinOffDecisionChange,
  SpinOffPreviewTableComponent,
  SpinOffWithholdingChange
} from './spin-off-preview-table.component';
import { SpinOffPreviewTargetTableComponent } from './spin-off-preview-target-table.component';

/**
 * Presents the current tenant's spin-off preview, one decision per securities account for all targets together, and
 * applies it with the plan version of the preview, so that the server refuses when anything changed meanwhile. The
 * dialog then loads the preview again by itself and keeps the entries of the user.
 */
@Component({
  selector: 'spin-off-apply-dialog',
  template: `
    <p-dialog
      [header]="'APPLY_SPIN_OFF' | translate"
      [visible]="visibleDialog()"
      [style]="{ width: '80rem', maxWidth: '96vw' }"
      [modal]="true"
      (onShow)="onShow($event)"
      (onHide)="onHide($event)">
      @if (preview(); as data) {
        @for (field of summaryFields; track field.field) {
          <div class="row">
            <div class="col-md-5 showlabel text-end">{{ field.headerTranslated }}:</div>
            <div class="col-md-7 nopadding wrap">{{ formatValue(data, field) }} {{ currencyOf(data, field) }}</div>
          </div>
        }
        <spin-off-preview-target-table [targets]="data.targets" />
        <p>{{ 'SPIN_OFF_PREVIEW_HELP' | translate }}</p>
        <spin-off-preview-table
          [rows]="data.accounts"
          [targets]="data.targets"
          [options]="options()"
          [withheld]="withheld()"
          [busy]="busy()"
          (decisionChanged)="setDecision($event)"
          (withholdingChanged)="setWithholding($event)" />
      }
      @if (busy()) {
        <p role="status">{{ 'SPIN_OFF_LOADING' | translate }}</p>
      }
      <signal-dynamic-form [config]="config" [formConfig]="formConfig" (submitBt)="apply()" />
    </p-dialog>
  `,
  imports: [
    DialogModule,
    TranslateModule,
    SpinOffPreviewTableComponent,
    SpinOffPreviewTargetTableComponent,
    SignalDynamicFormComponent
  ]
})
export class SpinOffApplyDialogComponent
  extends SimpleFormEditBase<SignalDynamicFormComponent<Record<string, never>>>
  implements OnInit
{
  readonly actionId = input.required<number>();
  readonly preview = signal<SpinOffPreview | null>(null);
  readonly options = signal<ValueKeyHtmlSelectOptions[]>([]);
  /** Withheld tax by "idSecurityaccount:idSecuritycurrency", in the currency of the cash account */
  readonly withheld = signal<Record<string, number>>({});
  readonly busy = signal(false);
  private readonly actions = inject(SecurityActionService);
  private readonly toast = inject(MessageToastService);
  private readonly translateService = inject(TranslateService);
  private readonly confirmationService = inject(ConfirmationService);
  /** The decision the server proposed for each account; SKIP means own bookings of the spin-off were found */
  private proposedDecisions = new Map<number, SpinOffDecision>();

  /** The values shown above the tables, formatted with the data types of GT. */
  readonly summaryFields: ColumnConfig[] = [
    ShowRecordConfigBase.createColumnConfig(DataType.DateString, 'actionDate', 'ACTION_DATE'),
    ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'parentClose', 'SPIN_OFF_PARENT_CLOSE', true, false, {
      unitPrice: true,
      maxFractionDigits: this.gps.getMaxFractionDigits()
    })
  ];

  constructor() {
    super(HelpIds.HELP_BASEDATA_SECURITY_ACTION_SPIN_OFF);
  }

  /** Formats a value of the preview with the data type of its column configuration. */
  formatValue(preview: SpinOffPreview, field: ColumnConfig): string {
    return AppHelper.getValueByPathWithField(this.gps, this.translateService, preview, field, field.field);
  }

  /** The currency the parent close is quoted in, empty for the other values. */
  currencyOf(preview: SpinOffPreview, field: ColumnConfig): string {
    return field.field === 'parentClose' ? preview.parentCurrency : '';
  }

  ngOnInit(): void {
    const headerKeys = this.summaryFields.map((field) => field.headerKey).filter((key): key is string => !!key);
    this.translateService.get(headerKeys).subscribe((translations: Record<string, string>) => {
      this.summaryFields.forEach((field) => (field.headerTranslated = translations[field.headerKey ?? '']));
      this.viewChanged();
    });
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 4, this.helpLink.bind(this));
    this.config = [DynamicFieldHelper.createSubmitButton('APPLY_SPIN_OFF')];
  }

  protected override initialize(): void {
    this.load();
  }

  setDecision(change: SpinOffDecisionChange): void {
    this.preview.update(
      (preview) =>
        preview && {
          ...preview,
          accounts: preview.accounts.map((row) =>
            row.idSecurityaccount === change.idSecurityaccount ? { ...row, decision: change.decision } : row
          )
        }
    );
  }

  setWithholding(change: SpinOffWithholdingChange): void {
    this.withheld.update((withheld) => ({
      ...withheld,
      [change.idSecurityaccount + ':' + change.idSecuritycurrency]: change.taxAmount
    }));
  }

  /**
   * Applies the decisions. Booking an account in which own bookings of the spin-off were found asks for confirmation
   * that these bookings are cleaned up, because they would otherwise count twice.
   */
  apply(): void {
    const preview = this.preview();
    if (this.busy() || !preview?.accounts.length) return;
    const recordedButBooked = preview.accounts.filter(
      (row) => row.decision === 'BOOK' && this.proposedDecisions.get(row.idSecurityaccount) === 'SKIP'
    );
    if (recordedButBooked.length === 0) {
      this.submitDecisions(preview);
      return;
    }
    this.confirmationService.confirm({
      header: this.translateService.instant('APPLY_SPIN_OFF'),
      message: this.translateService.instant('SPIN_OFF_BOOK_RECORDED_CONFIRM', {
        accounts: recordedButBooked.map((row) => row.accountName).join(', ')
      }),
      accept: () => this.submitDecisions(preview),
      reject: () => this.form().enableSubmit()
    });
  }

  private submitDecisions(preview: SpinOffPreview): void {
    this.setBusy(true);
    const withheld = this.withheld();
    const distributions = new Set(
      preview.targets.filter((t) => t.taxTreatmentDe === 'TAXABLE_DISTRIBUTION').map((t) => t.idSecuritycurrency)
    );
    const decisions: SpinOffAccountDecision[] = preview.accounts.map((row) => ({
      idSecurityaccount: row.idSecurityaccount,
      decision: row.decision,
      withholdings:
        row.decision !== 'BOOK'
          ? []
          : row.targets
              .filter((t) => distributions.has(t.idSecuritycurrency))
              .map((t) => ({
                idSecuritycurrency: t.idSecuritycurrency,
                taxAmount: withheld[row.idSecurityaccount + ':' + t.idSecuritycurrency] ?? 0
              }))
              .filter((w) => w.taxAmount > 0)
    }));
    this.actions
      .applySecurityAction(this.actionId(), { planVersion: preview.planVersion, decisions })
      .pipe(this.untilDialogClosed())
      .subscribe({
        next: (application) => {
          this.toast.showMessageI18n(InfoLevelType.SUCCESS, 'APPLY_SPIN_OFF_SUCCESS', {
            booked: application.bookedAccounts ?? 0,
            skipped: application.skippedAccounts ?? 0
          });
          this.closeDialog.emit(new ProcessedActionData(ProcessedAction.CREATED));
        },
        error: () => this.load(true)
      });
  }

  /**
   * Loads the preview. After a refused booking, for example because holdings or prices changed meanwhile, the preview is
   * loaded again with the decisions and withheld taxes the user entered, so that only a changed account needs a look.
   *
   * @param keepEntries true to carry the decisions and withheld taxes over to the new preview
   */
  private load(keepEntries = false): void {
    const previous = keepEntries ? this.preview() : null;
    const decisions = new Map(previous?.accounts.map((row) => [row.idSecurityaccount, row.decision]) ?? []);
    if (!keepEntries) {
      this.withheld.set({});
    }
    this.preview.set(null);
    this.setBusy(true);
    forkJoin({ preview: this.actions.previewSpinOff(this.actionId()), options: this.actions.getSpinOffDecisions() })
      .pipe(this.untilDialogClosed())
      .subscribe({
        next: ({ preview, options }) => {
          this.proposedDecisions = new Map(preview.accounts.map((row) => [row.idSecurityaccount, row.decision]));
          this.preview.set({
            ...preview,
            accounts: preview.accounts.map((row) => ({
              ...row,
              decision: decisions.get(row.idSecurityaccount) ?? row.decision
            }))
          });
          this.options.set(options);
          this.setBusy(false);
        },
        error: () => this.setBusy(false)
      });
  }

  private setBusy(busy: boolean): void {
    this.busy.set(busy);
    if (!busy) {
      this.form().enableSubmit();
    }
    this.form().setButtonState('submit', { disabled: busy || !this.preview()?.accounts.length });
  }
}
