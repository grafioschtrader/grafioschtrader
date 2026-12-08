import { Component, inject, input, OnInit } from '@angular/core';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { SimpleEditBase } from '../../edit/simple.edit.base';
import { SignalDynamicFormComponent } from '../../dynamic-form/signal/signal-dynamic-form.component';
import { SignalFormModel } from '../../dynamic-form/signal/signal-form.model';
import { DynamicFieldHelper } from '../../helper/dynamic.field.helper';
import { TranslateHelper } from '../../helper/translate.helper';
import { AppHelper } from '../../helper/app.helper';
import { HelpIds } from '../../help/help.ids';
import { ProcessedActionData } from '../../types/processed.action.data';
import { ProcessedAction } from '../../types/processed.action';
import { WebPushDevice } from '../model/web-push-device';
import { WebPushDeviceService } from '../service/web-push-device.service';

/** Fields of the device dialog. */
interface WebPushDeviceFormModel {
  deviceName: string;
  fullContent: boolean;
}

/** Longest device name, as the server accepts it. */
const DEVICE_NAME_MAX_LENGTH = 50;

/** Renames a device and chooses whether its notifications carry the full text. */
@Component({
  selector: 'web-push-device-edit-dialog',
  imports: [DialogModule, SignalDynamicFormComponent, TranslateModule],
  template: `<p-dialog
    [header]="'WEB_PUSH_SUBSCRIPTION' | translate"
    [visible]="visibleDialog()"
    [style]="{ width: '520px' }"
    [modal]="true"
    appendTo="body"
    (onShow)="onShow($event)"
    (onHide)="onHide($event)">
    <signal-dynamic-form
      [config]="config"
      [formConfig]="formConfig"
      [values]="startValues"
      #form="signalDynamicForm"
      (submitBt)="submit($event)" />
  </p-dialog>`
})
export class WebPushDeviceEditDialogComponent
  extends SimpleEditBase<SignalDynamicFormComponent<WebPushDeviceFormModel>>
  implements OnInit
{
  private readonly translateService = inject(TranslateService);
  private readonly service = inject(WebPushDeviceService);

  /** The device to edit. */
  readonly device = input.required<WebPushDevice>();
  startValues: Partial<WebPushDeviceFormModel> = {};

  constructor() {
    super(HelpIds.HELP_INTRO_SETTINGS);
  }

  ngOnInit(): void {
    const device = this.device();
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 5, this.helpLink.bind(this));
    this.config = [
      DynamicFieldHelper.createFieldInputStringHeqF('deviceName', DEVICE_NAME_MAX_LENGTH, true),
      DynamicFieldHelper.createFieldCheckboxHeqF('fullContent'),
      DynamicFieldHelper.createSubmitButton()
    ];
    this.startValues = { deviceName: device.deviceName ?? '', fullContent: device.fullContent };
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
  }

  protected override initialize(): void {}

  submit(value: SignalFormModel): void {
    const id = this.device().id;
    if (id == null) {
      return;
    }
    this.service
      .update(id, String(value['deviceName'] ?? '').trim(), value['fullContent'] === true)
      .pipe(this.untilDialogClosed())
      .subscribe({
        next: () => this.closeDialog.emit(new ProcessedActionData(ProcessedAction.UPDATED)),
        error: () => this.form()?.enableSubmit()
      });
  }
}
