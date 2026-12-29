import { Component, input, output } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { IsinChangeApplyPanelComponent } from './isin-change-apply-panel.component';

/** Applies one ISIN change for the current tenant. The parent creates the dialog to open it. */
@Component({
  selector: 'isin-change-apply-dialog',
  imports: [DialogModule, TranslatePipe, IsinChangeApplyPanelComponent],
  template: `
    <p-dialog
      [header]="'APPLY_ISIN_CHANGE' | translate"
      [visible]="true"
      [style]="{ width: '80rem', maxWidth: '96vw' }"
      [modal]="true"
      (onHide)="close(false)">
      <isin-change-apply-panel [actionId]="actionId()" (applied)="close(true)" />
    </p-dialog>
  `
})
export class IsinChangeApplyDialogComponent {
  readonly actionId = input.required<number>();
  readonly closeDialog = output<ProcessedActionData>();

  close(applied: boolean): void {
    this.closeDialog.emit(new ProcessedActionData(applied ? ProcessedAction.CREATED : ProcessedAction.NO_CHANGE));
  }
}
