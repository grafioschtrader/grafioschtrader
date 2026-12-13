import { Component, OnInit } from '@angular/core';

import { FieldConfig } from '../../lib/dynamic-form/models/field.config';
import { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { SimpleDynamicFormBase } from '../../lib/edit/simple.dynamic.form.base';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { AppHelpIds } from '../../shared/help/help.ids';

/** Values of the mapping form. */
interface SectorMappingModel {
  target: string | null;
  taxonomy: string | null;
}

/** Data passed to the dialog through the DynamicDialog configuration. */
export interface SectorMappingDialogData {
  target: string | null;
  taxonomy: string | null;
  /** Allowed targets as the backend lists them; null for an exchange key, whose target is a MIC typed in. */
  targets: string[] | null;
  /** Allowed targets with their labels, which take precedence over targets; the countries of a country key. */
  targetOptions?: ValueKeyHtmlSelectOptions[];
  /** Taxonomy families of a sector key; null for an exchange or asset class key, which has none. */
  taxonomies: string[] | null;
}

/**
 * Maps one provider key to its target: an economic sector, a holding type, a country or, for an exchange key, a
 * MIC. The dialog closes with the chosen target and taxonomy; the caller saves them and the backend validates the
 * target again.
 */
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
export class SectorMappingDialogComponent
  extends SimpleDynamicFormBase<SignalDynamicFormComponent<SectorMappingModel>>
  implements OnInit
{
  private readonly data: SectorMappingDialogData = this.dynamicDialogConfig.data;
  readonly startValues: Partial<SectorMappingModel> = { target: this.data.target, taxonomy: this.data.taxonomy };

  constructor() {
    super(AppHelpIds.HELP_SECTOR_MAPPING);
  }

  ngOnInit(): void {
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 4, this.helpLink.bind(this));
    const fields: FieldConfig[] = [];
    if (this.data.targetOptions) {
      const fieldConfig = DynamicFieldHelper.createFieldSelectStringHeqF('target', true);
      fieldConfig.valueKeyHtmlOptions = this.data.targetOptions;
      fields.push(fieldConfig);
    } else if (this.data.targets) {
      fields.push(this.select('target', this.data.targets, true));
    } else {
      fields.push(DynamicFieldHelper.createFieldInputStringHeqF('target', 4, true));
    }
    if (this.data.taxonomies) {
      fields.push(this.select('taxonomy', this.data.taxonomies, false));
    }
    this.config = [...fields, DynamicFieldHelper.createSubmitButton()];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
  }

  private select(fieldName: string, keys: string[], required: boolean): FieldConfig {
    const fieldConfig = DynamicFieldHelper.createFieldSelectStringHeqF(fieldName, required);
    const options = keys.map((key) => new ValueKeyHtmlSelectOptions(key, this.translateService.instant(key)));
    fieldConfig.valueKeyHtmlOptions = required ? options : [new ValueKeyHtmlSelectOptions('', ''), ...options];
    return fieldConfig;
  }

  submit(value: { [name: string]: unknown }): void {
    const target = String(value['target'] ?? '').trim();
    const taxonomy = value['taxonomy'];
    this.dynamicDialogRef.close({
      target: this.data.targets || this.data.targetOptions ? target : target.toUpperCase(),
      taxonomy: typeof taxonomy === 'string' && taxonomy !== '' ? taxonomy : null
    });
  }
}
