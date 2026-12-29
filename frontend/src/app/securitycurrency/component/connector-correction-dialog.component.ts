import { Component, computed, DestroyRef, inject, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { catchError, EMPTY, expand, Observable, of, Subject, switchMap, tap, timer } from 'rxjs';
import type { FieldValueChangeEvent } from '../../lib/datashowbase/editable-table.component';
import { AppHelper } from '../../lib/helper/app.helper';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { getConnectorCorrectionHelpId } from '../../shared/help/help.ids';
import {
  changedChoice,
  type ConnectorChoice,
  type ConnectorCorrection,
  type ConnectorCorrectionResult,
  type ConnectorCorrectionRow,
  type ConnectorProposals,
  proposalKey,
  remainingCorrections,
  toCorrectionRows,
  toCorrections
} from '../model/connector-proposal';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';
import { InstrumentDefectService } from '../service/instrument-defect.service';
import { ConnectorCorrectionTableComponent } from './connector-correction-table.component';

/** Interval at which the results of a waiting or running search are read. */
const SEARCH_POLL_MS = 10000;

/**
 * Corrects many defective securities and currency pairs in one go: with new history, intraday and dividend connectors or
 * another distribution frequency. An administrator can also end a security that is no longer traded, move it to another
 * stock exchange or mark it as without price data. A background search, which an administrator starts, finds the
 * corrections; the user checks the preselected ones, chooses others where needed and saves the selected rows. Every
 * security is saved through its normal update, so the usual checks and rights apply. A security that cannot be saved
 * keeps its row with the reason and does not stop the others.
 */
@Component({
  selector: 'connector-correction-dialog',
  imports: [ButtonModule, ConnectorCorrectionTableComponent, DialogModule, TranslatePipe],
  template: `
    <p-dialog
      [header]="'CORRECT_CONNECTORS' | translate"
      [visible]="true"
      [style]="{ width: '96vw' }"
      [modal]="true"
      [closable]="!saving()"
      [closeOnEscape]="!saving()"
      (onHide)="closeDialog.emit(saved() || searched())">
      <p>{{ 'CORRECT_CONNECTORS_HINT' | translate }}</p>
      @if (proposals(); as loaded) {
        @if (loaded.running) {
          <p role="status">{{ 'CONNECTOR_SEARCH_RUNNING' | translate }}</p>
        } @else if (notSearched()) {
          <p role="status">
            {{ 'CONNECTOR_SEARCH_NEVER' | translate: { count: notSearched() } }}
            @if (!loaded.startable) {
              {{ 'CONNECTOR_SEARCH_ADMIN' | translate }}
            }
          </p>
        }
      }
      <connector-correction-table [rows]="rows()" [saving]="saving()" (changed)="onChanged($event)" />
      <ng-template #footer>
        <button
          pButton
          type="button"
          style="margin-inline-end: auto"
          [rounded]="true"
          [attr.aria-label]="'CORRECT_CONNECTORS_HELP' | translate"
          (click)="helpLink()">
          <i class="pi pi-question" pButtonIcon></i>
        </button>
        @if (proposals()?.startable) {
          <button
            pButton
            type="button"
            severity="secondary"
            [disabled]="proposals()?.running || saving() || !rows().length"
            (click)="startSearch()">
            <i class="pi pi-search" pButtonIcon></i>
            <span pButtonLabel>{{ 'START_CONNECTOR_SEARCH' | translate }}</span>
          </button>
        }
        <button pButton type="button" [disabled]="!chosenCount() || saving()" [loading]="saving()" (click)="save()">
          <i class="pi pi-check" pButtonIcon></i>
          <span pButtonLabel>{{ 'CONNECTORS_SAVE_SELECTED' | translate: { count: chosenCount() } }}</span>
        </button>
      </ng-template>
    </p-dialog>
  `
})
export class ConnectorCorrectionDialogComponent {
  /** Emits whether a security was saved or a search has run, so that the defects are read again. */
  readonly closeDialog = output<boolean>();

  readonly proposals = signal<ConnectorProposals | null>(null);
  readonly saving = signal(false);
  readonly saved = signal(false);
  /** Whether a search was waiting or running while the dialog was open. */
  private readonly searched = signal(false);
  /** What the user has set, by row; new results of the search do not discard it. */
  private readonly choices = signal<Record<string, ConnectorChoice>>({});
  /**
   * Rows saved here. A defect can outlast the save, until the data are reloaded or the change request is accepted, and
   * must not be offered again.
   */
  private readonly savedKeys = signal<ReadonlySet<string>>(new Set());

  /** Why a row could not be saved, until the user changes it. */
  private readonly saveErrors = signal<Record<string, string>>({});

  readonly rows = computed(() => {
    const proposals = this.proposals();
    const state = { choices: this.choices(), saveErrors: this.saveErrors(), savedKeys: this.savedKeys() };
    return proposals ? toCorrectionRows(proposals, state, this.translate, this.formatDate) : [];
  });
  readonly chosenCount = computed(() => this.rows().filter((row) => row.chosen).length);
  readonly notSearched = computed(
    () =>
      (this.proposals()?.rows ?? []).filter((row) => row.checkedAt == null && !this.savedKeys().has(proposalKey(row)))
        .length
  );

  private readonly translateService = inject(TranslateService);
  private readonly gps = inject(GlobalparameterService);
  private readonly translate = (key: string, params?: Record<string, unknown>): string =>
    this.translateService.instant(key, params);
  private readonly formatDate = (day: string): string => AppHelper.getDateByFormat(this.gps, day);
  private readonly instrumentDefectService = inject(InstrumentDefectService);
  private readonly messageToastService = inject(MessageToastService);
  private readonly destroyRef = inject(DestroyRef);
  /** Reads the proposals after a delay in milliseconds; a newer request replaces a waiting one. */
  private readonly loadRequests = new Subject<number>();

  constructor() {
    this.loadRequests
      .pipe(
        switchMap((delay) => (delay ? timer(delay) : of(0))),
        switchMap(() => this.instrumentDefectService.getConnectorProposals().pipe(catchError(() => EMPTY))),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe((proposals) => {
        // An unchanged answer keeps the rows, so that an open selection list stays open
        if (JSON.stringify(proposals) !== JSON.stringify(this.proposals())) {
          this.proposals.set(proposals);
        }
        if (proposals.running) {
          this.searched.set(true);
          this.loadRequests.next(SEARCH_POLL_MS);
        }
      });
    this.loadRequests.next(0);
  }

  /** Opens the section on correcting multiple defects in the user's language. */
  helpLink(): void {
    const language = this.gps.getUserLang();
    this.gps.toExternalHelpWebpage(language, getConnectorCorrectionHelpId(language));
  }

  onChanged({ row, field, newValue }: FieldValueChangeEvent<ConnectorCorrectionRow>): void {
    const current = this.rows().find((r) => r.rowKey === row.rowKey);
    if (current) {
      const choice = changedChoice(current, field.field, newValue);
      this.choices.update((choices) => ({ ...choices, [row.rowKey]: choice }));
      this.saveErrors.update(({ [row.rowKey]: _, ...others }) => others);
    }
  }

  startSearch(): void {
    this.instrumentDefectService
      .startConnectorSearch()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => this.loadRequests.next(0));
  }

  /** Saves the selected corrections with as few requests as possible and reports how many succeeded. */
  save(): void {
    const count = { saved: 0, requested: 0, failed: 0 };
    let open = toCorrections(this.rows());
    const sendOpen = (): Observable<unknown> =>
      open.length
        ? this.instrumentDefectService.correctConnectors(open).pipe(
            tap((results) => {
              this.applyResults(open, results, count);
              open = remainingCorrections(open, results);
            })
          )
        : EMPTY;
    this.saving.set(true);
    sendOpen()
      .pipe(
        expand(sendOpen),
        // The service has shown the reason; what was saved before stays saved
        catchError(() => EMPTY),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe({
        complete: () => {
          count.failed += open.reduce((sum, correction) => sum + correction.rowKeys.length, 0);
          this.saving.set(false);
          this.messageToastService.showMessageI18n(
            count.failed ? InfoLevelType.WARNING : InfoLevelType.SUCCESS,
            'CONNECTORS_SAVED',
            count
          );
          this.loadRequests.next(0);
        }
      });
  }

  /** Removes the rows of saved securities and keeps the reason in those of the others. */
  private applyResults(
    sent: ConnectorCorrection[],
    results: ConnectorCorrectionResult[],
    count: { saved: number; requested: number; failed: number }
  ): void {
    const errors = new Map(results.map((result) => [result.idSecuritycurrency, result.error]));
    for (const { idSecuritycurrency, changeRequest, rowKeys } of sent) {
      const error = errors.get(idSecuritycurrency);
      if (error === undefined) {
        continue;
      }
      if (error === null) {
        count[changeRequest ? 'requested' : 'saved'] += rowKeys.length;
        this.saved.set(true);
        this.savedKeys.update((keys) => new Set([...keys, ...rowKeys]));
      } else {
        count.failed += rowKeys.length;
        this.saveErrors.update((all) => ({ ...all, ...Object.fromEntries(rowKeys.map((key) => [key, error])) }));
      }
    }
  }
}
