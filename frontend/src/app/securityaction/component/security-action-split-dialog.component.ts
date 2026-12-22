import { Component, computed, DestroyRef, inject, input, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { ConfirmationService } from '@openng/optimus-ui/api';
import { Button } from '@openng/optimus-ui/button';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { ShowRecordConfigBase } from '../../lib/datashowbase/show.record.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AppHelper } from '../../lib/helper/app.helper';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { SecurityEditComponent } from '../../shared/securitycurrency/security-edit.component';
import { SplitEntry } from '../../shared/securitycurrency/split-entry';
import { HintPrefill } from '../model/security-action-hint';
import { SecurityActionService } from '../service/security-action.service';
import { SecurityActionEvidenceComponent } from './security-action-evidence.component';
import { SecurityActionHintPanelComponent } from './security-action-hint-panel.component';

/**
 * The next step of a hint when it is a split that keeps the ISIN. It first shows the known steps and the sources, where
 * the user chooses among differing variants, and then opens the security dialog on its split tab, which knows no hints.
 */
@Component({
  selector: 'security-action-split',
  imports: [
    Button,
    DialogModule,
    SecurityActionEvidenceComponent,
    SecurityActionHintPanelComponent,
    SecurityEditComponent,
    TranslatePipe
  ],
  template: `
    @if (entry(); as opened) {
      <security-edit
        [securityCurrencypairCallParam]="prefill().securityOld"
        [splitEntry]="opened"
        [visibleEditSecurityDialog]="true"
        (closeDialog)="closeDialog.emit($event)" />
    } @else {
      <p-dialog
        [header]="'SECURITY_ACTION_HINT_SPLIT' | translate: { name: prefill().securityOld.name }"
        [visible]="true"
        [style]="{ width: '600px', maxWidth: '96vw' }"
        [modal]="true"
        (onHide)="cancel()">
        <security-action-hint-panel
          [detail]="prefill().detail"
          [variantCount]="drafts().length"
          [variant]="variant()"
          (variantChange)="variant.set($event)" />
        <security-action-evidence [detail]="prefill().detail" [draft]="terms()" (discard)="discardResearch()" />
        @if (enterable()) {
          <p>
            @if (proposed(); as split) {
              {{ 'SECURITY_ACTION_HINT_SPLIT_PROPOSED' | translate: split }}
            } @else {
              {{ 'SECURITY_ACTION_HINT_SPLIT_BY_HAND' | translate }}
            }
            {{ 'SECURITY_ACTION_HINT_SPLIT_SAVE' | translate }}
          </p>
          <p-button [label]="'SECURITY_ACTION_HINT_SPLIT_OPEN' | translate" (onClick)="openSplits()" />
        }
      </p-dialog>
    }
  `
})
export class SecurityActionSplitDialogComponent {
  private readonly gps = inject(GlobalparameterService);
  private readonly translateService = inject(TranslateService);
  private readonly confirmationService = inject(ConfirmationService);
  private readonly securityActionService = inject(SecurityActionService);
  private readonly destroyRef = inject(DestroyRef);

  readonly prefill = input.required<HintPrefill>();
  readonly closeDialog = output<ProcessedActionData>();

  readonly variant = signal(0);
  /** Set once the user goes on to the split tab. */
  readonly entry = signal<SplitEntry | null>(null);

  readonly drafts = computed(() => this.prefill().detail.splitDrafts);
  private readonly draft = computed(() => this.drafts()[this.variant()] ?? null);
  readonly terms = computed(() => {
    const draft = this.draft();
    return draft ? { ...draft, allotments: [], fractionPrice: null } : null;
  });
  /** A split that lies ahead is entered from its day on, and some securities have none. */
  readonly enterable = computed(
    () => !this.prefill().detail.questions.some((question) => ['SPLIT_NOT_POSSIBLE', 'FUTURE_DATE'].includes(question))
  );

  private readonly dateField = ShowRecordConfigBase.createColumnConfig(DataType.DateString, 'splitDate', null);
  /** Date and ratio of the chosen variant as they are written into the split table. */
  readonly proposed = computed(() => {
    const draft = this.draft();
    return draft
      ? {
          date: AppHelper.getValueByPathWithField(this.gps, this.translateService, draft, this.dateField, 'splitDate'),
          ratio: draft.fromFactor + ':' + draft.toFactor
        }
      : null;
  });

  openSplits(): void {
    this.entry.set({ split: this.draft() });
  }

  /** Hiding the dialog because the security dialog takes its place is no cancellation. */
  cancel(): void {
    if (!this.entry()) {
      this.closeDialog.emit(new ProcessedActionData(ProcessedAction.NO_CHANGE));
    }
  }

  /** Removes the result of the research. The hint is another one afterwards, also after a refusal. */
  discardResearch(): void {
    this.confirmationService.confirm({
      header: this.translateService.instant('SECURITY_ACTION_RESEARCH_DISCARD'),
      message: this.translateService.instant('SECURITY_ACTION_RESEARCH_DISCARD_CONFIRM'),
      accept: () =>
        this.securityActionService
          .discardResearch(this.prefill().detail.hint)
          .pipe(takeUntilDestroyed(this.destroyRef))
          .subscribe({ next: () => this.cancel(), error: () => this.cancel() })
    });
  }
}
