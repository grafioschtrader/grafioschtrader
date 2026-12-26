import { DestroyRef, Directive, ElementRef, inject } from '@angular/core';

/** Host element of a template-bound and of a dynamic Optimus dialog. */
const DIALOG = '.p-dialog';

/**
 * Treats a read-only input and its button as one field. The input counts as left, and shows the message of a required
 * field, only when the focus leaves both of them.
 *
 * A dialog focuses its first input when it opens. If that input is filled by its button, pressing the button would
 * otherwise blur the empty input and show the message before the user could choose anything. The dialog the button opens
 * takes the focus as well, which is no reason for the message either.
 */
@Directive({ selector: 'p-inputgroup[inputButtonFocus]' })
export class InputButtonFocusDirective {
  private readonly group = inject<ElementRef<HTMLElement>>(ElementRef).nativeElement;

  constructor() {
    // Captured on the group, so that a suppressed event reaches neither the value accessor nor an error message
    const listener = (event: FocusEvent) => this.onFocusLeaves(event);
    const events = ['blur', 'focusout'] as const;
    events.forEach((name) => this.group.addEventListener(name, listener, true));
    inject(DestroyRef).onDestroy(() => events.forEach((name) => this.group.removeEventListener(name, listener, true)));
  }

  private onFocusLeaves(event: FocusEvent): void {
    const input = this.group.querySelector('input');
    const next = event.relatedTarget as Element | null;
    const stays = !!next && (this.group.contains(next) || next.closest(DIALOG) !== this.group.closest(DIALOG));
    if (event.target === input) {
      if (stays) {
        event.stopPropagation();
      }
    } else if (!stays) {
      // The button was left: the input learns of it now
      input?.dispatchEvent(new FocusEvent(event.type, { bubbles: event.bubbles }));
    }
  }
}
