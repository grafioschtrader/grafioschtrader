import { Component, signal } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { Observable, forkJoin, map, tap } from 'rxjs';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { AppHelper } from '../../lib/helper/app.helper';
import { HelpIds } from '../../lib/help/help.ids';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MergerApplyRequest, MergerDecision, MergerPreview } from '../model/security-action.model';
import { ApplyPanelStateComponent } from './apply-panel-state.component';
import { ApplyPanelBase } from './apply-panel.base';
import { MergerPreviewTableComponent } from './merger-preview-table.component';

/** Confirms the server's versioned merger preview with a separate decision for each securities account. */
@Component({
  selector: 'merger-apply-panel',
  imports: [TranslatePipe, MergerPreviewTableComponent, ApplyPanelStateComponent, SignalDynamicFormComponent],
  template: `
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
    <apply-panel-state
      loadingKey="MERGER_LOADING"
      [busy]="busy()"
      [loaded]="!!preview()"
      [failure]="failure()"
      (retry)="retry()" />
    <signal-dynamic-form [config]="config" [formConfig]="formConfig" (submitBt)="apply()" />
  `
})
export class MergerApplyPanelComponent extends ApplyPanelBase<MergerPreview> {
  protected override readonly helpId = HelpIds.HELP_BASEDATA_SECURITY_ACTION_MERGER;
  protected override readonly submitKey = 'APPLY_MERGER';
  readonly options = signal<ValueKeyHtmlSelectOptions[]>([]);
  readonly decisions = signal<Partial<Record<number, MergerDecision>>>({});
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

  /** A preview loaded again starts with the proposals of the server, because the refused plan was another one. */
  protected override fetchPreview(): Observable<MergerPreview> {
    this.decisions.set({});
    return forkJoin({
      preview: this.actions.previewMerger(this.actionId()),
      options: this.actions.getMergerDecisions()
    }).pipe(
      tap(({ options }) => this.options.set(options)),
      map(({ preview }) => preview)
    );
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

  apply(): void {
    const data = this.preview();
    if (!data || !this.canApply()) return;
    const decisions = data.accounts.map(({ idSecurityaccount, decision }) => ({
      idSecurityaccount,
      decision: this.decisions()[idSecurityaccount] ?? decision
    }));
    this.submit(
      this.actions.applyMerger(this.actionId(), { planVersion: data.planVersion, decisions }),
      (application) =>
        this.toast.showMessageI18n(InfoLevelType.SUCCESS, 'APPLY_MERGER_SUCCESS', {
          booked: application.bookedAccounts ?? 0,
          skipped: application.skippedAccounts ?? 0
        })
    );
  }
}
