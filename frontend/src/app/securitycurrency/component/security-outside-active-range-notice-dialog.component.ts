import { Component, inject, input, OnInit, signal } from '@angular/core';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { SimpleFormEditBase } from '../../lib/edit/simple.form.edit.base';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { HelpIds } from '../../lib/help/help.ids';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import type {
  OutsideActiveRangeNotice,
  OutsideActiveRangeNoticeParam,
  OutsideActiveRangeNoticeResult
} from '../model/security-outside-active-range';
import { SecurityOutsideActiveRangeService } from '../service/security-outside-active-range.service';

interface NoticeFormModel {
  note: string | null;
}

/**
 * Sends the fixed notice about a security traded or held outside its active range to one or all clients concerned.
 * It lists the recipients and shows the text the first of them will read; the administrator may add a note, which is
 * appended below its own heading. The server composes every message in the language of its recipient.
 */
@Component({
  selector: 'security-outside-active-range-notice-dialog',
  template: `
    <p-dialog
      [header]="'OUTSIDE_ACTIVE_RANGE_NOTICE' | translate"
      [visible]="visibleDialog()"
      [style]="{ width: '50rem', maxWidth: '96vw' }"
      [modal]="true"
      (onShow)="onShow($event)"
      (onHide)="onHide($event)">
      <h6>{{ 'NOTICE_RECIPIENTS' | translate }}</h6>
      <ul>
        @for (recipient of noticeParam().recipients; track recipient.idTenant) {
          <li>{{ recipient.tenantName }}: {{ recipient.nicknames }}</li>
        }
      </ul>
      @if (notice(); as loaded) {
        <div class="card p-2 mb-3">
          <strong>{{ loaded.subject }}</strong>
          <div style="white-space: pre-wrap">{{ loaded.body }}</div>
        </div>
      }
      <signal-dynamic-form
        [config]="config"
        [formConfig]="formConfig"
        #form="signalDynamicForm"
        (submitBt)="submit($event)" />
    </p-dialog>
  `,
  imports: [DialogModule, TranslateModule, SignalDynamicFormComponent]
})
export class SecurityOutsideActiveRangeNoticeDialogComponent
  extends SimpleFormEditBase<SignalDynamicFormComponent<NoticeFormModel>>
  implements OnInit
{
  readonly noticeParam = input.required<OutsideActiveRangeNoticeParam>();
  /** Notice of the first recipient, shown read-only; null while it loads. */
  readonly notice = signal<OutsideActiveRangeNotice | null>(null);

  private readonly translateService = inject(TranslateService);
  private readonly securityOutsideActiveRangeService = inject(SecurityOutsideActiveRangeService);
  private readonly messageToastService = inject(MessageToastService);

  constructor() {
    super(HelpIds.HELP_SECURITY_OUTSIDE_ACTIVE_RANGE);
  }

  ngOnInit(): void {
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 3, this.helpLink.bind(this));
    this.config = [
      DynamicFieldHelper.createFieldTextareaInputStringHeqF('note', 1000, false, { textareaRows: 4 }),
      DynamicFieldHelper.createSubmitButton('SEND')
    ];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
  }

  protected override initialize(): void {
    const param = this.noticeParam();
    const idSecuritycurrency = param.security.idSecuritycurrency;
    const first = param.recipients[0];
    if (idSecuritycurrency != null && first) {
      this.securityOutsideActiveRangeService
        .getNotice(idSecuritycurrency, first.idTenant)
        .pipe(this.untilDialogClosed())
        .subscribe((notice) => this.notice.set(notice));
    }
  }

  submit(value: { [name: string]: any }): void {
    const param = this.noticeParam();
    const idSecuritycurrency = param.security.idSecuritycurrency;
    if (idSecuritycurrency == null) {
      return;
    }
    const note: string | null = value['note'] || null;
    this.securityOutsideActiveRangeService
      .sendNotice(idSecuritycurrency, { idTenants: param.recipients.map((r) => r.idTenant), note })
      .pipe(this.untilDialogClosed())
      .subscribe({
        next: (result: OutsideActiveRangeNoticeResult) => {
          this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'OUTSIDE_ACTIVE_RANGE_NOTICE_SENT', {
            sent: result.sentUsers
          });
          if (result.failedTenantNames.length) {
            this.messageToastService.showMessageI18n(InfoLevelType.WARNING, 'OUTSIDE_ACTIVE_RANGE_NOTICE_FAILED', {
              names: result.failedTenantNames.join(', ')
            });
          }
          this.closeDialog.emit(new ProcessedActionData(ProcessedAction.NO_CHANGE));
        },
        error: () => this.form().enableSubmit()
      });
  }
}
