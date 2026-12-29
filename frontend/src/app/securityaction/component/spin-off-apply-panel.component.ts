import { Component, computed, inject, signal } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { ConfirmationService } from '@openng/optimus-ui/api';
import { Observable, forkJoin, map, tap } from 'rxjs';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { AppHelper } from '../../lib/helper/app.helper';
import { HelpIds } from '../../lib/help/help.ids';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { SpinOffAccountDecision, SpinOffDecision, SpinOffPreview } from '../model/security-action.model';
import { withDecisionsOf } from '../model/spin-off-decision';
import { ApplyPanelStateComponent } from './apply-panel-state.component';
import { ApplyPanelBase } from './apply-panel.base';
import {
  SpinOffDecisionChange,
  SpinOffPreviewTableComponent,
  SpinOffWithholdingChange
} from './spin-off-preview-table.component';
import { SpinOffPreviewTargetTableComponent } from './spin-off-preview-target-table.component';

/**
 * Presents the current tenant's spin-off preview with one decision per securities account for all targets together. A
 * preview loaded again after a refusal keeps the entries of the user, so that only a changed account needs a look.
 */
@Component({
  selector: 'spin-off-apply-panel',
  imports: [
    TranslatePipe,
    SpinOffPreviewTableComponent,
    SpinOffPreviewTargetTableComponent,
    ApplyPanelStateComponent,
    SignalDynamicFormComponent
  ],
  template: `
    @if (preview(); as data) {
      @for (field of summaryFields; track field.field) {
        <div class="row">
          <div class="col-md-5 showlabel text-end">{{ field.headerKey | translate }}:</div>
          <div class="col-md-7 nopadding wrap">{{ formatValue(data, field) }} {{ currencyOf(data, field) }}</div>
        </div>
      }
      <spin-off-preview-target-table [targets]="data.targets" />
      <p>{{ 'SPIN_OFF_PREVIEW_HELP' | translate }}</p>
      @if (linkOffered()) {
        <p>{{ 'SPIN_OFF_LINK_HELP' | translate }}</p>
      }
      <spin-off-preview-table
        [rows]="data.accounts"
        [targets]="data.targets"
        [options]="options()"
        [withheld]="withheld()"
        [busy]="busy()"
        (decisionChanged)="setDecision($event)"
        (withholdingChanged)="setWithholding($event)" />
    }
    <apply-panel-state
      loadingKey="SPIN_OFF_LOADING"
      [busy]="busy()"
      [loaded]="!!preview()"
      [failure]="failure()"
      (retry)="retry()" />
    <signal-dynamic-form [config]="config" [formConfig]="formConfig" (submitBt)="apply()" />
  `
})
export class SpinOffApplyPanelComponent extends ApplyPanelBase<SpinOffPreview> {
  protected override readonly helpId = HelpIds.HELP_BASEDATA_SECURITY_ACTION_SPIN_OFF;
  protected override readonly submitKey = 'APPLY_SPIN_OFF';
  readonly options = signal<ValueKeyHtmlSelectOptions[]>([]);
  /** Withheld tax by "idSecurityaccount:idSecuritycurrency", in the currency of the cash account */
  readonly withheld = signal<Record<string, number>>({});
  readonly linkOffered = computed(() => !!this.preview()?.accounts.some((row) => row.linked.length));
  private readonly confirmationService = inject(ConfirmationService);
  /** The decision the server proposed for each account; anything but BOOK means own bookings were found */
  private proposedDecisions = new Map<number, SpinOffDecision>();

  /** The values shown above the tables, formatted with the data types of GT. */
  readonly summaryFields: ColumnConfig[] = [
    ShowRecordConfigBase.createColumnConfig(DataType.DateString, 'actionDate', 'ACTION_DATE'),
    ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'parentClose', 'SPIN_OFF_PARENT_CLOSE', true, false, {
      unitPrice: true,
      maxFractionDigits: this.gps.getMaxFractionDigits()
    })
  ];

  /** Formats a value of the preview with the data type of its column configuration. */
  formatValue(preview: SpinOffPreview, field: ColumnConfig): string {
    return AppHelper.getValueByPathWithField(this.gps, this.translateService, preview, field, field.field);
  }

  /** The currency the parent close is quoted in, empty for the other values. */
  currencyOf(preview: SpinOffPreview, field: ColumnConfig): string {
    return field.field === 'parentClose' ? preview.parentCurrency : '';
  }

  protected override fetchPreview(): Observable<SpinOffPreview> {
    return forkJoin({
      preview: this.actions.previewSpinOff(this.actionId()),
      options: this.actions.getSpinOffDecisions()
    }).pipe(
      tap(({ options }) => this.options.set(options)),
      map(({ preview }) => preview)
    );
  }

  protected override withEntries(preview: SpinOffPreview, previous: SpinOffPreview | null): SpinOffPreview {
    this.proposedDecisions = new Map(preview.accounts.map((row) => [row.idSecurityaccount, row.decision]));
    return { ...preview, accounts: withDecisionsOf(preview.accounts, previous?.accounts ?? []) };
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
    if (!preview || !this.canApply()) return;
    const recordedButBooked = preview.accounts.filter(
      (row) => row.decision === 'BOOK' && this.proposedDecisions.get(row.idSecurityaccount) !== 'BOOK'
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
    this.submit(
      this.actions.applySpinOff(this.actionId(), { planVersion: preview.planVersion, decisions }),
      (application) =>
        this.toast.showMessageI18n(InfoLevelType.SUCCESS, 'APPLY_SPIN_OFF_SUCCESS', {
          booked: application.bookedAccounts ?? 0,
          skipped: application.skippedAccounts ?? 0
        })
    );
  }
}
