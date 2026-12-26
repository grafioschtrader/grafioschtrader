import type { DynamicFormApi } from './dynamic-form-api';
import type { FieldConfig } from './field.config';

/** Number of the color a button and its inputs are marked with, see `--gt-need-1` and `--gt-need-2` in styles.css. */
export type NeedMarker = 1 | 2;

/**
 * Inputs a function button needs before it can be used. The declaration on the button is the only place naming them:
 * the form derives from it whether the button is enabled, the color bars at the inputs and the line above the buttons
 * telling what is still missing.
 */
export interface ButtonNeeds {
  /** Color of the button and its inputs; two buttons of one form use different ones. */
  marker: NeedMarker;
  /** Field names that all need a value; an array names alternatives of which one is enough. */
  fields: readonly (string | readonly string[])[];
}

/** What one button still needs, for the line above the buttons. */
export interface ButtonNeedState {
  button: FieldConfig;
  marker: NeedMarker;
  /** Field names without a value, alternatives together in one entry. Empty when the button can be used. */
  missing: readonly (readonly string[])[];
}

type ValueReader = Pick<DynamicFormApi, 'value'>;

/**
 * Determines the inputs a button still needs.
 *
 * @param needs - Needs of the button; undefined for a button without any
 * @param form - Form the values are read from
 * @returns The field names without a value, alternatives together in one entry
 */
export function missingInputs(needs: ButtonNeeds | undefined, form: ValueReader): readonly (readonly string[])[] {
  return (needs?.fields ?? []).map(alternatives).filter((names) => !names.some((name) => hasValue(form.value(name))));
}

/**
 * Collects the state of the buttons that need inputs.
 *
 * @param buttons - Visible buttons of the form
 * @param form - Form the values are read from
 * @returns One entry per button, in the order of the buttons
 */
export function buttonNeedStates(buttons: readonly FieldConfig[], form: ValueReader): ButtonNeedState[] {
  return buttons.flatMap((button) =>
    button.needs ? [{ button, marker: button.needs.marker, missing: missingInputs(button.needs, form) }] : []
  );
}

/**
 * Builds the color bars at the right end of an input as a CSS `box-shadow`, one bar per button that needs the input. A
 * bar is strong while the button waits for the input and pale once the input, or an alternative to it, has a value.
 *
 * @param fieldName - Name of the input
 * @param buttons - Visible buttons of the form
 * @param form - Form the values are read from
 * @returns The box-shadow value, null for an input no visible button needs
 */
export function needBars(
  fieldName: string | null | undefined,
  buttons: readonly FieldConfig[],
  form: ValueReader
): string | null {
  const bars = buttonNeedStates(buttons, form)
    .filter(({ button }) => button.needs?.fields.some((names) => alternatives(names).includes(fieldName ?? '')))
    .map(({ marker, missing }, index) => {
      const pale = missing.some((names) => names.includes(fieldName ?? '')) ? '' : '-pale';
      return `${(index + 1) * 5}px 0 0 0 var(--gt-need-${marker}${pale})`;
    });
  return bars.length > 0 ? bars.join(', ') : null;
}

function alternatives(names: string | readonly string[]): readonly string[] {
  return typeof names === 'string' ? [names] : names;
}

function hasValue(value: unknown): boolean {
  return value !== null && value !== undefined && String(value).trim().length > 0;
}
