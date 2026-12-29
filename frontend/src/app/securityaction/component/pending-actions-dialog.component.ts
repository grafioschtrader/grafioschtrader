import { Component, DestroyRef, OnInit, computed, inject, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslatePipe } from '@ngx-translate/core';
import { Button } from '@openng/optimus-ui/button';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { Helper } from '../../lib/helper/helper';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { chainAfterStep } from '../model/pending-action-chain';
import { PendingActionChain, PendingActionStep } from '../model/security-action.model';
import { SecurityActionService } from '../service/security-action.service';
import { IsinChangeApplyPanelComponent } from './isin-change-apply-panel.component';
import { MergerApplyPanelComponent } from './merger-apply-panel.component';
import { SpinOffApplyPanelComponent } from './spin-off-apply-panel.component';

/**
 * Leads the tenant through the open security actions of a chain. Only the first open step has a preview, because the
 * units of the next one follow from its bookings. The tenant can stop after each step; what is open is asked from the
 * server every time, so the dialog continues there when it is opened again.
 */
@Component({
  selector: 'pending-actions-dialog',
  imports: [
    DialogModule,
    Button,
    TranslatePipe,
    IsinChangeApplyPanelComponent,
    MergerApplyPanelComponent,
    SpinOffApplyPanelComponent
  ],
  template: `
    <p-dialog
      [header]="'APPLY_PENDING_ACTIONS' | translate"
      [visible]="true"
      [style]="{ width: '90rem', maxWidth: '96vw' }"
      [modal]="true"
      (onHide)="close()">
      @if (chains(); as open) {
        @if (open.length > 1) {
          <select
            #choice
            class="form-select mb-2"
            [attr.aria-label]="'SECURITY_ACTION' | translate"
            (change)="selectChain(+choice.value)">
            @for (chain of open; track chain.steps[0].idSecurityAction; let i = $index) {
              <option [value]="i" [selected]="i === chainIndex()">
                {{ chain.steps[0].nameOld }} · {{ chain.steps[0].isinOld }} ({{ chain.steps.length }})
              </option>
            }
          </select>
        }
        @if (openSteps().length) {
          <p>{{ 'PENDING_ACTIONS_HELP' | translate }}</p>
        } @else {
          <p role="status">{{ 'PENDING_ACTIONS_NONE' | translate }}</p>
        }
      } @else if (!loading()) {
        <p-button [label]="'PENDING_ACTIONS_RETRY' | translate" [text]="true" (onClick)="load()" />
      }
      <ol style="list-style: none; padding-left: 0">
        @for (step of steps(); track step.idSecurityAction; let i = $index) {
          <li
            [class.fw-bold]="i === done().length"
            [attr.aria-current]="i === done().length ? 'step' : null"
            class="mb-1">
            @if (i < done().length) {
              <i class="pi pi-check" [attr.aria-label]="'APPLIED' | translate" role="img"></i>
            }
            {{ 'PENDING_ACTIONS_STEP' | translate: { step: i + 1, count: steps().length } }} ·
            {{ formatDate(step.actionDate) }} · {{ step.actionType | translate }}: {{ step.nameOld }} ·
            {{ step.isinOld }}
            @if (step.successors.length) {
              → {{ step.successors.join(', ') }}
            }
          </li>
        }
      </ol>
      @for (step of openSteps().slice(0, 1); track step.idSecurityAction) {
        @if (step.obstacle; as obstacle) {
          <div class="alert alert-warning" role="alert">
            <div>{{ obstacle | translate }}</div>
            <p-button
              [label]="'PENDING_ACTIONS_RETRY' | translate"
              [text]="true"
              [disabled]="loading()"
              (onClick)="load()" />
          </div>
        } @else {
          @switch (step.actionType) {
            @case ('ISIN_CHANGE') {
              <isin-change-apply-panel [actionId]="step.idSecurityAction" (applied)="stepApplied(step)" />
            }
            @case ('MERGER') {
              <merger-apply-panel [actionId]="step.idSecurityAction" (applied)="stepApplied(step)" />
            }
            @case ('SPIN_OFF') {
              <spin-off-apply-panel [actionId]="step.idSecurityAction" (applied)="stepApplied(step)" />
            }
            @default never;
          }
        }
      }
      @if (openSteps().length) {
        <div class="text-end">
          <p-button
            [label]="'PENDING_ACTIONS_LATER' | translate"
            severity="secondary"
            [outlined]="true"
            (onClick)="close()" />
        </div>
      }
    </p-dialog>
  `
})
export class PendingActionsDialogComponent implements OnInit {
  readonly closeDialog = output<ProcessedActionData>();
  /** The open chains, null until the server answered */
  readonly chains = signal<PendingActionChain[] | null>(null);
  readonly chainIndex = signal(0);
  /** Steps of the chain shown that were applied since the dialog opened */
  readonly done = signal<PendingActionStep[]>([]);
  readonly loading = signal(false);
  readonly openSteps = computed(() => this.chains()?.[this.chainIndex()]?.steps ?? []);
  readonly steps = computed(() => [...this.done(), ...this.openSteps()]);
  private readonly actions = inject(SecurityActionService);
  private readonly gps = inject(GlobalparameterService);
  private readonly destroyRef = inject(DestroyRef);
  private anyApplied = false;

  ngOnInit(): void {
    this.load();
  }

  /**
   * Reads what is open and stays in the chain shown as long as one of its steps is open.
   *
   * @param applied - The step applied just now, absent when only reading again
   */
  load(applied?: PendingActionStep): void {
    const remaining = this.openSteps().filter((step) => step !== applied);
    this.loading.set(true);
    this.actions
      .getPendingChains()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (chains) => this.showChains(chains, chainAfterStep(chains, remaining), applied),
        error: () => this.showChains(null, 0, applied)
      });
  }

  private showChains(chains: PendingActionChain[] | null, index: number | null, applied?: PendingActionStep): void {
    if (applied) {
      this.done.update((done) => [...done, applied]);
    }
    if (index == null && chains?.length) {
      // The chain is complete, the next one starts with its own steps
      this.done.set([]);
    }
    this.chainIndex.set(index ?? 0);
    this.chains.set(chains);
    this.loading.set(false);
  }

  selectChain(index: number): void {
    this.done.set([]);
    this.chainIndex.set(index);
  }

  stepApplied(step: PendingActionStep): void {
    this.anyApplied = true;
    this.load(step);
  }

  formatDate(date: string): string {
    return Helper.formatDateValueAsString(date, this.gps.getDateFormat()) ?? '';
  }

  close(): void {
    this.closeDialog.emit(
      new ProcessedActionData(this.anyApplied ? ProcessedAction.CREATED : ProcessedAction.NO_CHANGE)
    );
  }
}
