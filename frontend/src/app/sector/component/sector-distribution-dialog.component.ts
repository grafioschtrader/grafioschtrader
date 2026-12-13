import { Component, OnInit } from '@angular/core';

import { FieldConfig } from '../../lib/dynamic-form/models/field.config';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { SimpleDynamicFormBase } from '../../lib/edit/simple.dynamic.form.base';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { AppHelpIds } from '../../shared/help/help.ids';
import { EconomicSector } from '../../shared/types/economic.sector';
import type { SectorPanelWeight } from '../model/sector.panel';

/** Data passed to the dialog: the current distribution and reason, when they were entered manually. */
export interface SectorDistributionData {
  weights: SectorPanelWeight[];
  reason: string | null;
}

/** What the dialog closes with: signed fractions per sector and the reason. */
export interface SectorDistributionResult {
  weights: Record<string, number>;
  reason: string;
}

/** Percentages per sector key and the reason; a field per sector, named after the sector. */
type SectorDistributionModel = Record<string, number | string | null>;

/**
 * Manual sector distribution of a fund or of a private direct investment. Every sector, including non-equity and
 * unclassified, takes a signed percentage of the whole instrument; empty fields count as zero. The backend checks that
 * the shares add up to 100 percent and rejects the distribution otherwise.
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
export class SectorDistributionDialogComponent
  extends SimpleDynamicFormBase<SignalDynamicFormComponent<SectorDistributionModel>>
  implements OnInit
{
  private static readonly SECTORS = Object.keys(EconomicSector).filter((key) => isNaN(Number(key)));
  private readonly data: SectorDistributionData = this.dynamicDialogConfig.data;
  readonly startValues: SectorDistributionModel = this.createStartValues();

  constructor() {
    super(AppHelpIds.HELP_SECTOR_PANEL);
  }

  ngOnInit(): void {
    this.formConfig = AppHelper.getDefaultFormConfig(this.gps, 6, this.helpLink.bind(this));
    const fields: FieldConfig[] = SectorDistributionDialogComponent.SECTORS.map((sector) =>
      DynamicFieldHelper.createFieldInputNumber(sector, sector, false, 4, 4, true, { fieldSuffix: '%' })
    );
    this.config = [
      ...fields,
      DynamicFieldHelper.createFieldTextareaInputStringHeqF('manualReason', 255, true),
      DynamicFieldHelper.createSubmitButton()
    ];
    this.configObject = TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
  }

  private createStartValues(): SectorDistributionModel {
    const values: SectorDistributionModel = { manualReason: this.data.reason };
    this.data.weights.forEach((w) => (values[w.sector] = +(w.weight * 100).toFixed(4)));
    return values;
  }

  submit(value: { [name: string]: unknown }): void {
    const weights: Record<string, number> = {};
    SectorDistributionDialogComponent.SECTORS.forEach((sector) => {
      const percent = value[sector];
      if (typeof percent === 'number' && percent !== 0) {
        weights[sector] = percent / 100;
      }
    });
    const result: SectorDistributionResult = { weights, reason: String(value['manualReason'] ?? '') };
    this.dynamicDialogRef.close(result);
  }
}
