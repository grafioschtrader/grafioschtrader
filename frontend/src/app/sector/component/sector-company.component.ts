import { Component, inject, signal, viewChild } from '@angular/core';
import { TranslateService } from '@ngx-translate/core';

import { FormConfig } from '../../lib/dynamic-form/models/form.config';
import type { FieldFormGroup } from '../../lib/dynamic-form/models/form.group.definition';
import { SignalDynamicFormComponent } from '../../lib/dynamic-form/signal/signal-dynamic-form.component';
import { AppHelper } from '../../lib/helper/app.helper';
import { DynamicFieldHelper } from '../../lib/helper/dynamic.field.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { SectorCompanyTableComponent } from './sector-company-table.component';

/** The search text of the company search. */
interface SectorCompanySearchModel {
  query: string | null;
}

/**
 * Company keys of the administrator view: a search over all equity issues, not only those in conflict, so that share
 * classes can be grouped into a company or split from a proposed group wherever they are held.
 */
@Component({
  template: `
    <signal-dynamic-form [config]="config" [formConfig]="formConfig" #form="signalDynamicForm" (submitBt)="search()" />
    <sector-company-table [query]="query()" />
  `,
  imports: [SignalDynamicFormComponent, SectorCompanyTableComponent]
})
export class SectorCompanyComponent {
  private readonly gps = inject(GlobalparameterService);
  private readonly translateService = inject(TranslateService);
  private readonly form = viewChild<SignalDynamicFormComponent<SectorCompanySearchModel>>('form');

  readonly formConfig: FormConfig = AppHelper.getDefaultFormConfig(this.gps, 2, null, true);
  readonly config: FieldFormGroup[] = [
    DynamicFieldHelper.createFieldInputString('query', 'SEARCH', 40, true, { usedLayoutColumns: 6 }),
    DynamicFieldHelper.createSubmitButton('SEARCH')
  ];

  readonly query = signal<string | null>(null);

  constructor() {
    TranslateHelper.prepareFieldsAndErrors(this.translateService, this.config, false);
  }

  search(): void {
    const form = this.form();
    this.query.set((form?.value('query') as string | null | undefined) ?? null);
    form?.enableSubmit();
  }
}
