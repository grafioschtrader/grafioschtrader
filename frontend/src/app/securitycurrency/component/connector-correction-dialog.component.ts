import { Component, computed, DestroyRef, inject, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { catchError, concatMap, EMPTY, from, map, Observable, of, Subject, switchMap, timer } from 'rxjs';
import type { FieldValueChangeEvent } from '../../lib/datashowbase/editable-table.component';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import {
  changedChoice,
  type ConnectorChoice,
  type ConnectorCorrection,
  type ConnectorCorrectionRow,
  type ConnectorProposals,
  proposalKey,
  toCorrectionRow,
  toCorrections
} from '../model/connector-proposal';
import { InstrumentDefectService } from '../service/instrument-defect.service';
import { SecurityService } from '../service/security.service';
import { ConnectorCorrectionTableComponent } from './connector-correction-table.component';

/** Interval at which the results of a waiting or running search are read. */
const SEARCH_POLL_MS = 10000;

/**
 * Corrects the defective history, intraday and dividend connectors of many securities in one go. A background search, which an administrator
 * starts, tests the connectors; the user checks the preselected ones, chooses others where needed and saves the selected
 * rows. Every security is saved through its normal update, one after the other, so the usual checks and rights apply
 * and a failure does not stop the others.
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
      (onHide)="closeDialog.emit(saved())">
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
  /** Emits whether a security was saved. */
  readonly closeDialog = output<boolean>();

  readonly proposals = signal<ConnectorProposals | null>(null);
  readonly saving = signal(false);
  readonly saved = signal(false);
  /** What the user has set, by row; new results of the search do not discard it. */
  private readonly choices = signal<Record<string, ConnectorChoice>>({});
  /**
   * Rows saved here. A defect can outlast the save, until the data are reloaded or the change request is accepted, and
   * must not be offered again.
   */
  private readonly savedKeys = signal<ReadonlySet<string>>(new Set());

  readonly rows = computed(() =>
    (this.proposals()?.rows ?? [])
      .filter((row) => !this.savedKeys().has(proposalKey(row)))
      .map((row) => toCorrectionRow(row, this.choices()[proposalKey(row)], this.translate))
  );
  readonly chosenCount = computed(() => this.rows().filter((row) => row.chosen).length);
  readonly notSearched = computed(() => this.rows().filter((row) => row.checkedAt == null).length);

  private readonly translateService = inject(TranslateService);
  private readonly translate = (key: string): string => this.translateService.instant(key);
  private readonly instrumentDefectService = inject(InstrumentDefectService);
  private readonly securityService = inject(SecurityService);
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
          this.loadRequests.next(SEARCH_POLL_MS);
        }
      });
    this.loadRequests.next(0);
  }

  onChanged({ row, field, newValue }: FieldValueChangeEvent<ConnectorCorrectionRow>): void {
    const current = this.rows().find((r) => r.rowKey === row.rowKey);
    if (current) {
      const choice = changedChoice(current, field.field, newValue);
      this.choices.update((choices) => ({ ...choices, [row.rowKey]: choice }));
    }
  }

  startSearch(): void {
    this.instrumentDefectService
      .startConnectorSearch()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => this.loadRequests.next(0));
  }

  /** Saves the selected connectors security by security and reports how many succeeded. */
  save(): void {
    const corrections = toCorrections(this.rows());
    const count = { saved: 0, requested: 0, failed: 0 };
    this.saving.set(true);
    from(corrections)
      .pipe(
        concatMap((correction) => this.saveOne(correction).pipe(map((success) => ({ correction, success })))),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe({
        next: ({ correction, success }) => {
          const fields = correction.rowKeys.length;
          if (success) {
            count[correction.changeRequest ? 'requested' : 'saved'] += fields;
            this.saved.set(true);
            this.savedKeys.update((keys) => new Set([...keys, ...correction.rowKeys]));
          } else {
            count.failed += fields;
          }
        },
        complete: () => {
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

  /** Changes only the connectors of the security as it is stored now. The services show the reason of a failure. */
  private saveOne({ idSecuritycurrency, history, intraday, dividend }: ConnectorCorrection): Observable<boolean> {
    return this.securityService.getSecurityByIdSecuritycurrency(idSecuritycurrency).pipe(
      switchMap((security) => {
        if (history) {
          security.idConnectorHistory = history.idConnector;
          security.urlHistoryExtend = history.urlExtension;
        }
        if (intraday) {
          security.idConnectorIntra = intraday.idConnector;
          security.urlIntraExtend = intraday.urlExtension;
        }
        if (dividend) {
          security.idConnectorDividend = dividend.idConnector;
          security.urlDividendExtend = dividend.urlExtension;
        }
        return this.securityService.update(security);
      }),
      map(() => true),
      catchError(() => of(false))
    );
  }
}
