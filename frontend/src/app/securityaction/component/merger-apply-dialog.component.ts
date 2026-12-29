import { Component, input, output } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { MergerApplyPanelComponent } from './merger-apply-panel.component';

/** Applies one merger for the current tenant. The parent creates the dialog to open it. */
@Component({
  selector: 'merger-apply-dialog',
  imports: [DialogModule, TranslatePipe, MergerApplyPanelComponent],
  template: `
    <p-dialog
      [header]="'APPLY_MERGER' | translate"
      [visible]="true"
      [style]="{ width: '90rem', maxWidth: '96vw' }"
      [modal]="true"
      (onHide)="close(false)">
      <merger-apply-panel [actionId]="actionId()" (applied)="close(true)" />
    </p-dialog>
  `
})
export class MergerApplyDialogComponent {
  readonly actionId = input.required<number>();
  readonly closeDialog = output<ProcessedActionData>();

  close(applied: boolean): void {
    this.closeDialog.emit(new ProcessedActionData(applied ? ProcessedAction.CREATED : ProcessedAction.NO_CHANGE));
  }
}
