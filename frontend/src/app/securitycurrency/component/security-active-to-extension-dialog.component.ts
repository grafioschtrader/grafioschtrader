import { Component, inject, input, OnInit } from '@angular/core';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { DialogModule } from '@openng/optimus-ui/dialog';
import moment from 'moment';
import { BaseSettings } from '../../lib/base.settings';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { SimpleFormEditBase } from '../../lib/edit/simple.form.edit.base';
import { HelpIds } from '../../lib/help/help.ids';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import type { ActiveToExtensionParam, ActiveToExtensionResult } from '../model/security-outside-active-range';
import { SecurityOutsideActiveRangeService } from '../service/security-outside-active-range.service';

interface ActiveToExtensionFormModel {
  extendedActiveToDate: Date | null;
  fillClose: number | null;
}

/**
 * Moves the active until date of a security to its transactions after the end and fills the trading days after the
 * last price up to the new date with one close. Both values are proposed by the server: the date of the latest
 * transaction after the end and, for a bond, usually the redemption price. This resolves the common case of a bond
 * redeemed a day or two after its last traded day.
 */
@Component({
  selector: 'security-active-to-extension-dialog',
  template: `
    <p-dialog
      [header]="'EXTEND_ACTIVE_TO_DATE' | translate"
      [visible]="visibleDialog()"
      [style]="{ width: '40rem', maxWidth: '96vw' }"
      [modal]="true"
      (onShow)="onShow($event)"
      (onHide)="onHide($event)">
      <p>{{ 'EXTEND_ACTIVE_TO_DATE_HINT' | translate }}</p>
      <signal-dynamic-form
        [config]="config"
        [formConfig]="formConfig"
        [values]="startValues"
        #form="signalDynamicForm"
        (submitBt)="submit()" />
    </p-dialog>
  `,
  imports: [DialogModule, TranslateModule, SignalDynamicFormComponent]
})
export class SecurityActiveToExtensionDialogComponent
  extends SimpleFormEditBase<SignalDynamicFormComponent<ActiveToExtensionFormModel>>
  implements OnInit
{
  readonly extensionParam = input.required<ActiveToExtensionParam>();
  startValues: Partial<ActiveToExtensionFormModel> = {};

  private readonly translateService = inject(TranslateService);
  private readonly securityOutsideActiveRangeService = inject(SecurityOutsideActiveRangeService);
  private readonly messageToastService = inject(MessageToastService);

  constructor() {
    super(HelpIds.HELP_SECURITY_OUTSIDE_ACTIVE_RANGE);
  }

  ngOnInit(): void {
    const proposal = this.extensionParam().proposal;
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 5, this.helpLink.bind(this));
    this.config = [
      DynamicFieldHelper.createFieldPcalendarHeqF(DataType.DateString, 'extendedActiveToDate', true, {
        calendarConfig: { minDate: this.toDate(proposal.currentActiveToDate), maxDate: new Date() }
      }),
      DynamicFieldHelper.createFieldInputNumberHeqF('fillClose', true, 8, 8, false, undefined, true),
      DynamicFieldHelper.createSubmitButton()
    ];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
    this.startValues = { extendedActiveToDate: this.toDate(proposal.activeToDate), fillClose: proposal.close };
  }

  protected override initialize(): void {}

  submit(): void {
    const activeToDate = this.form().value('extendedActiveToDate') as Date | null | undefined;
    const close = this.form().value('fillClose') as number | null | undefined;
    if (!activeToDate || close == null) {
      this.form().enableSubmit();
      return;
    }
    this.securityOutsideActiveRangeService
      .extendActiveTo(this.extensionParam().idSecuritycurrency, {
        activeToDate: moment(activeToDate).format(BaseSettings.FORMAT_DATE_SHORT_NATIVE),
        close
      })
      .pipe(this.untilDialogClosed())
      .subscribe({
        next: (result: ActiveToExtensionResult) => {
          this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'ACTIVE_TO_EXTENDED', {
            count: result.addedQuotes
          });
          this.closeDialog.emit(new ProcessedActionData(ProcessedAction.UPDATED));
        },
        error: () => this.form().enableSubmit()
      });
  }

  private toDate(dateString: string): Date {
    return moment(dateString, BaseSettings.FORMAT_DATE_SHORT_NATIVE).toDate();
  }
}
