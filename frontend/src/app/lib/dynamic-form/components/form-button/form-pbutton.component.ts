import { Component, inject, input } from '@angular/core';
import { ReactiveFormsModule, UntypedFormGroup } from '@angular/forms';

import { FieldFormFormGroupConfig } from '../../models/field.form.form.group.config';
import { FieldConfig } from '../../models/field.config';
import { FormConfig } from '../../models/form.config';
import { missingInputs } from '../../models/button-needs';
import { DYNAMIC_FORM } from '../../models/dynamic-form-api';
import { FormNotifier } from '../../models/form.notifier';
import { ButtonModule } from '@openng/optimus-ui/button';
import { TooltipModule } from '@openng/optimus-ui/tooltip';
import { TranslateModule } from '@ngx-translate/core';
import { FilterOutPipe } from '../../pipe/FilterOutPipe';
import { AngularSvgIconModule } from 'angular-svg-icon';

/**
 * Output of a single button, It is assumed that the output of the buttons is from left to right.
 * It has a button with submit and to buttons with an expected function. One with function does not show
 * a label only the icon.
 */
@Component({
  selector: 'form-pbutton',
  template: `
    @let config = this.config();
    @let formConfig = this.formConfig();
    @let group = this.group();
    @let rev = notifier?.revision();
    @if (!config.buttonFN) {
      <button
        pButton
        class="ms-1"
        [loading]="config.groupItemUseOrLoading ?? false"
        type="submit"
        [label]="config.labelKey | translate"
        [disabled]="!group.valid || config.disabled"
        pTooltip="{{ config.labelKey + '_TOOLTIP' | translate | filterOut: config.labelKey + '_TOOLTIP' }}">
        @if (config.icon) {
          <svg-icon [src]="config.icon" [svgStyle]="{ 'width.px': 16, 'height.px': 16 }" />
        }
      </button>
    }
    @if (config.buttonFN && !config.labelKey?.endsWith('_')) {
      <button
        pButton
        class="ms-1"
        [attr.id]="config.field"
        [style.--gt-need-button]="config.needs ? 'var(--gt-need-' + config.needs.marker + ')' : null"
        [class.gt-need-button]="config.needs"
        [disabled]="config.disabled || inputsMissing()"
        pTooltip="{{ config.labelKey + '_TOOLTIP' | translate | filterOut: config.labelKey + '_TOOLTIP' }}"
        type="button"
        [label]="config.labelKey | translate"
        (click)="config.buttonFN($event)">
        @if (config.icon) {
          <svg-icon [src]="config.icon" [svgStyle]="{ 'width.px': 16, 'height.px': 16 }" />
        }
      </button>
    }
    @if (config.buttonFN && config.labelKey?.endsWith('_')) {
      <button
        pButton
        class="ms-1 button-no-label"
        pTooltip="{{ config.labelKey + '_TOOLTIP' | translate | filterOut: config.labelKey + '_TOOLTIP' }}"
        [disabled]="config.disabled"
        type="button"
        (click)="config.buttonFN($event)">
        @if (config.icon) {
          <svg-icon [src]="config.icon" [svgStyle]="{ 'width.px': 13, 'height.px': 13 }" />
        }
      </button>
    }
  `,
  imports: [ButtonModule, TooltipModule, TranslateModule, FilterOutPipe, AngularSvgIconModule, ReactiveFormsModule]
})
export class FormPButtonComponent implements FieldFormFormGroupConfig {
  readonly config = input.required<FieldConfig>();
  readonly formConfig = input.required<FormConfig>();
  readonly group = input.required<UntypedFormGroup>();

  private readonly form = inject(DYNAMIC_FORM);

  /** Whether an input the button needs has no value yet. */
  protected inputsMissing(): boolean {
    return missingInputs(this.config().needs, this.form).length > 0;
  }

  /** Change notification of the form this field belongs to; the template reads its revision. */
  get notifier(): FormNotifier | undefined {
    return FormNotifier.of(this.config());
  }
}
