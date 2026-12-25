import { Component, ElementRef, input, output, signal, viewChild } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DialogModule } from '@openng/optimus-ui/dialog';

/**
 * Confirms the start of a research with a language model, of a hint to a security action as well as of the cause of an
 * instrument's defects. Unlike the shared confirmation dialog it offers to start further researches without this
 * question. The caller stores that choice, which is only passed on when the research is started.
 */
@Component({
  selector: 'research-start-dialog',
  template: `
    <p-dialog
      [header]="headerKey() | translate"
      [visible]="true"
      [style]="{ width: '600px', maxWidth: '96vw' }"
      [modal]="true"
      [focusOnShow]="false"
      (onShow)="focusAccept()"
      (onHide)="closeDialog.emit()">
      <div [innerHTML]="message()"></div>
      <div class="mt-3">
        <input
          class="form-check-input"
          type="checkbox"
          id="doNotShowAgain"
          [checked]="doNotShowAgain()"
          (change)="doNotShowAgain.set(!doNotShowAgain())" />
        <label class="ms-2" for="doNotShowAgain">{{ 'DO_NOT_SHOW_AGAIN' | translate }}</label>
      </div>
      <ng-template #footer>
        <button pButton type="button" severity="secondary" (click)="closeDialog.emit()">
          <i class="pi pi-times" pButtonIcon></i>
          <span pButtonLabel>{{ 'NO' | translate }}</span>
        </button>
        <button pButton type="button" #acceptButton (click)="start.emit(doNotShowAgain())">
          <i class="pi pi-check" pButtonIcon></i>
          <span pButtonLabel>{{ 'YES' | translate }}</span>
        </button>
      </ng-template>
    </p-dialog>
  `,
  imports: [ButtonModule, DialogModule, TranslateModule]
})
export class ResearchStartDialogComponent {
  /** Text key of the title. */
  readonly headerKey = input.required<string>();
  /** What the research costs and passes on, with line breaks as HTML. */
  readonly message = input.required<string>();

  /** The research is to be started; true when this question shall not be asked again. */
  readonly start = output<boolean>();
  readonly closeDialog = output<void>();

  readonly doNotShowAgain = signal(false);

  private readonly acceptButton = viewChild<unknown, ElementRef<HTMLButtonElement>>('acceptButton', {
    read: ElementRef
  });

  /** Without this the checkbox would receive the focus as the first element of the dialog. */
  focusAccept(): void {
    this.acceptButton()?.nativeElement.focus();
  }
}
