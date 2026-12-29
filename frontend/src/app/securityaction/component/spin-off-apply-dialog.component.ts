import { Component, input, output } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { SpinOffApplyPanelComponent } from './spin-off-apply-panel.component';

/** Applies one spin-off for the current tenant. The parent creates the dialog to open it. */
@Component({
  selector: 'spin-off-apply-dialog',
  imports: [DialogModule, TranslatePipe, SpinOffApplyPanelComponent],
  template: `
    <p-dialog
      [header]="'APPLY_SPIN_OFF' | translate"
      [visible]="true"
      [style]="{ width: '80rem', maxWidth: '96vw' }"
      [modal]="true"
      (onHide)="close(false)">
      <spin-off-apply-panel [actionId]="actionId()" (applied)="close(true)" />
    </p-dialog>
  `
})
export class SpinOffApplyDialogComponent {
  readonly actionId = input.required<number>();
  readonly closeDialog = output<ProcessedActionData>();

  close(applied: boolean): void {
    this.closeDialog.emit(new ProcessedActionData(applied ? ProcessedAction.CREATED : ProcessedAction.NO_CHANGE));
  }
}
