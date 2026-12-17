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

/** Local form values used only for the initial analysis. */
interface Upload {
  /** Selected portfolio file. */
  file: FileList | null;
  /** Optional decryption password. */
  password: string | null;
}

/** Starts the portfolio import by collecting the file and password. Only a successful analysis opens the mapping view. */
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
  /** Width shared by menu and direct-route launches. */
  static readonly DIALOG_WIDTH = 490;
  private readonly service = inject(PpImportService);
  private readonly router = inject(Router);

  /** Connect the upload dialog to the import help page. */
  constructor() {
    super(AppHelpIds.HELP_PP_IMPORT);
  }

  /** Configure the translated signal form and supported file extensions. */
  ngOnInit(): void {
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 4, this.helpLink.bind(this));
    this.config = [
      DynamicFieldHelper.createFileUpload(DataType.File, 'file', 'FILE', '.portfolio,.zip,.json,.csv', true),
      DynamicFieldHelper.createFieldDAInputString(DataType.Password, 'password', 'PP_PASSWORD', null, false),
      DynamicFieldHelper.createSubmitButton('PP_ANALYZE')
    ];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
  }

  /**
   * Pass the browser file to the service and let the user retry after an error.
   * @param value Submitted password and form values.
   */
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
