import { Component, inject, OnInit } from '@angular/core';
import { Router } from '@angular/router';
import { TranslateModule } from '@ngx-translate/core';
import { BaseSettings } from '../../lib/base.settings';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { SimpleDynamicFormBase } from '../../lib/edit/simple.dynamic.form.base';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { AppHelpIds } from '../../shared/help/help.ids';
import { PpImportService } from '../service/pp-import.service';

interface Upload {
  file: FileList | null;
  password: string | null;
}

/** Opens the analysis only after the server has accepted the file. Failed requests can be retried in place. */
@Component({
  imports: [SignalDynamicFormComponent, TranslateModule],
  template: `<p>{{ 'PP_READ_ONLY' | translate }}</p>
    <signal-dynamic-form
      [config]="config"
      [formConfig]="formConfig"
      #form="signalDynamicForm"
      (submitBt)="submit($event)" />`
})
export class PpImportUploadDialogComponent
  extends SimpleDynamicFormBase<SignalDynamicFormComponent<Upload>>
  implements OnInit
{
  static readonly DIALOG_WIDTH = 490;
  private readonly service = inject(PpImportService);
  private readonly router = inject(Router);

  constructor() {
    super(AppHelpIds.HELP_PP_IMPORT);
  }

  ngOnInit(): void {
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 4, this.helpLink.bind(this));
    this.config = [
      DynamicFieldHelper.createFileUpload(DataType.File, 'file', 'FILE', '.portfolio,.zip', true),
      DynamicFieldHelper.createFieldDAInputString(DataType.Password, 'password', 'PP_PASSWORD', null, false),
      DynamicFieldHelper.createSubmitButton('PP_ANALYZE')
    ];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
  }

  submit(value: Record<string, unknown>): void {
    const file: File | undefined = this.configObject.file.elementRef?.nativeElement?.files?.[0];
    if (!file) {
      this.form().enableSubmit();
      return;
    }
    this.service
      .analyze(file, String(value['password'] ?? ''))
      .pipe(this.untilDialogClosed())
      .subscribe({
        next: () => {
          this.dynamicDialogRef.close();
          void this.router.navigate(['/', BaseSettings.MAINVIEW_KEY, 'ppimport']);
        },
        error: () => this.form().enableSubmit()
      });
  }
}
