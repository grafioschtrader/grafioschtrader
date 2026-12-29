import { Component, input, output } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { Button } from '@openng/optimus-ui/button';

/** Below the preview of a security action: that it is being loaded, or why the last attempt failed. */
@Component({
  selector: 'apply-panel-state',
  imports: [Button, TranslatePipe],
  template: `
    @if (busy()) {
      <p role="status">{{ loadingKey() | translate }}</p>
    }
    @if (failure(); as reason) {
      <div class="alert alert-danger" role="alert">
        <div>{{ reason }}</div>
        @if (!busy() && !loaded()) {
          <p-button [label]="'PENDING_ACTIONS_RETRY' | translate" [text]="true" (onClick)="retry.emit()" />
        }
      </div>
    }
  `
})
export class ApplyPanelStateComponent {
  readonly busy = input.required<boolean>();
  readonly loaded = input.required<boolean>();
  readonly loadingKey = input.required<string>();
  readonly failure = input.required<string | null>();
  readonly retry = output<void>();
}
