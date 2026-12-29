import { Component, DestroyRef, inject, input, OnInit, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslatePipe } from '@ngx-translate/core';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { HintResolution, HintResolutionStep } from '../model/security-action-hint';
import { SecurityActionService } from '../service/security-action.service';
import { ContradictingTermsTableComponent } from './contradicting-terms-table.component';
import { StepDescriptionPipe } from './step-description.pipe';

/**
 * Shows the administrator how a contradiction between recorded and reported actions is resolved: what differs, and the
 * steps with who does them and how far they are. The dialog only informs; every step is done by the person it names.
 */
@Component({
  selector: 'hint-resolution-dialog',
  imports: [DialogModule, TranslatePipe, ContradictingTermsTableComponent, StepDescriptionPipe],
  template: `
    <p-dialog
      [header]="'SECURITY_ACTION_HINT_RESOLUTION' | translate"
      [visible]="true"
      [style]="{ width: '60rem', maxWidth: '96vw' }"
      [modal]="true"
      (onHide)="closeDialog.emit()">
      @if (resolution(); as plan) {
        <h5>{{ plan.hint.name }} · {{ plan.hint.isinOld }}</h5>
        @for (question of plan.questions; track question) {
          <p>{{ 'HINT_QUESTION_' + question | translate }}</p>
        }
        @if (plan.reported.length) {
          <contradicting-terms-table [resolution]="plan" />
          <p class="mt-2">{{ 'RESOLUTION_OWN_TERMS_RIGHT' | translate }}</p>
        }
        <ol class="mt-3">
          @for (step of plan.steps; track step.kind) {
            <li class="mb-2" [attr.aria-current]="step === nextStep(plan) ? 'step' : null">
              @if (step.done) {
                <i class="pi pi-check" role="img" [attr.aria-label]="'RESOLUTION_DONE' | translate"></i>
              }
              <span [class.fw-bold]="step === nextStep(plan)">{{ step.kind | translate }}</span>
              · {{ step.actor | translate }}
              @if (step.total) {
                · {{ 'RESOLUTION_PROGRESS' | translate: step }}
              }
              @if (!step.done) {
                @if (step.clients || step.simulations) {
                  · {{ 'RESOLUTION_CLIENTS' | translate: step }}
                }
                @if (step.obstacles) {
                  <div class="gt-loss">{{ 'RESOLUTION_OBSTACLES' | translate: step }}</div>
                }
                <ul>
                  @for (action of step.actions; track $index) {
                    <li>{{ action | stepDescription }}</li>
                  }
                </ul>
              }
            </li>
          }
        </ol>
      }
    </p-dialog>
  `
})
export class HintResolutionDialogComponent implements OnInit {
  private readonly securityActionService = inject(SecurityActionService);
  private readonly destroyRef = inject(DestroyRef);

  readonly idHint = input.required<number>();
  readonly closeDialog = output<void>();

  readonly resolution = signal<HintResolution | null>(null);

  ngOnInit(): void {
    this.securityActionService
      .getHintResolution(this.idHint())
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({ next: (resolution) => this.resolution.set(resolution), error: () => this.closeDialog.emit() });
  }

  /** The first step that is not done; the later ones wait for it. */
  nextStep(plan: HintResolution): HintResolutionStep | undefined {
    return plan.steps.find((step) => !step.done);
  }
}
