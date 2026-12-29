import { Component, computed, DestroyRef, inject, OnInit, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslatePipe } from '@ngx-translate/core';
import { ConfirmationService, MenuItem } from '@openng/optimus-ui/api';
import { catchError, EMPTY, finalize, map, Subject, switchMap, timer } from 'rxjs';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { BaseSettings } from '../../lib/base.settings';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { AppHelper } from '../../lib/helper/app.helper';
import { HelpIds } from '../../lib/help/help.ids';
import { IGlobalMenuAttach } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { GlobalGTSessionNames } from '../../shared/global.gt.session.names';
import { SecurityActionService } from '../service/security-action.service';
import { SecurityAction } from '../model/security-action.model';
import {
  HINT_REASONS,
  HintPrefill,
  isRecording,
  isResearching,
  isUnsettled,
  nextStepKey,
  SecurityActionHintReason,
  SecurityActionHintRow,
  SecurityActionResearchOffer,
  splitHintOf
} from '../model/security-action-hint';
import { describeResearchOffer, describeResearchProgress } from '../model/research-offer.text';
import { HintResolutionDialogComponent } from './hint-resolution-dialog.component';
import { ResearchStartDialogComponent } from './research-start-dialog.component';
import { SecurityActionCreateDialogComponent } from './security-action-create-dialog.component';
import { SecurityActionHintRecordDialogComponent } from './security-action-hint-record-dialog.component';
import { SecurityActionSplitDialogComponent } from './security-action-split-dialog.component';

/** A row with the values that are shown translated. */
type HintTableRow = SecurityActionHintRow & {
  hintSources: string;
  hintState: string;
  hintResearch: string;
  hintRecording: string;
};

/** Interval at which the list is read again while a research or a recording waits or runs. */
const POLL_MS = 5000;

/**
 * Work list of the administrator with the hints to missing security actions. From here the next step of a hint is
 * recorded, several ISIN changes are recorded at once, the plan to resolve a contradiction is shown, the GTNet peers are asked, a research with a language model is
 * started, and a hint is dismissed or reopened.
 */
@Component({
  selector: 'security-action-hint-table',
  imports: [
    ConfigurableTableComponent,
    HintResolutionDialogComponent,
    ResearchStartDialogComponent,
    SecurityActionCreateDialogComponent,
    SecurityActionHintRecordDialogComponent,
    SecurityActionSplitDialogComponent,
    TranslatePipe
  ],
  template: `
    <div
      class="data-container"
      (click)="publishMenu()"
      [class]="{ 'active-border': isActivated(), 'passiv-border': !isActivated() }">
      <configurable-table
        [data]="rows()"
        [fields]="fields"
        [fieldsRevision]="fieldsRevision()"
        dataKey="idSecurityActionHint"
        [selection]="selected()"
        (selectionChange)="select($event)"
        [valueGetterFn]="valueGetter"
        [baseLocale]="baseLocale"
        [customSortFn]="customSorter"
        [multiSortMeta]="multiSortMeta"
        [paginator]="true"
        [showContextMenu]="true"
        [contextMenuItems]="contextMenuItems()"
        [contextMenuAppendTo]="'body'">
        <h4 caption>{{ 'SECURITY_ACTION_HINTS' | translate }}</h4>
      </configurable-table>
      @if (blocked(); as params) {
        <p role="status">{{ 'SECURITY_ACTION_HINT_BLOCKED' | translate: params }}</p>
      }
      @if (researchRefusal(); as reason) {
        <p role="status">{{ 'SECURITY_ACTION_RESEARCH_START' | translate }}: {{ reason | translate }}</p>
      }
      @if (total() > rows().length) {
        <p role="status">{{ 'SECURITY_ACTION_HINTS_MORE' | translate: { shown: rows().length, total: total() } }}</p>
      }
    </div>
    @if (prefill(); as opened) {
      @if (splitHintOf(opened); as hint) {
        <security-action-split [prefill]="hint" (closeDialog)="closeSplitDialog(hint, $event)" />
      } @else {
        <security-action-create [visibleDialog]="true" [prefill]="opened" (closeDialog)="closeDialog($event)" />
      }
    }
    @if (recordingSeveral()) {
      <security-action-hint-record (closeDialog)="closeRecordDialog($event)" />
    }
    @if (resolving(); as idHint) {
      <hint-resolution-dialog [idHint]="idHint" (closeDialog)="closeResolution()" />
    }
    @if (researchStart(); as research) {
      <research-start-dialog
        headerKey="SECURITY_ACTION_RESEARCH_START"
        [message]="research.message"
        (start)="acceptResearch(research.hint, $event)"
        (closeDialog)="researchStart.set(null)" />
    }
  `
})
export class SecurityActionHintTableComponent extends TableConfigBase implements OnInit, IGlobalMenuAttach {
  private readonly securityActionService = inject(SecurityActionService);
  private readonly activePanelService = inject(ActivePanelService);
  private readonly messageToastService = inject(MessageToastService);
  private readonly confirmationService = inject(ConfirmationService);
  private readonly destroyRef = inject(DestroyRef);

