import { Component, computed, effect, inject, input, output, viewChild } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';

import { FormConfig } from '../../lib/dynamic-form/models/form.config';
import type { FieldFormGroup } from '../../lib/dynamic-form/models/form.group.definition';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { ConnectorOfferRow, ConnectorTakeOverTexts } from '../model/generic-connector-gtnet.model';

interface TakeOverFormModel {
  readableName: string | null;
  en: string | null;
  de: string | null;
}

/** Asks for the name and the descriptions of a connector that is taken over, because they are not exchanged. */
@Component({
  selector: 'generic-connector-take-over-form',
  template: `
    <signal-dynamic-form
      [config]="config"
      [formConfig]="formConfig"
      [values]="startValues()"
      #form="signalDynamicForm"
      (submitBt)="submit()" />
  `,
  imports: [SignalDynamicFormComponent]
})
export class GenericConnectorTakeOverFormComponent {
  readonly offer = input.required<ConnectorOfferRow>();
  /** True while the connector is being saved. */
  readonly saving = input(false);
  readonly takeOver = output<ConnectorTakeOverTexts>();

  private readonly form = viewChild.required<SignalDynamicFormComponent<TakeOverFormModel>>('form');

  readonly formConfig: FormConfig = { labelColumns: 3, nonModal: true };
  readonly config: FieldFormGroup[] = [
    DynamicFieldHelper.createFieldInputStringHeqF('readableName', 100, true),
    DynamicFieldHelper.createFieldTextareaInputString('en', 'DESCRIPTION', 2000, true, { labelSuffix: 'EN' }),
    DynamicFieldHelper.createFieldTextareaInputString('de', 'DESCRIPTION', 2000, true, { labelSuffix: 'DE' }),
    DynamicFieldHelper.createSubmitButton('CONNECTOR_TAKE_OVER')
  ];
  readonly startValues = computed(() => ({
    readableName: this.offer().shortId,
    en: this.offer().proposedDescription?.['en'] ?? null,
    de: this.offer().proposedDescription?.['de'] ?? null
  }));

  constructor() {
    TranslateHelper.prepareFieldsAndErrors(inject(TranslateService), this.config, false);
    // The form locks its button with the submit; a refused or cancelled takeover has to release it
    effect(() => {
      if (!this.saving()) this.form().enableSubmit();
    });
  }

  /** Releases the button after the user has declined to save. */
  enableSubmit(): void {
    this.form().enableSubmit();
  }

  submit(): void {
    const form = this.form();
    this.takeOver.emit({
      readableName: form.value('readableName') as string,
      description: { en: form.value('en') as string, de: form.value('de') as string }
    });
  }
}
