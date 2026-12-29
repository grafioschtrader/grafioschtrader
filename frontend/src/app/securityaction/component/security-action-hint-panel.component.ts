import { Component, computed, inject, input, output } from '@angular/core';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { Button } from '@openng/optimus-ui/button';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { AppHelper } from '../../lib/helper/app.helper';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { SecurityActionHintDetail } from '../model/security-action-hint';
import { StepDescriptionPipe } from './step-description.pipe';

/**
 * What is known about a missing security action, shown beside its form: the steps with their origins, the open
 * questions, the variants when sources disagree, and the values the user has changed.
 */
@Component({
  selector: 'security-action-hint-panel',
  imports: [TranslatePipe, Button, StepDescriptionPipe],
  template: `
    <section role="status">
      @if (detail().hint.isinTarget; as isin) {
        <p>{{ 'SECURITY_ACTION_HINT_TARGET' | translate: { isin } }}</p>
      }
      @if (reverseSplit(); as split) {
        <p>{{ 'SECURITY_ACTION_HINT_REVERSE_SPLIT' | translate: split }}</p>
      }
      <strong>{{ 'SECURITY_ACTION_HINT_STEPS' | translate }}</strong>
      <ul>
        @for (view of steps(); track $index) {
          <li>
            {{ view.step | stepDescription }}
            @if (view.origins) {
              · {{ view.origins }}
            }
            @if (view.recorded) {
              · {{ 'HINT_STATE_RECORDED' | translate }}
            } @else if (view.next) {
              · <strong>{{ 'SECURITY_ACTION_HINT_STEP_NEXT' | translate }}</strong>
            }
          </li>
        } @empty {
          <li>{{ 'SECURITY_ACTION_HINT_NO_STEPS' | translate }}</li>
        }
      </ul>
      @for (question of detail().questions; track question) {
        <p class="gt-loss">{{ 'HINT_QUESTION_' + question | translate }}</p>
      }
      @if (variantCount() > 1) {
        @for (index of variants(); track index) {
          <p-button
            [label]="('SECURITY_ACTION_HINT_VARIANT' | translate) + ' ' + (index + 1)"
            [outlined]="index !== variant()"
            size="small"
            (onClick)="variantChange.emit(index)" />
        }
      }
      @if (eventSplit(); as split) {
        <p>{{ 'SECURITY_ACTION_HINT_EVENT_SPLIT' | translate: split }}</p>
      }
      @if (changedLabels(); as fields) {
        <p>{{ 'SECURITY_ACTION_HINT_CHANGED_VALUES' | translate: { fields } }}</p>
      }
    </section>
  `
})
export class SecurityActionHintPanelComponent {
  private readonly gps = inject(GlobalparameterService);
  private readonly translateService = inject(TranslateService);

  readonly detail = input.required<SecurityActionHintDetail>();
  /** Number of drafts the dialog was opened with. */
  readonly variantCount = input(0);
  /** Index of the draft the form was filled with. */
  readonly variant = input(0);
  /** Label keys of the values that differ from this draft. */
  readonly changed = input<string[]>([]);
  readonly variantChange = output<number>();

  private readonly dateField = ShowRecordConfigBase.createColumnConfig(DataType.DateString, 'actionDate', null);

  readonly variants = computed(() => Array.from({ length: this.variantCount() }, (_, index) => index));

  readonly steps = computed(() =>
    this.detail().steps.map((view) => ({
      step: view.step,
      origins: view.step.origins.join(', '),
      recorded: view.recorded,
      next: view.next
    }))
  );

  readonly reverseSplit = computed(() => {
    const split = this.detail().reverseSplit;
    return split ? { date: this.formatDate(split.date), ratio: split.oldUnits + ':' + split.newUnits } : null;
  });

  readonly eventSplit = computed(() => {
    const draft = this.detail().drafts[this.variant()];
    return draft?.eventSplitDate
      ? {
          date: this.formatDate(draft.eventSplitDate),
          ratio: draft.eventSplitFromFactor + ':' + draft.eventSplitToFactor
        }
      : null;
  });

  readonly changedLabels = computed(() =>
    this.changed()
      .map((key) => this.translateService.instant(key))
      .join(', ')
  );

  private formatDate(actionDate: string): string {
    return AppHelper.getValueByPathWithField(
      this.gps,
      this.translateService,
      { actionDate },
      this.dateField,
      this.dateField.field
    );
  }
}