  /** Emits the number of hints that need a decision after every load. */
  readonly unsettledChange = output<number>();
  /** Emits when an action was recorded from a hint. */
  readonly actionRecorded = output<void>();

  readonly rows = signal<HintTableRow[]>([]);
  readonly total = signal(0);
  readonly selected = signal<HintTableRow | null>(null);
  readonly contextMenuItems = signal<MenuItem[]>([]);
  readonly prefill = signal<HintPrefill | null>(null);
  /** True while the dialog to record several ISIN changes is shown. */
  readonly recordingSeveral = signal(false);
  /** The hint whose resolution plan is shown. */
  readonly resolving = signal<number | null>(null);
  /** A research whose start the administrator is asked to confirm; the dialog is shown while it is set. */
  readonly researchStart = signal<{ hint: SecurityActionHintRow; message: string } | null>(null);
  protected readonly splitHintOf = splitHintOf;
  private readonly showClosed = signal(false);
  /** True while the peers are asked, so that the same question is not sent twice. */
  private readonly asking = signal(false);
  /** Whether a research can be started, null until the server has answered. */
  private readonly offer = signal<SecurityActionResearchOffer | null>(null);
  /** Why no research of the selected hint can be started. */
  readonly researchRefusal = computed(() => {
    const hint = this.selected();
    return hint && isUnsettled(hint) ? (this.offer()?.reasonKey ?? null) : null;
  });
  /** The spin-off that prevents the next step of the selected hint, as values of the explanation. */
  readonly blocked = computed(() => {
    const hint = this.selected();
    return hint?.blockingSpinOff
      ? { name: hint.name, date: AppHelper.getDateByFormat(this.gps, hint.blockingSpinOff) }
      : null;
  });
  /** Requests to load the list; true for one that follows from a running task and not from the user. */
  private readonly loadRequests = new Subject<boolean>();

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'name', true, false, { width: 220 });
    this.addColumnFeqH(DataType.String, 'tickerSymbol', true, true, { width: 80 });
    this.addColumnFeqH(DataType.String, 'currency', true, true, { width: 60 });
    this.addColumnFeqH(DataType.String, 'isinOld', true, false, { width: 110 });
    this.addColumnFeqH(DataType.String, 'isinTarget', true, true, { width: 110 });
    this.addColumnFeqH(DataType.String, 'hintSources', true, true, { width: 160 });
    this.addColumnFeqH(DataType.DateTimeString, 'firstSeen', true, true, { width: 110 });
    this.addColumnFeqH(DataType.DateTimeString, 'lastSeen', true, true, { width: 110 });
    this.addColumnFeqH(DataType.NumericInteger, 'occurrences', true, true, { width: 70 });
    this.addColumnFeqH(DataType.String, 'hintState', true, false, { width: 200 });
    this.addColumnFeqH(DataType.String, 'hintRecording', true, true, { width: 140 });
    this.addColumnFeqH(DataType.String, 'hintResearch', true, true, { width: 180 });
    this.multiSortMeta.push({ field: 'lastSeen', order: -1 });
    this.prepareTableAndTranslate();
    this.loadRequests
      .pipe(
        switchMap((polled) =>
          timer(polled ? POLL_MS : 0).pipe(
            switchMap(() =>
              this.securityActionService.getHints(
                this.showClosed() ? ['OPEN', 'READY', 'NEEDS_INPUT', 'RECORDED', 'DISMISSED', 'OBSOLETE'] : []
              )
            ),
            map((list) => ({ list, polled })),
            catchError(() => EMPTY)
          )
        ),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe(({ list, polled }) => {
        const rows = list.hints.map((hint) => ({
          ...hint,
          hintSources: hint.sources.map((source) => this.translateService.instant(source)).join(', '),
          hintState: this.describeState(hint),
          hintResearch: this.describeResearch(hint),
          hintRecording: this.describeRecording(hint)
        }));
        const recordingBefore = this.rows().filter(isRecording).length;
        this.rows.set(rows);
        // A recording that has ended may have added an action to the tree
        if (polled && rows.filter(isRecording).length < recordingBefore) {
          this.actionRecorded.emit();
        }
        this.total.set(list.total);
        this.unsettledChange.emit(list.unsettled);
        const before = this.selected();
        const after = rows.find((row) => row.idSecurityActionHint === before?.idSecurityActionHint) ?? null;
        this.selected.set(after);
        // A list that is read again on its own must neither activate the panel nor replace an open menu needlessly
        if (!polled) {
          this.publishMenu();
        } else if (after?.revision !== before?.revision || after?.hintResearch !== before?.hintResearch) {
          if (this.isActivated()) {
            this.publishMenu();
          } else {
            this.contextMenuItems.set(this.translatedEditMenu());
          }
        }
        if (rows.some((row) => isResearching(row) || isRecording(row))) {
          this.loadRequests.next(true);
        }
      });
    this.destroyRef.onDestroy(() => this.activePanelService.destroyPanel(this));
  }

  ngOnInit(): void {
    this.loadRequests.next(false);
    this.securityActionService
      .getResearchOffer()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (offer) => {
          this.offer.set(offer);
          this.contextMenuItems.set(this.translatedEditMenu());
        },
        error: () => {}
      });
  }

  /** State of a hint, or the spin-off that has to be deleted before its next step can be recorded. */
  private describeState(hint: SecurityActionHintRow): string {
    return hint.blockingSpinOff
      ? this.translateService.instant('HINT_STATE_BLOCKED', {
          date: AppHelper.getDateByFormat(this.gps, hint.blockingSpinOff)
        })
      : this.translateService.instant('HINT_STATE_' + hint.state);
  }

  /** Outcome of the latest finished research and the state of one that waits, runs or failed. */
  private describeResearch(hint: SecurityActionHintRow): string {
    return describeResearchProgress(
      this.translateService,
      hint.researchOutcome && 'SECURITY_ACTION_RESEARCH_OUTCOME_' + hint.researchOutcome,
      hint.research
    );
  }

  /** State of a recording in the background that waits, runs or failed. */
  private describeRecording({ recording }: SecurityActionHintRow): string {
    if (!recording) {
      return '';
    }
    const state = this.translateService.instant('SECURITY_ACTION_HINT_RECORDING_' + recording.state);
    return recording.messageKey ? state + ': ' + this.translateService.instant(recording.messageKey) : state;
  }

  select(row: HintTableRow | HintTableRow[] | null): void {
    this.selected.set(Array.isArray(row) ? (row[0] ?? null) : row);
    this.publishMenu();
  }

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  onComponentClick(): void {
    this.publishMenu();
  }

  hideContextMenu(): void {}

  callMeDeactivate(): void {}

  getHelpContextId(): string {
    return HelpIds.HELP_BASEDATA_SECURITY_ACTION;
  }

  publishMenu(): void {
    const editMenu = this.editMenu();
    const showMenu: MenuItem[] = [
      {
        label: 'SECURITY_ACTION_HINTS_ALL',
        icon: this.showClosed() ? BaseSettings.ICONNAME_SQUARE_CHECK : BaseSettings.ICONNAME_SQUARE_EMTPY,
        command: () => {
          this.showClosed.update((value) => !value);
          this.loadRequests.next(false);
        }
      },
      ...(this.getMenuShowOptions() ?? [])
    ];
    TranslateHelper.translateMenuItems([...editMenu, ...showMenu], this.translateService);
    this.contextMenuItems.set(editMenu);
    this.activePanelService.activatePanel(this, { showMenu, editMenu });
  }

  private translatedEditMenu(): MenuItem[] {
    const editMenu = this.editMenu();
    TranslateHelper.translateMenuItems(editMenu, this.translateService);
    return editMenu;
  }

  private editMenu(): MenuItem[] {
    return [
      ...this.hintMenu(),
      {
        label: 'SECURITY_ACTION_HINTS_RECORD' + BaseSettings.DIALOG_MENU_SUFFIX,
        disabled: !this.rows().some((row) => row.state === 'READY'),
        command: () => this.recordingSeveral.set(true)
      }
    ];
  }

  private hintMenu(): MenuItem[] {
    const hint = this.selected();
    if (!hint) {
      return [];
    }
    if (hint.state === 'DISMISSED') {
      return [{ label: 'SECURITY_ACTION_HINT_REOPEN', command: () => this.decide(hint, null) }];
    }
    if (!isUnsettled(hint)) {
      return [];
    }
    return [
      hint.needsResolution
        ? {
            label: 'SECURITY_ACTION_HINT_RESOLUTION' + BaseSettings.DIALOG_MENU_SUFFIX,
            command: () => this.resolving.set(hint.idSecurityActionHint)
          }
        : {
            label:
              (hint.state === 'READY' ? 'SECURITY_ACTION_HINT_RECORD' : 'SECURITY_ACTION_HINT_BY_HAND') +
              BaseSettings.DIALOG_MENU_SUFFIX,
            disabled: isRecording(hint),
            command: () => this.open(hint.idSecurityActionHint)
          },
      { label: 'SECURITY_ACTION_HINT_ASK_PEERS', disabled: this.asking(), command: () => this.askPeers(hint) },
      {
        label: 'SECURITY_ACTION_RESEARCH_START' + BaseSettings.DIALOG_MENU_SUFFIX,
        disabled: !this.offer()?.possible || isResearching(hint),
        command: () => this.confirmResearch(hint)
      },
      {
        label: 'SECURITY_ACTION_HINT_DISMISS',
        items: HINT_REASONS.map((reason) => ({
          label: 'HINT_REASON_' + reason,
          command: () => this.decide(hint, reason)
        }))
      }
    ];
  }

  private open(idHint: number): void {
    this.securityActionService
      .getHintPrefill(idHint)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((prefill) => this.prefill.set(prefill));
  }

  private askPeers(hint: SecurityActionHintRow): void {
    this.asking.set(true);
    this.publishMenu();
    this.securityActionService
      .askPeers(hint.idSecurityActionHint)
      .pipe(
        finalize(() => {
          this.asking.set(false);
          this.loadRequests.next(false);
        }),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe({
        next: () => this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'SECURITY_ACTION_HINT_ASKED'),
        error: () => {}
      });
  }

  /**
   * Tells what the research costs and passes on, as it is at this moment, and starts it on confirmation, or without
   * asking once the administrator has chosen so in this browser.
   */
  private confirmResearch(hint: SecurityActionHintRow): void {
    this.securityActionService
      .getResearchOffer()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (offer) => {
          this.offer.set(offer);
          if (!offer.possible) {
            return;
          }
          if (
            this.usersettingsService.readSingleValue(GlobalGTSessionNames.SECURITY_ACTION_RESEARCH_NO_CONFIRM) === true
          ) {
            this.startResearch(hint);
          } else {
            const message = describeResearchOffer(
              this.translateService,
              offer,
              hint.name,
              'SECURITY_ACTION_RESEARCH_COST',
              'SECURITY_ACTION_RESEARCH_CHECK'
            );
            this.researchStart.set({ hint, message });
          }
        },
        error: () => {}
      });
  }

  /**
   * Starts the confirmed research.
   *
   * @param hint - The hint
   * @param doNotShowAgain - Whether further researches of hints start without asking in this browser
   */
  acceptResearch(hint: SecurityActionHintRow, doNotShowAgain: boolean): void {
    this.researchStart.set(null);
    if (doNotShowAgain) {
      this.usersettingsService.saveSingleValue(GlobalGTSessionNames.SECURITY_ACTION_RESEARCH_NO_CONFIRM, true);
    }
    this.startResearch(hint);
  }

  private startResearch(hint: SecurityActionHintRow): void {
    this.securityActionService
      .startResearch(hint)
      .pipe(
        finalize(() => this.loadRequests.next(false)),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe({
        next: () => this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'SECURITY_ACTION_RESEARCH_STARTED'),
        error: () => {}
      });
  }

  /** The list is loaded again after a refusal as well, because the hint has changed then. */
  private decide(hint: SecurityActionHintRow, reason: SecurityActionHintReason | null): void {
    this.securityActionService
      .decideHint(hint, reason)
      .pipe(
        finalize(() => this.loadRequests.next(false)),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe({ error: () => {} });
  }

  /** The state may have changed since the list was read, for example because a client has reversed its application. */
  closeResolution(): void {
    this.resolving.set(null);
    this.loadRequests.next(false);
  }

  closeRecordDialog(started: boolean): void {
    this.recordingSeveral.set(false);
    if (started) {
      this.loadRequests.next(false);
    }
  }

  closeDialog(processed: ProcessedActionData): void {
    this.prefill.set(null);
    this.loadRequests.next(false);
    if (processed.action === ProcessedAction.CREATED) {
      this.actionRecorded.emit();
      this.offerNextStep(processed.data);
    }
  }

  /** The security may have been saved without the split; then the same step is still the next one and is not offered. */
  closeSplitDialog(opened: HintPrefill, processed: ProcessedActionData): void {
    this.prefill.set(null);
    this.loadRequests.next(false);
    if (processed.action === ProcessedAction.UPDATED) {
      this.securityActionService
        .getHint(opened.detail.hint.idSecurityActionHint)
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((detail) => {
          if (isUnsettled(detail.hint) && nextStepKey(detail) !== nextStepKey(opened.detail)) {
            this.confirmNextStep(detail.hint);
          }
        });
    }
  }

  /** Offers the further step of a chain, which belongs to the successor, or of a spin-off to the same security. */
  private offerNextStep(saved: SecurityAction): void {
    const successor = saved.securityNew;
    const id =
      successor && 'idSecuritycurrency' in successor
        ? successor.idSecuritycurrency
        : saved.securityOld?.idSecuritycurrency;
    if (id == null) {
      return;
    }
    this.securityActionService
      .getHints(['READY', 'NEEDS_INPUT'], id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(({ hints: [next] }) => {
        if (next) {
          this.confirmNextStep(next);
        }
      });
  }

  private confirmNextStep(hint: SecurityActionHintRow): void {
    this.confirmationService.confirm({
      header: this.translateService.instant('SECURITY_ACTION_HINT'),
      message: this.translateService.instant('SECURITY_ACTION_HINT_CONTINUE', { name: hint.name }),
      accept: () => this.open(hint.idSecurityActionHint)
    });
  }
}
