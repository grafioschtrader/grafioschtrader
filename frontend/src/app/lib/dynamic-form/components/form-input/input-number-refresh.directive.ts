import { Directive, inject } from '@angular/core';
import { InputNumber } from '@openng/optimus-ui/inputnumber';

/**
 * Keeps the decimal point a user types into a p-inputNumber. The component writes its formatted model value to the
 * input element whenever that value changed since the last refresh of its view. When the point follows a digit before
 * the refresh that belongs to the digit, this refresh replaces "86." with "86", the next digits continue the integer
 * and 86.64 becomes 8664. A busy browser is enough for that. Refreshing the view before each character is processed
 * leaves no such write pending. Every component with a p-inputNumber imports this directive.
 */
@Directive({
  selector: 'p-inputNumber',
  host: { '(keydown)': 'refreshBeforeCharacter($event)' }
})
export class InputNumberRefreshDirective {
  private readonly inputNumber = inject(InputNumber, { self: true });

  /** The keydown reaches this host before the keypress in which the component inserts the character. */
  protected refreshBeforeCharacter(event: KeyboardEvent): void {
    if (event.key?.length === 1) {
      this.inputNumber.cd.detectChanges();
    }
  }
}
