import { Component, computed, inject, input } from '@angular/core';
import { TranslateModule, TranslateService } from '@ngx-translate/core';
import { ButtonNeedState } from '../../models/button-needs';
import { FieldConfig } from '../../models/field.config';

/**
 * Lines above the buttons of a form, one for each button that needs inputs. A line names the inputs that are still
 * missing or tells that the button can be used. It stays in both cases, so the buttons keep their place while typing.
 */
@Component({
  selector: 'button-needs',
  styles: `
    .need-line {
      display: flex;
      justify-content: flex-end;
      align-items: baseline;
      gap: 0.4rem;
      font-size: 0.875rem;
      color: var(--gt-muted-color);
    }
    .need-swatch {
      flex: none;
      align-self: center;
      width: 5px;
      height: 1em;
    }
  `,
  template: `
    @for (state of states(); track state.button) {
      <div class="need-line">
        <span class="need-swatch" [style.background-color]="'var(--gt-need-' + state.marker + ')'"></span>
        <span>
          {{ state.button.labelKey | translate }}:
          @if (state.missing.length > 0) {
            {{ 'BUTTON_NEEDS_MISSING' | translate: { inputs: inputNames(state) } }}
          } @else {
            {{ 'BUTTON_NEEDS_READY' | translate }}
          }
        </span>
      </div>
    }
  `,
  imports: [TranslateModule]
})
export class ButtonNeedsComponent {
  readonly states = input.required<ButtonNeedState[]>();
  /** Fields of the form, for the labels of the missing inputs. */
  readonly fields = input.required<FieldConfig[]>();

  private readonly translateService = inject(TranslateService);

  private readonly labelKeys = computed(
    () => new Map(this.fields().map((field) => [field.field, field.labelKey?.replace(/^\*/, '')]))
  );

  /** Lists the labels of the missing inputs, alternatives joined by "or". */
  protected inputNames(state: ButtonNeedState): string {
    const or = ` ${this.translateService.instant('BUTTON_NEEDS_OR')} `;
    return state.missing
      .map((names) => names.map((name) => this.translateService.instant(this.labelKeys().get(name) ?? name)).join(or))
      .join(', ');
  }
}
