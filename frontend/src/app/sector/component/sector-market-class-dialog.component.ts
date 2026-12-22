import { Component, OnInit } from '@angular/core';

import { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { SimpleDynamicFormBase } from '../../lib/edit/simple.dynamic.form.base';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { AppHelpIds } from '../../shared/help/help.ids';

import type { MarketClass } from '../../entities/view/look.through';

interface MarketClassModel {
  marketClass: MarketClass | 'MARKET_CLASS_NONE';
}

export interface MarketClassDialogData {
  marketClasses: MarketClass[];
  choice: MarketClassModel['marketClass'];
}

/** Clearing the assignment is a deliberate selection, distinct from dismissing the dialog. */
@Component({
  template: `
    <signal-dynamic-form
      [config]="config"
      [formConfig]="formConfig"
      [values]="startValues"
      #form="signalDynamicForm"
      (submitBt)="submit($event)" />
  `,
  imports: [SignalDynamicFormComponent]
})
export class SectorMarketClassDialogComponent
  extends SimpleDynamicFormBase<SignalDynamicFormComponent<MarketClassModel>>
  implements OnInit
{
  private readonly data: MarketClassDialogData = this.dynamicDialogConfig.data;
  readonly startValues: MarketClassModel = { marketClass: this.data.choice };

  constructor() {
    super(AppHelpIds.HELP_SECTOR_MARKET_CLASS);
  }

  ngOnInit(): void {
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 4, this.helpLink.bind(this));
    const field = DynamicFieldHelper.createFieldSelectStringHeqF('marketClass', true);
    field.valueKeyHtmlOptions = [...this.data.marketClasses, 'MARKET_CLASS_NONE'].map(
      (key) => new ValueKeyHtmlSelectOptions(key, this.translateService.instant(key))
    );
    this.config = [field, DynamicFieldHelper.createSubmitButton()];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
  }

  submit(value: { [name: string]: unknown }): void {
    const choice = value['marketClass'];
    this.dynamicDialogRef.close({ marketClass: choice === 'MARKET_CLASS_NONE' ? null : choice });
  }
}
