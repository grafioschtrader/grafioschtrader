import { Component } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { Observable } from 'rxjs';
import { ColumnConfig } from '../../lib/datashowbase/column.config';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { AppHelper } from '../../lib/helper/app.helper';
import { Helper } from '../../lib/helper/helper';
import { HelpIds } from '../../lib/help/help.ids';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { IsinChangePreview, SecurityActionApplication } from '../model/security-action.model';
import { ApplyPanelStateComponent } from './apply-panel-state.component';
import { ApplyPanelBase } from './apply-panel.base';
import { IsinChangePreviewTableComponent } from './isin-change-preview-table.component';

/** Shows what an ISIN change does with the holdings and transactions of the tenant and applies it once confirmed. */
@Component({
  selector: 'isin-change-apply-panel',
  imports: [TranslatePipe, IsinChangePreviewTableComponent, ApplyPanelStateComponent, SignalDynamicFormComponent],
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
      <p>{{ 'ISIN_CHANGE_PREVIEW_HELP' | translate }}</p>
      <isin-change-preview-table [rows]="data.accounts" />
    }
    <apply-panel-state
      loadingKey="ISIN_CHANGE_LOADING"
      [busy]="busy()"
      [loaded]="!!preview()"
      [failure]="failure()"
      (retry)="retry()" />
    <signal-dynamic-form [config]="config" [formConfig]="formConfig" (submitBt)="apply()" />
  `
})
export class IsinChangeApplyPanelComponent extends ApplyPanelBase<IsinChangePreview> {
  protected override readonly helpId = HelpIds.HELP_BASEDATA_SECURITY_ACTION_ISIN_RENAME;
  protected override readonly submitKey = 'APPLY_ISIN_CHANGE';
  private readonly precision = { maxFractionDigits: this.gps.getMaxFractionDigits() };
  readonly summaryFields = [
    ShowRecordConfigBase.createColumnConfig(DataType.DateString, 'actionDate', 'ACTION_DATE'),
    ShowRecordConfigBase.createColumnConfig(DataType.String, 'oldIsin', 'ISIN_OLD'),
    ShowRecordConfigBase.createColumnConfig(DataType.String, 'newIsin', 'ISIN_NEW'),
    ShowRecordConfigBase.createColumnConfig(DataType.NumericInteger, 'fromFactor', 'FROM_FACTOR'),
    ShowRecordConfigBase.createColumnConfig(DataType.NumericInteger, 'toFactor', 'TO_FACTOR'),
    ShowRecordConfigBase.createColumnConfig(
      DataType.Numeric,
      'fractionPrice',
      'FRACTION_PRICE',
      true,
      false,
      this.precision
    ),
    ShowRecordConfigBase.createColumnConfig(DataType.Numeric, 'price', 'ISIN_CHANGE_PRICE', true, false, this.precision)
  ];

  protected override fetchPreview(): Observable<IsinChangePreview> {
    return this.actions.previewIsinChange(this.actionId());
  }

  /** Terms with what belongs to them: the name of a security, the currency, source and date of the price. */
  formatValue(data: IsinChangePreview, field: ColumnConfig): string {
    const value = AppHelper.getValueByPathWithField(this.gps, this.translateService, data, field, field.field);
    if (!value) return '';
    switch (field.field) {
      case 'oldIsin':
        return [data.oldName, value].filter(Boolean).join(' · ');
      case 'newIsin':
        return [data.newName, value].filter(Boolean).join(' · ');
      case 'fractionPrice':
        return value + ' ' + data.oldCurrency;
      case 'price':
        return [
          value + ' ' + data.oldCurrency,
          data.priceSource && this.translateService.instant(data.priceSource),
          data.priceDate && this.formatDate(data.priceDate)
        ]
          .filter(Boolean)
          .join(' · ');
      default:
        return value;
    }
  }

  apply(): void {
    const data = this.preview();
    if (!data || !this.canApply()) return;
    this.submit(this.actions.applyIsinChange(this.actionId(), { planVersion: data.planVersion }), (application) =>
      this.showOutcome(application)
    );
  }

  /**
   * Tells the outcome. When the pair was not priced with the close of the action date, the message names the price and
   * its source, so that an unexpected realized gain can be traced.
   */
  private showOutcome(application: SecurityActionApplication): void {
    if ((application.alreadyPerformedCount ?? 0) > 0) {
      this.toast.showMessageI18n(InfoLevelType.INFO, 'APPLY_ISIN_CHANGE_ALREADY_PERFORMED', {
        count: application.alreadyPerformedCount
      });
      return;
    }
    const price =
      application.pairPrice == null
        ? null
        : AppHelper.numberFormat(this.gps, application.pairPrice, this.gps.getMaxFractionDigits());
    if (price != null && application.pairPriceSource === 'FRACTION_EXCHANGE_VALUE') {
      this.toast.showMessageI18n(InfoLevelType.INFO, 'APPLY_ISIN_CHANGE_PRICE_FRACTION', { price });
    } else if (price != null && application.pairPriceSource === 'LAST_CLOSE_BEFORE') {
      this.toast.showMessageI18n(InfoLevelType.INFO, 'APPLY_ISIN_CHANGE_PRICE_LAST_CLOSE', {
        price,
        date: this.formatDate(application.pairPriceDate)
      });
    } else {
      this.toast.showMessageI18n(InfoLevelType.SUCCESS, 'APPLY_ISIN_CHANGE_SUCCESS');
    }
  }

  private formatDate(date: string | null | undefined): string {
    return Helper.formatDateValueAsString(date, this.gps.getDateFormat()) ?? '';
  }
}
