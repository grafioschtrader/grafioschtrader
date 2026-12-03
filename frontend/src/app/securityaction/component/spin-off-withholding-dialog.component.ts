import { Component, inject, input, OnInit, signal, viewChild } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { SimpleFormEditBase } from '../../lib/edit/simple.form.edit.base';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { HelpIds } from '../../lib/help/help.ids';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { SpinOffWithholdingRow } from '../model/security-action.model';
import { SecurityActionService } from '../service/security-action.service';
import { SpinOffWithholdingTableComponent } from './spin-off-withholding-table.component';

/**
 * Lets the tenant correct the tax a bank withheld on the child bookings of an applied spin-off, for example after a
 * refund that followed a reclassification of a target.
 */
@Component({
  selector: 'spin-off-withholding-dialog',
  template: `
    <p-dialog
      [header]="'SPIN_OFF_WITHHOLDING' | translate"
      [visible]="visibleDialog()"
      [style]="{ width: '60rem', maxWidth: '96vw' }"
      [modal]="true"
      (onShow)="onShow($event)"
      (onHide)="onHide($event)">
      <p>{{ 'SPIN_OFF_WITHHOLDING_HELP' | translate }}</p>
      <spin-off-withholding-table [rows]="rows()" />
      <signal-dynamic-form [config]="config" [formConfig]="formConfig" (submitBt)="save()" />
    </p-dialog>
  `,
  imports: [DialogModule, TranslateModule, SignalDynamicFormComponent, SpinOffWithholdingTableComponent]
})
export class SpinOffWithholdingDialogComponent
  extends SimpleFormEditBase<SignalDynamicFormComponent<Record<string, never>>>
  implements OnInit
{
  readonly actionId = input.required<number>();
  readonly rows = signal<SpinOffWithholdingRow[]>([]);
  private readonly table = viewChild(SpinOffWithholdingTableComponent);
  private readonly actions = inject(SecurityActionService);
  private readonly toast = inject(MessageToastService);

  constructor() {
    super(HelpIds.HELP_BASEDATA_SECURITY_ACTION_SPIN_OFF);
  }

  ngOnInit(): void {
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 4, this.helpLink.bind(this));
    this.config = [DynamicFieldHelper.createSubmitButton()];
  }

  protected override initialize(): void {
    this.actions
      .getSpinOffWithholding(this.actionId())
      .pipe(this.untilDialogClosed())
      .subscribe((rows) => this.rows.set(rows.map((row) => ({ ...row }))));
  }

  save(): void {
    const rows = (this.table()?.getData() ?? this.rows()).map((row) => ({
      idTransaction: row.idTransaction,
      taxAmount: row.taxAmount ?? 0
    }));
    this.actions
      .correctSpinOffWithholding(this.actionId(), rows)
      .pipe(this.untilDialogClosed())
      .subscribe({
        next: () => {
          this.toast.showMessageI18n(InfoLevelType.SUCCESS, 'MSG_RECORD_SAVED', { i18nRecord: 'SPIN_OFF_WITHHOLDING' });
          this.closeDialog.emit(new ProcessedActionData(ProcessedAction.UPDATED));
        },
        error: () => this.form().enableSubmit()
      });
  }
}
