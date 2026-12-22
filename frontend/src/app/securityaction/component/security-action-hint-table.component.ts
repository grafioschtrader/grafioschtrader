import { Component, DestroyRef, inject, OnInit, output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslatePipe } from '@ngx-translate/core';
import { ConfirmationService, MenuItem } from '@openng/optimus-ui/api';
import { finalize, Subject, switchMap } from 'rxjs';
import { TableConfigBase } from '../../lib/datashowbase/table.config.base';
import { ConfigurableTableComponent } from '../../lib/datashowbase/configurable-table.component';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { BaseSettings } from '../../lib/base.settings';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { HelpIds } from '../../lib/help/help.ids';
import { IGlobalMenuAttach } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { SecurityActionService } from '../service/security-action.service';
import { SecurityAction } from '../model/security-action.model';
import {
  HINT_REASONS,
  HintPrefill,
  isUnsettled,
  SecurityActionHintReason,
  SecurityActionHintRow
} from '../model/security-action-hint';
import { SecurityActionCreateDialogComponent } from './security-action-create-dialog.component';

/** A row with the values that are shown translated. */
type HintTableRow = SecurityActionHintRow & { hintSources: string; hintState: string };

/**
 * Work list of the administrator with the hints to missing security actions. From here the next step of a hint is
 * recorded, the GTNet peers are asked, and a hint is dismissed or reopened.
 */
@Component({
  selector: 'security-action-hint-table',
  imports: [ConfigurableTableComponent, SecurityActionCreateDialogComponent, TranslatePipe],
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
      @if (total() > rows().length) {
        <p role="status">{{ 'SECURITY_ACTION_HINTS_MORE' | translate: { shown: rows().length, total: total() } }}</p>
      }
    </div>
    @if (prefill(); as opened) {
      <security-action-create [visibleDialog]="true" [prefill]="opened" (closeDialog)="closeDialog($event)" />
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
  private readonly showClosed = signal(false);
  /** True while the peers are asked, so that the same question is not sent twice. */
  private readonly asking = signal(false);
  private readonly loadRequests = new Subject<void>();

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
    this.addColumnFeqH(DataType.String, 'hintState', true, false, {
      width: 160,
      translateValues: TranslateValue.NORMAL
    });
    this.multiSortMeta.push({ field: 'lastSeen', order: -1 });
    this.prepareTableAndTranslate();
    this.loadRequests
      .pipe(
        switchMap(() =>
          this.securityActionService.getHints(
            this.showClosed() ? ['OPEN', 'READY', 'NEEDS_INPUT', 'RECORDED', 'DISMISSED', 'OBSOLETE'] : []
          )
        ),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe((list) => {
        const rows = list.hints.map((hint) => ({
          ...hint,
          hintSources: hint.sources.map((source) => this.translateService.instant(source)).join(', '),
          hintState: 'HINT_STATE_' + hint.state
        }));
        this.createTranslatedValueStore(rows);
        this.rows.set(rows);
        this.total.set(list.total);
        this.unsettledChange.emit(list.unsettled);
        const id = this.selected()?.idSecurityActionHint;
        this.selected.set(rows.find((row) => row.idSecurityActionHint === id) ?? null);
        this.publishMenu();
      });
    this.destroyRef.onDestroy(() => this.activePanelService.destroyPanel(this));
  }

  ngOnInit(): void {
    this.loadRequests.next();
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
          this.loadRequests.next();
        }
      },
      ...(this.getMenuShowOptions() ?? [])
    ];
    TranslateHelper.translateMenuItems([...editMenu, ...showMenu], this.translateService);
    this.contextMenuItems.set(editMenu);
    this.activePanelService.activatePanel(this, { showMenu, editMenu });
  }

  private editMenu(): MenuItem[] {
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
      {
        label:
          (hint.state === 'READY' ? 'SECURITY_ACTION_HINT_RECORD' : 'SECURITY_ACTION_HINT_BY_HAND') +
          BaseSettings.DIALOG_MENU_SUFFIX,
        command: () => this.open(hint.idSecurityActionHint)
      },
      { label: 'SECURITY_ACTION_HINT_ASK_PEERS', disabled: this.asking(), command: () => this.askPeers(hint) },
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
          this.loadRequests.next();
        }),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe({
        next: () => this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'SECURITY_ACTION_HINT_ASKED'),
        error: () => {}
      });
  }

  /** The list is loaded again after a refusal as well, because the hint has changed then. */
  private decide(hint: SecurityActionHintRow, reason: SecurityActionHintReason | null): void {
    this.securityActionService
      .decideHint(hint, reason)
      .pipe(
        finalize(() => this.loadRequests.next()),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe({ error: () => {} });
  }

  closeDialog(processed: ProcessedActionData): void {
    this.prefill.set(null);
    this.loadRequests.next();
    if (processed.action === ProcessedAction.CREATED) {
      this.actionRecorded.emit();
      this.offerNextStep(processed.data);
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
          this.confirmationService.confirm({
            header: this.translateService.instant('SECURITY_ACTION_HINT'),
            message: this.translateService.instant('SECURITY_ACTION_HINT_CONTINUE', { name: next.name }),
            accept: () => this.open(next.idSecurityActionHint)
          });
        }
      });
  }
}
