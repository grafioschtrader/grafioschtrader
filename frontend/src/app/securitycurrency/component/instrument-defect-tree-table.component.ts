import { SecurityActionService } from '../../securityaction/service/security-action.service';
import { eventKey, SecurityActionHintRow, splitHintOf } from '../../securityaction/model/security-action-hint';
import { AppHelper } from '../../lib/helper/app.helper';
import { WatchlistService } from '../../watchlist/service/watchlist.service';
import { TimeSeriesQuotesService } from '../../historyquote/service/time.series.quotes.service';
import { AppSettings } from '../../shared/app.settings';
import { GlobalGTSessionNames } from '../../shared/global.gt.session.names';
import { Component, computed, DestroyRef, inject, OnInit, signal, viewChild } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ConfirmationService, MenuItem, TreeNode } from '@openng/optimus-ui/api';
import { catchError, combineLatest, EMPTY, forkJoin, map, Observable, Subject, switchMap, timer } from 'rxjs';
import type { Currencypair } from '../../entities/currencypair';
import type { Security } from '../../entities/security';
import { BaseSettings } from '../../lib/base.settings';
import { ConfigurableTreeTableComponent } from '../../lib/datashowbase/configurable-tree-table.component';
import { TreeTableConfigBase } from '../../lib/datashowbase/tree.table.config.base';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { AuditHelper } from '../../lib/helper/audit.helper';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { IGlobalMenuAttach, PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { HelpIds } from '../../lib/help/help.ids';
import { CurrencypairEditComponent } from '../../shared/securitycurrency/currencypair-edit.component';
import { SecurityEditComponent } from '../../shared/securitycurrency/security-edit.component';
import {
  concernsPrices,
  type DefectSuggestion,
  DefectSuggestionKind,
  type InstrumentDefect,
  type InstrumentDefectGroup,
  type InstrumentDeletionCheck,
  type TradingVenue,
  type TradingVenueList
} from '../model/instrument-defect';
import type { SecurityActionPrefill } from '../../securityaction/model/security-action.model';
import { SecurityActionCreateDialogComponent } from '../../securityaction/component/security-action-create-dialog.component';
import { SecurityActionSplitDialogComponent } from '../../securityaction/component/security-action-split-dialog.component';
import { CurrencypairService } from '../service/currencypair.service';
import { InstrumentDefectService } from '../service/instrument-defect.service';
import { SecurityService } from '../service/security.service';
import { BankruptSecurityEditComponent } from '../../bankruptsecurity/component/bankrupt-security-edit.component';
import { BankruptSecurityCallParam } from '../../bankruptsecurity/component/bankrupt.security.call.param';
import { describeResearchOffer, describeResearchProgress } from '../../securityaction/model/research-offer.text';
import {
  type DefectResearchChoice,
  DefectResearchTakeOver,
  isDefectResearchPending,
  toBankruptPreset,
  toEndSuggestion
} from '../model/defect-research';
import { ConnectorCorrectionDialogComponent } from './connector-correction-dialog.component';
import { DefectResearchComponent } from './defect-research.component';
import { ResearchStartDialogComponent } from '../../securityaction/component/research-start-dialog.component';
import { DefectSuggestionTableComponent } from './defect-suggestion-table.component';
import { TradingVenueTableComponent } from './trading-venue-table.component';

/** The entries of a record without the one of a key. */
function withoutKey<T>(record: Record<number, T>, key: number): Record<number, T> {
  const rest = { ...record };
  delete rest[key];
  return rest;
}

/** Interval at which the instruments with a waiting or running research are read again. */
const RESEARCH_POLL_MS = 5000;

/**
 * One row of the tree: an instrument on the first level, one of its defects on the second. Both levels share the
 * columns; a level leaves the columns empty that it does not use. Texts are translated when the rows are built.
 */
interface DefectRow {
  /** Unique key of the row: the instrument id, followed by the field for a defect. */
  rowKey: string;
  instrumentField: string;
  identifierCause: string | null;
  currencyOldValue: string | null;
  lastSuccessDate: string | null;
  oldUrlExtend: string | null;
  detectedTime: string | null;
  retryCount: number | null;
  privateInstrument: boolean | null;
  /** What repairs the instrument, on the instrument level only. */
  solution: string | null;
  /** State or outcome of the research of the cause, on the instrument level and for an administrator only. */
  research: string | null;
  /** Set on the instrument level when an edit removed its last defect; the row stays until the next load. */
  resolved: boolean | null;
  group: InstrumentDefectGroup;
  /** The defect of a second level row; null on the instrument level. */
  defect: InstrumentDefect | null;
}

/**
 * Tab of the watchlist root node listing the instruments the user can see whose connector was removed, is no longer
 * available, has exhausted its retries or no longer delivers prices, or whose dividend connector or product link is
 * missing.
 *
 * The user repairs an instrument in its edit dialog, opened from the context menu. A user without the right to edit
 * the instrument creates a change request for its creator instead. After a direct save the tab reads the defects of
 * that instrument again: once none remain, it marks the instrument as resolved and keeps the row until the next load.
 * A stored defect that the user may edit can also be dismissed without a repair. A security that nothing but
 * watchlists refers to can be deleted by a user who may edit it; it is then removed from the watchlists of every
 * tenant, which the user confirms separately.
 *
 * The column of the solution tells what the searches in the background have found: a security action, the end of the
 * instrument or a new connector. A security action is recorded from the context menu, the others are corrected for many
 * instruments at once in a dialog.
 *
 * When the server reports that corrections can be requested for an instrument, its defects can be expanded. The detail
 * row lists the corrections of this installation or of other GTNet instances; taking one over opens the edit dialog with
 * the suggested value. The suggestions are read once per security, for all its defects together.
 *
 * The detail row of a defective price connector also lists the venues at which data providers still quote the security.
 * Taking one over opens the edit dialog with its stock exchange and the lookup at the data providers, where the user
 * chooses the connectors as for a new security.
 *
 * An administrator can have the cause of the defects researched on the web with a language model. While a research waits
 * or runs, only its instrument is read again at an interval, so that the selection and the expanded rows stay. The result
 * stands above the corrections, and an event it proves opens the matching dialog with its values.
 *
 * The data is read when the tab opens and on refresh only, not on the events of the watchlists.
 */
@Component({
  template: `
    <div
      class="data-container-full"
      (click)="onComponentClick($event)"
      [class]="{ 'active-border': isActivated(), 'passiv-border': !isActivated() }">
      <configurable-tree-table
        [data]="defectNodes()"
        [fields]="fields"
        [fieldsRevision]="fieldsRevision()"
        dataKey="rowKey"
        [scrollable]="true"
        scrollHeight="flex"
        [frozenColumnCount]="frozenColumnCount"
        containerClass="data-container-full"
        [selection]="selectedNode()"
        (selectionChange)="selectedNode.set($event)"
        (nodeSelect)="onNodeSelect($event)"
        (nodeUnselect)="onNodeUnselect()"
        [contextMenuItems]="contextMenuItems()"
        [showContextMenu]="true"
        [contextMenuAppendTo]="'body'"
        [valueGetterFn]="valueGetter"
        [expandable]="expandable()"
        [canExpandFn]="canExpandDefect"
        [expandedRowTemplate]="suggestionTemplate"
        (rowExpand)="onRowExpand($event)">
        <h4 caption>{{ title() }}</h4>
      </configurable-tree-table>
    </div>
    <ng-template #suggestionTemplate let-row>
      @if (row.group.research?.outcome) {
        <defect-research
          [idSecuritycurrency]="row.group.idSecuritycurrency"
          [revision]="row.group.research.finishedAt + '|' + researchRevision()"
          [pending]="isDefectResearchPending(row.group)"
          (takeOver)="takeOverResearch(row.group, $event)"
          (discard)="confirmDiscardResearch(row.group)" />
      }
      @if (showsVenues(row) && row.group.idSecuritycurrency in venuesById()) {
        <trading-venue-table
          [venueList]="venuesById()[row.group.idSecuritycurrency]"
          [currency]="row.group.currency"
          (takeOver)="takeOverVenue(row.group.idSecuritycurrency, $event)" />
      }
      @if (row.group.suggestionsAvailable && row.rowKey in suggestionsByRowKey()) {
        <defect-suggestion-table
          [suggestions]="suggestionsByRowKey()[row.rowKey]"
          (takeOver)="takeOverSuggestion(row.group.idSecuritycurrency, $event)" />
      }
    </ng-template>
    @if (visibleEditSecurityDialog()) {
      <security-edit
        (closeDialog)="handleCloseEditDialog($event)"
        [securityCurrencypairCallParam]="editedSecurity()"
        [defectSuggestionPrefill]="suggestionPrefill()"
        [tradingVenuePrefill]="venuePrefill()"
        [visibleEditSecurityDialog]="visibleEditSecurityDialog()" />
    }
    @if (securityActionPrefill(); as prefill) {
      @if (splitHintOf(prefill); as hint) {
        <security-action-split [prefill]="hint" (closeDialog)="handleCloseSecurityActionDialog($event)" />
      } @else {
        <security-action-create
          [visibleDialog]="true"
          [prefill]="prefill"
          (closeDialog)="handleCloseSecurityActionDialog($event)" />
      }
    }
    @if (bankruptCallParam(); as callParam) {
      <bankrupt-security-edit
        [visibleDialog]="true"
        [callParam]="callParam"
        (closeDialog)="handleCloseBankruptDialog($event)" />
    }
    @if (researchStart(); as research) {
      <research-start-dialog
        headerKey="RESEARCH_DEFECT_CAUSE"
        [message]="research.message"
        (start)="acceptResearch(research.id, $event)"
        (closeDialog)="researchStart.set(null)" />
    }
    @if (visibleConnectorDialog()) {
      <connector-correction-dialog (closeDialog)="handleCloseConnectorDialog($event)" />
    }
    @if (visibleEditCurrencypairDialog()) {
      <currencypair-edit
        (closeDialog)="handleCloseEditDialog($event)"
        [securityCurrencypairCallParam]="editedCurrencypair()"
        [visibleEditCurrencypairDialog]="visibleEditCurrencypairDialog()" />
    }
  `,
  // The columns are wider than most windows. The table fills the tab and scrolls inside it, so that the horizontal
  // scrollbar stays in view however long the list is.
  styles: [
    `
      :host > .data-container-full {
        display: flex;
        flex-direction: column;
        container-type: inline-size;
      }
      configurable-tree-table {
        display: block;
        flex: 1;
        min-height: 0;
      }
      /* The library gives the scrolling part the full height, without what the caption takes */
      configurable-tree-table ::ng-deep .p-treetable-scrollable-wrapper {
        min-height: 0;
      }
      /* Cells do not wrap; quotations do, at the width of the tab, so they are read without scrolling sideways. The
         trading venues keep to that width as well */
      defect-research,
      trading-venue-table {
        display: block;
        white-space: normal;
        max-width: calc(100cqw - 2rem);
      }
    `
  ],
  imports: [
    ConfigurableTreeTableComponent,
    SecurityEditComponent,
    CurrencypairEditComponent,
    DefectSuggestionTableComponent,
    DefectResearchComponent,
    ResearchStartDialogComponent,
    TradingVenueTableComponent,
    BankruptSecurityEditComponent,
    ConnectorCorrectionDialogComponent,
    SecurityActionCreateDialogComponent,
    SecurityActionSplitDialogComponent
  ]
})
export class InstrumentDefectTreeTableComponent extends TreeTableConfigBase implements OnInit, IGlobalMenuAttach {
  private readonly instrumentDefectService = inject(InstrumentDefectService);
  private readonly securityService = inject(SecurityService);
  private readonly currencypairService = inject(CurrencypairService);
  private readonly securityActionService = inject(SecurityActionService);
  private readonly activePanelService = inject(ActivePanelService);
  private readonly watchlistService = inject(WatchlistService);
  private readonly timeSeriesQuotesService = inject(TimeSeriesQuotesService);
  private readonly messageToastService = inject(MessageToastService);
  private readonly confirmationService = inject(ConfirmationService);
  private readonly destroyRef = inject(DestroyRef);

  /** The tree owns the expansion of the detail rows and keeps it when its rows are replaced. */
  private readonly treeTable = viewChild.required(ConfigurableTreeTableComponent);

  readonly defectNodes = signal<TreeNode<DefectRow>[]>([]);
  readonly selectedNode = signal<TreeNode<DefectRow> | null>(null);
  readonly contextMenuItems = signal<MenuItem[]>([]);
  readonly title = signal('');
  /** Deletion check of the selected security; the delete entry is shown only while it allows the deletion */
  private readonly deletionCheck = signal<{ id: number; check: InstrumentDeletionCheck } | null>(null);

  /** Open hint to a missing security action of the selected security; only an administrator may read it */
  private readonly hint = signal<SecurityActionHintRow | null>(null);
  private readonly isAdmin = AuditHelper.hasAdminRole(this.gps);

  readonly visibleEditSecurityDialog = signal(false);
  readonly editedSecurity = signal<Security | null>(null);
  readonly visibleEditCurrencypairDialog = signal(false);
  /** Dialog correcting many securities at once. */
  readonly visibleConnectorDialog = signal(false);
  readonly editedCurrencypair = signal<Currencypair | null>(null);
  /** Correction written into the security dialog when it was opened by taking a suggestion over. */
  readonly suggestionPrefill = signal<DefectSuggestion | null>(null);
  /** Stock exchange of the trading venue with which the security dialog was opened by taking the venue over. */
  readonly venuePrefill = signal<number | null>(null);
  /** Trading venues per security: absent while not requested or after an error, null while the request runs. */
  readonly venuesById = signal<Record<number, TradingVenueList | null>>({});
  /** A security action of another GTNet instance being adopted; the create dialog is shown while it is set. */
  readonly securityActionPrefill = signal<SecurityActionPrefill | null>(null);
  protected readonly splitHintOf = splitHintOf;
  protected readonly isDefectResearchPending = isDefectResearchPending;
  /** Dialog for an instrument without price data, filled from a researched event; shown while it is set. */
  readonly bankruptCallParam = signal<BankruptSecurityCallParam | null>(null);
  /** A research whose start the administrator is asked to confirm; the dialog is shown while it is set. */
  readonly researchStart = signal<{ id: number; message: string } | null>(null);
  /** Counts the saves after which the results of the researches are read again. */
  readonly researchRevision = signal(0);

  /** Whether the defects of at least one instrument can be expanded. */
  readonly expandable = computed(() =>
    this.defectNodes().some((node) =>
      node.children?.some((child) => child.data != null && this.canExpandDefect(child.data))
    )
  );
  /**
   * Suggestions per security: absent while not requested or after an error, null while the request runs. One request
   * serves all defects of the security, so expanding a second defect sends no second one.
   */
  private readonly suggestionsById = signal<Record<number, DefectSuggestion[] | null>>({});
  /** Suggestions per defect row, for the expanded detail rows; null while they are loaded. */
  readonly suggestionsByRowKey = computed<Record<string, DefectSuggestion[] | null>>(() => {
    const byId = this.suggestionsById();
    const result: Record<string, DefectSuggestion[] | null> = {};
    for (const node of this.defectNodes()) {
      for (const child of node.children ?? []) {
        const row = child.data;
        const defect = row?.defect;
        if (row && defect && row.group.idSecuritycurrency in byId) {
          const suggestions = byId[row.group.idSecuritycurrency];
          // A security action or an earlier end concerns the security as a whole and appears with each of its defects
          result[row.rowKey] = suggestions
            ? suggestions.filter((s) => s.field === defect.field || s.field == null)
            : null;
        }
      }
    }
    return result;
  });

  /** A defect row can be expanded when corrections can be requested or a research has a result. */
  readonly canExpandDefect = (row: DefectRow): boolean =>
    row.defect != null && (this.hasDetails(row.group) || this.showsVenues(row));

  /** Translated entries of the context menu, prepared once so that the first right click already shows them. */
  private menuTemplate: MenuItem[] = [];
  /** Translated entry of the view menu that opens the dialog for the visible and the fixed columns. */
  private showMenu: MenuItem[] = [];

  protected override frozenColumnsSelectable = true;
  override readonly maxFrozenColumnCount = 4;
  /** A newer load supersedes the one still running. */
  private readonly loadRequests = new Subject<void>();
  /** Asks to read the instruments with a waiting or running research again after the interval. */
  private readonly pollRequests = new Subject<void>();

  constructor() {
    super();
    // The first column carries the toggler of the tree and cannot be hidden
    this.addColumnFeqH(DataType.String, 'instrumentField', true, false, { width: 280 });
    this.addColumnFeqH(DataType.String, 'identifierCause', true, true, { width: 150 });
    this.addColumnFeqH(DataType.String, 'solution', true, true, { width: 320 });
    this.addColumnFeqH(DataType.String, 'currencyOldValue', true, true, { width: 180 });
    this.addColumnFeqH(DataType.DateString, 'lastSuccessDate', true, true, { width: 80 });
    if (this.isAdmin) {
      this.addColumnFeqH(DataType.String, 'research', true, true, { width: 200 });
    }
    this.addColumnFeqH(DataType.DateTimeString, 'detectedTime', true, true, { width: 120 });
    this.addColumnFeqH(DataType.NumericInteger, 'retryCount', true, true, { width: 70 });
    this.addColumnFeqH(DataType.Boolean, 'privateInstrument', true, true, { templateName: 'check', width: 60 });
    this.addColumnFeqH(DataType.Boolean, 'resolved', true, true, { templateName: 'check', width: 60 });
    this.addColumnFeqH(DataType.String, 'oldUrlExtend', true, true, { width: 260 });
    this.prepareTreeTableAndTranslate();
    this.readTableDefinition(AppSettings.INSTRUMENT_DEFECT_TREETABLE_SETTINGS_STORE);

    this.loadRequests
      .pipe(
        switchMap(() => this.instrumentDefectService.getVisibleDefects()),
        switchMap((list) => this.buildNodes(list.groups)),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe((nodes) => {
        this.selectedNode.set(null);
        this.suggestionsById.set({});
        this.venuesById.set({});
        this.defectNodes.set(nodes);
        this.loadExpandedDetails(nodes);
        this.publishMenu();
        this.pollRequests.next();
      });
    this.pollRequests
      .pipe(
        switchMap(() => (this.pendingIds().length > 0 ? timer(RESEARCH_POLL_MS) : EMPTY)),
        switchMap(() => this.readPending()),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe((nodes) => {
        nodes.forEach((node) => this.refreshGroupNode(node));
        this.pollRequests.next();
      });
    this.translateService
      .get('INSTRUMENT_DEFECTS')
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((text: string) => this.title.set(text));
    this.destroyRef.onDestroy(() => this.activePanelService.destroyPanel(this));
  }

  ngOnInit(): void {
    TranslateHelper.translateMenuItems$(
      [
        {
          label: 'EDIT_RECORD|INSTRUMENT' + BaseSettings.DIALOG_MENU_SUFFIX,
          id: 'edit',
          command: () => this.openEditDialog()
        },
        {
          label: 'SECURITY_ACTION_HINT_SHOW' + BaseSettings.DIALOG_MENU_SUFFIX,
          id: 'hint',
          command: () => this.openHint()
        },
        {
          label: 'RESEARCH_DEFECT_CAUSE' + BaseSettings.DIALOG_MENU_SUFFIX,
          id: 'research',
          command: () => this.confirmResearch()
        },
        { label: 'DISMISS_DEFECT', id: 'dismiss', command: () => this.dismissSelectedDefect() },
        {
          label: 'DELETE_RECORD|INSTRUMENT' + BaseSettings.DIALOG_MENU_SUFFIX,
          id: 'deleteInstrument',
          command: () => this.deleteSelectedInstrument()
        },
        { separator: true },
        { label: 'LINE_CHART', id: 'lineChart', command: () => this.showEod(AppSettings.TIME_SERIE_QUOTES) },
        {
          label: 'HISTORY_QUOTES_TABLE',
          id: 'historyquoteTable',
          command: () => this.showEod(AppSettings.HISTORYQUOTE_P_KEY)
        },
        { separator: true },
        { label: 'STOCKEXCHANGE_LINK', id: 'stockexchangeLink', command: () => this.openLink('stockexchangeLink') },
        { label: 'PRODUCT_LINK', id: 'productLink', command: () => this.openLink('productLink') },
        { label: '_INTRADAY_URL', id: 'intradayUrl', command: () => this.openLink('intradayUrl') },
        { label: '_HISTORICAL_URL', id: 'historicalUrl', command: () => this.openLink('historicalUrl') },
        { separator: true },
        {
          label: 'CORRECT_CONNECTORS' + BaseSettings.DIALOG_MENU_SUFFIX,
          command: () => this.visibleConnectorDialog.set(true)
        },
        { label: 'REFRESH', command: () => this.loadData() }
      ],
      this.translateService
    )
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((menuItems) => {
        this.menuTemplate = menuItems;
        this.publishMenu();
      });
    TranslateHelper.translateMenuItems$(this.getColumnsShow(), this.translateService)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((menuItems) => {
        this.showMenu = menuItems;
        this.publishMenu();
      });
    this.loadData();
  }

  loadData(): void {
    this.loadRequests.next();
  }

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  onComponentClick(event: PanelClickEvent): void {
    this.publishMenu();
  }

  onNodeSelect(event: { node: TreeNode<DefectRow> }): void {
    this.selectedNode.set(event.node);
    this.publishMenu();
    this.readDeletionCheck(event.node.data?.group);
    this.readHint(event.node.data?.group);
  }

  onNodeUnselect(): void {
    this.selectedNode.set(null);
    this.publishMenu();
  }

  /**
   * Looks for an open hint to a missing security action of the selected security, which often explains its defects.
   *
   * @param group - The instrument of the selected row
   * @private
   */
  private readHint(group: InstrumentDefectGroup | undefined): void {
    if (!this.isAdmin || group?.dtype !== 'S' || group.idTenantPrivate != null) {
      return;
    }
    const id = group.idSecuritycurrency;
    this.securityActionService
      .getHints([], id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(({ hints: [hint] }) => {
        this.hint.set(hint ?? null);
        this.publishMenu();
      });
  }

  /** Opens the hint of the selected security in the dialog that records the missing action. */
  private openHint(): void {
    const hint = this.hint();
    if (hint) {
      this.securityActionService
        .getHintPrefill(hint.idSecurityActionHint)
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((prefill) => this.securityActionPrefill.set(prefill));
    }
  }

  /**
   * Asks the server whether the selected security can be deleted and publishes the menu again with the answer. A
   * currency pair is never deleted here.
   *
   * @param group - The instrument of the selected row
   * @private
   */
  private readDeletionCheck(group: InstrumentDefectGroup | undefined): void {
    if (!group || group.dtype !== 'S') {
      return;
    }
    const id = group.idSecuritycurrency;
    if (this.deletionCheck()?.id === id) {
      return;
    }
    this.instrumentDefectService
      .getDeletionCheck(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((check) => {
        this.deletionCheck.set({ id, check });
        this.publishMenu();
      });
  }

  /**
   * Deletes the selected security after confirmation. When watchlists contain it, a second confirmation names how many
   * and how many of them belong to other tenants, because the deletion removes it from all of them.
   *
   * @private
   */
  private deleteSelectedInstrument(): void {
    const group = this.selectedNode()?.data?.group;
    const deletion = this.deletionCheck();
    if (!group || deletion?.id !== group.idSecuritycurrency || !deletion.check.deletable) {
      return;
    }
    const check = deletion.check;
    AppHelper.confirmationDialog(
      this.translateService,
      this.confirmationService,
      'MSG_CONFIRM_DELETE_RECORD|INSTRUMENT',
      () => {
        if (check.watchlistCount === 0) {
          this.deleteInstrument(group.idSecuritycurrency);
          return;
        }
        combineLatest([
          this.translateService.get('INSTRUMENT_DELETE_FROM_WATCHLISTS', {
            count: check.watchlistCount,
            otherCount: check.otherTenantWatchlistCount
          }),
          this.translateService.get('MSG_GENERAL_HEADER')
        ])
          .pipe(takeUntilDestroyed(this.destroyRef))
          .subscribe(([message, header]) =>
            // Shown after the first dialog has closed, so that both do not compete for the one confirmation outlet
            setTimeout(() =>
              this.confirmationService.confirm({
                message,
                header,
                accept: () => this.deleteInstrument(group.idSecuritycurrency)
              })
            )
          );
      }
    );
  }

  /**
   * Deletes the security on the server and removes its row from the tree.
   *
   * @param id - The security to delete
   * @private
   */
  private deleteInstrument(id: number): void {
    this.instrumentDefectService
      .deleteInstrument(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => {
        this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'MSG_DELETE_RECORD', {
          i18nRecord: 'INSTRUMENT'
        });
        this.defectNodes.update((nodes) => nodes.filter((node) => node.data?.group.idSecuritycurrency !== id));
        this.deletionCheck.set(null);
        this.selectedNode.set(null);
        this.publishMenu();
      });
  }

  /** Reads the suggestions of the security on the first expansion of one of its defects. */
  onRowExpand(row: DefectRow): void {
    const id = row.group.idSecuritycurrency;
    if (this.showsVenues(row) && !(id in this.venuesById())) {
      this.loadVenues(id);
    }
    if (!row.defect || !row.group.suggestionsAvailable || id in this.suggestionsById()) {
      return;
    }
    this.suggestionsById.update((byId) => ({ ...byId, [id]: null }));
    this.instrumentDefectService
      .getSuggestions(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (suggestions) => this.suggestionsById.update((byId) => ({ ...byId, [id]: suggestions })),
        error: () => this.suggestionsById.update((byId) => withoutKey(byId, id))
      });
  }

  /**
   * Reads the details of the rows that are still expanded after their suggestions and trading venues were dropped. The
   * tree reports only the expansion by the user, so without this an open detail row would stay without its tables.
   *
   * @param nodes - The replaced instruments
   * @private
   */
  private loadExpandedDetails(nodes: TreeNode<DefectRow>[]): void {
    const treeTable = this.treeTable();
    nodes
      .flatMap((node) => node.children ?? [])
      .forEach(({ data }) => {
        if (data && treeTable.isRowExpanded(data)) {
          this.onRowExpand(data);
        }
      });
  }

  /** Asks at which venues the security is still quoted, once for all its defects. */
  private loadVenues(id: number): void {
    this.venuesById.update((byId) => ({ ...byId, [id]: null }));
    this.instrumentDefectService
      .getTradingVenues(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (venues) => this.venuesById.update((byId) => ({ ...byId, [id]: venues })),
        error: () => this.venuesById.update((byId) => withoutKey(byId, id))
      });
  }

  /**
   * Opens the security with the stock exchange of a venue; the dialog starts the lookup at the data providers there, in
   * which the user chooses the connectors.
   */
  takeOverVenue(id: number, venue: TradingVenue): void {
    this.securityService
      .getSecurityByIdSecuritycurrency(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((security) => {
        this.venuePrefill.set(venue.idStockexchange);
        this.editedSecurity.set(security);
        this.visibleEditSecurityDialog.set(true);
      });
  }

  /**
   * Loads the security afresh and opens the dialog for the suggested correction: the create dialog of security actions
   * for a security action, otherwise the edit dialog of the security with the suggested value.
   *
   * @param id - The security
   * @param suggestion - The correction, null to edit the security without a changed value
   */
  takeOverSuggestion(id: number, suggestion: DefectSuggestion | null): void {
    this.securityService
      .getSecurityByIdSecuritycurrency(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((security) => {
        if (suggestion?.kind === DefectSuggestionKind.SECURITY_ACTION) {
          this.securityActionPrefill.set({ securityOld: security, suggestion });
        } else {
          this.suggestionPrefill.set(suggestion);
          this.editedSecurity.set(security);
          this.visibleEditSecurityDialog.set(true);
        }
      });
  }

  /**
   * After an adopted security action was saved, the defects of its old security are read again: an ISIN change ends
   * an old security that nobody holds on the action date, which resolves its defects. The suggestions are asked anew,
   * so that the adopted action is no longer offered.
   */
  handleCloseSecurityActionDialog(processedActionData: ProcessedActionData): void {
    const id = this.securityActionPrefill()?.securityOld.idSecuritycurrency;
    this.securityActionPrefill.set(null);
    if (processedActionData.action === ProcessedAction.NO_CHANGE || id == null) {
      return;
    }
    this.reloadGroup(id);
  }

  // ---- research of the cause

  /** Whether the detail row of a defect lists the trading venues. */
  showsVenues(row: DefectRow): boolean {
    return row.group.venuesAvailable && row.defect != null && concernsPrices(row.defect);
  }

  private hasDetails(group: InstrumentDefectGroup): boolean {
    return group.suggestionsAvailable || group.research?.outcome != null;
  }

  /** The instruments whose research waits or runs. */
  private pendingIds(): number[] {
    return this.defectNodes()
      .map((node) => node.data?.group)
      .filter((group) => group != null && isDefectResearchPending(group))
      .map((group) => group!.idSecuritycurrency);
  }

  /** Reads these instruments again. After an error the interval ends; the user can refresh the list. */
  private readPending(): Observable<TreeNode<DefectRow>[]> {
    const ids = this.pendingIds();
    return ids.length === 0
      ? EMPTY
      : forkJoin(ids.map((id) => this.instrumentDefectService.getDefectGroup(id))).pipe(
          switchMap((groups) => this.buildNodes(groups)),
          catchError(() => EMPTY)
        );
  }

  /**
   * Replaces the rows of an instrument that was read again on its own. The selection and the expanded rows stay; a
   * finished research may have opened a hint to a security action, which is then read for the selected instrument.
   * Nothing happens while the instrument is unchanged, so that an open menu is not replaced at every interval.
   *
   * @param node - The new rows of the instrument
   * @private
   */
  private refreshGroupNode(node: TreeNode<DefectRow>): void {
    const id = node.data?.group.idSecuritycurrency;
    const before = this.defectNodes().find((old) => old.data?.group.idSecuritycurrency === id)?.data?.group;
    if (JSON.stringify(before) === JSON.stringify(node.data?.group)) {
      return;
    }
    this.defectNodes.update((nodes) =>
      nodes.map((old) => (old.data?.group.idSecuritycurrency === id ? { ...node, expanded: old.expanded } : old))
    );
    const selected = this.selectedNode()?.data;
    if (selected?.group.idSecuritycurrency !== id) {
      return;
    }
    const rows = [node, ...(node.children ?? [])];
    this.selectedNode.set(rows.find((row) => row.data?.rowKey === selected?.rowKey) ?? null);
    if (this.isActivated()) {
      this.publishMenu();
    } else {
      this.contextMenuItems.set(this.createMenuItems());
    }
    if (!isDefectResearchPending(node.data?.group)) {
      this.readHint(node.data?.group);
    }
  }

  /**
   * Tells what the research costs and passes on and starts it on confirmation, or without asking once the administrator
   * has chosen so in this browser. Why none is possible is always told.
   */
  private confirmResearch(): void {
    const group = this.selectedNode()?.data?.group;
    if (!group?.researchable || isDefectResearchPending(group)) {
      return;
    }
    this.instrumentDefectService
      .getResearchOffer()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((offer) => {
        const id = group.idSecuritycurrency;
        if (!offer.possible) {
          this.confirmationService.confirm({
            header: this.translateService.instant('RESEARCH_DEFECT_CAUSE'),
            message: this.translateService.instant(offer.reasonKey ?? 'gt.defect.research.refused'),
            acceptLabel: this.translateService.instant('OK'),
            rejectVisible: false
          });
        } else if (this.usersettingsService.readSingleValue(GlobalGTSessionNames.DEFECT_RESEARCH_NO_CONFIRM) === true) {
          this.startResearch(id);
        } else {
          const message = describeResearchOffer(
            this.translateService,
            offer,
            group.name,
            'DEFECT_RESEARCH_COST',
            'DEFECT_RESEARCH_CHECK'
          );
          this.researchStart.set({ id, message });
        }
      });
  }

  /**
   * Starts the confirmed research.
   *
   * @param id - The security
   * @param doNotShowAgain - Whether further researches start without asking in this browser
   */
  acceptResearch(id: number, doNotShowAgain: boolean): void {
    this.researchStart.set(null);
    if (doNotShowAgain) {
      this.usersettingsService.saveSingleValue(GlobalGTSessionNames.DEFECT_RESEARCH_NO_CONFIRM, true);
    }
    this.startResearch(id);
  }

  private startResearch(id: number): void {
    this.instrumentDefectService
      .startResearch(id)
      .pipe(
        switchMap(() => this.instrumentDefectService.getDefectGroup(id)),
        switchMap((group) => this.buildNodes([group])),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe(([node]) => {
        this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'DEFECT_RESEARCH_STARTED');
        this.refreshGroupNode(node);
        this.pollRequests.next();
      });
  }

  /** Opens the dialog in which a researched event is taken over; saving there is up to the user. */
  takeOverResearch(group: InstrumentDefectGroup, choice: DefectResearchChoice): void {
    const id = group.idSecuritycurrency;
    switch (choice.takeOver.kind) {
      case DefectResearchTakeOver.ACTIVE_TO_DATE:
        this.takeOverSuggestion(id, toEndSuggestion(choice.takeOver));
        break;
      case DefectResearchTakeOver.EDIT:
        this.takeOverSuggestion(id, null);
        break;
      case DefectResearchTakeOver.NO_PRICE_DATA: {
        const eventText = this.translateService.instant('DEFECT_RESEARCH_EVENT_' + choice.event.event);
        const preset = toBankruptPreset(id, choice, eventText);
        this.gps
          .getEntityFormDefinition(AppSettings.BANKRUPT_SECURITY)
          .pipe(takeUntilDestroyed(this.destroyRef))
          .subscribe((formDefinition) =>
            this.bankruptCallParam.set(new BankruptSecurityCallParam(formDefinition, null, group.name, preset))
          );
      }
    }
  }

  /** Reads the defects again when corrections were saved or searched. */
  handleCloseConnectorDialog(changed: boolean): void {
    this.visibleConnectorDialog.set(false);
    if (changed) {
      this.loadData();
    }
  }

  /** An instrument that is marked as one without price data has no defects any more. */
  handleCloseBankruptDialog(processedActionData: ProcessedActionData): void {
    const id = this.bankruptCallParam()?.preset?.idSecuritycurrency;
    this.bankruptCallParam.set(null);
    if (processedActionData.action !== ProcessedAction.NO_CHANGE && id != null) {
      this.reloadGroup(id);
    }
  }

  confirmDiscardResearch(group: InstrumentDefectGroup): void {
    AppHelper.confirmationDialog(
      this.translateService,
      this.confirmationService,
      'DEFECT_RESEARCH_DISCARD_CONFIRM',
      () =>
        this.instrumentDefectService
          .discardResearch(group.idSecuritycurrency)
          .pipe(takeUntilDestroyed(this.destroyRef))
          .subscribe(() => this.reloadGroup(group.idSecuritycurrency))
    );
  }

  hideContextMenu(): void {}

  callMeDeactivate(): void {}

  getHelpContextId(): string {
    return HelpIds.HELP_WATCHLIST_INSTRUMENT_DEFECTS;
  }

  /**
   * After a save the defects of the instrument are read again, unless the save only created a change request for
   * the creator of the instrument: that changes nothing yet.
   */
  handleCloseEditDialog(processedActionData: ProcessedActionData): void {
    const entity: Security | Currencypair | null = this.editedSecurity() ?? this.editedCurrencypair();
    this.visibleEditSecurityDialog.set(false);
    this.visibleEditCurrencypairDialog.set(false);
    this.editedSecurity.set(null);
    this.editedCurrencypair.set(null);
    this.suggestionPrefill.set(null);
    this.venuePrefill.set(null);
    const id = entity?.idSecuritycurrency;
    if (processedActionData.action !== ProcessedAction.UPDATED || entity == null || id == null) {
      return;
    }
    if (!AuditHelper.hasRightsForEditingOrDeleteAuditable(this.gps, entity)) {
      this.messageToastService.showMessageI18n(InfoLevelType.INFO, 'PROPOSAL_SENT_TO_CREATOR');
      return;
    }
    this.reloadGroup(id);
  }

  /**
   * Reads the defects of one instrument again and drops its suggestions and trading venues. An expanded defect asks for
   * them at once, a closed one on its next expansion.
   */
  private reloadGroup(id: number): void {
    this.instrumentDefectService
      .getDefectGroup(id)
      .pipe(
        switchMap((group) => this.buildNodes([group])),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe((nodes) => {
        this.forgetSuggestions(id);
        this.researchRevision.update((revision) => revision + 1);
        this.replaceGroupNode(id, nodes[0]);
        this.loadExpandedDetails(nodes);
        this.pollRequests.next();
      });
  }

  /** Drops suggestions and trading venues of a security, so that they are requested again. */
  private forgetSuggestions(id: number): void {
    this.suggestionsById.update((byId) => withoutKey(byId, id));
    this.venuesById.update((byId) => withoutKey(byId, id));
  }

  /** Loads the instrument afresh, so that the dialog edits its current state, and opens the matching dialog. */
  private openEditDialog(): void {
    const group = this.selectedNode()?.data?.group;
    if (!group) {
      return;
    }
    if (group.dtype === 'S') {
      this.takeOverSuggestion(group.idSecuritycurrency, null);
    } else {
      this.currencypairService
        .getCurrencypairByIdSecuritycurrency(group.idSecuritycurrency)
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((currencypair) => {
          this.editedCurrencypair.set(currencypair);
          this.visibleEditCurrencypairDialog.set(true);
        });
    }
  }

  /** Removes the selected stored defect; an instrument without any remaining defect row leaves the tree. */
  private dismissSelectedDefect(): void {
    const row = this.selectedNode()?.data;
    const defect = row?.defect;
    if (!row || !defect?.dismissible) {
      return;
    }
    const id = row.group.idSecuritycurrency;
    this.instrumentDefectService
      .dismiss(id, defect.field)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe(() => {
        this.defectNodes.update((nodes) =>
          nodes
            .map((node) =>
              node.data?.group.idSecuritycurrency === id
                ? { ...node, children: (node.children ?? []).filter((child) => child.data?.rowKey !== row.rowKey) }
                : node
            )
            .filter((node) => (node.children ?? []).length > 0 || node.data?.resolved)
        );
        this.selectedNode.set(null);
        this.publishMenu();
      });
  }

  private replaceGroupNode(id: number, groupNode: TreeNode<DefectRow>): void {
    this.defectNodes.update((nodes) =>
      nodes.map((node) => (node.data?.group.idSecuritycurrency === id ? groupNode : node))
    );
    this.selectedNode.set(null);
    this.publishMenu();
  }

  /**
   * Shows the end-of-day prices of the selected instrument in the lower display area, as the watchlist does.
   *
   * @param routeKey the line chart or the table of the end-of-day prices
   */
  private showEod(routeKey: string): void {
    const group = this.selectedNode()?.data?.group;
    if (group) {
      this.timeSeriesQuotesService.showEodOfInstrument(
        routeKey,
        group.idSecuritycurrency,
        group.dtype === 'S' ? group.currency : null
      );
    }
  }

  /**
   * Opens a hyperlink of the selected instrument, a data provider link created on request ("lazy") as in the watchlist.
   *
   * @param linkField the link of the instrument group
   */
  private openLink(linkField: 'stockexchangeLink' | 'productLink' | 'intradayUrl' | 'historicalUrl'): void {
    const group = this.selectedNode()?.data?.group;
    const url = group?.[linkField];
    if (!group || !url) return;
    if (linkField === 'intradayUrl' || linkField === 'historicalUrl') {
      const isIntra = linkField === 'intradayUrl';
      if (url === 'lazy') {
        this.watchlistService
          .getDataProviderLinkForUser(group.idSecuritycurrency, isIntra, group.dtype === 'S')
          .subscribe((link) => AppHelper.toExternalWebpage(link, isIntra ? 'intra' : 'historical'));
      } else {
        AppHelper.toExternalWebpage(url, isIntra ? 'intra' : 'historical');
      }
    } else {
      AppHelper.toExternalWebpage(url, linkField === 'productLink' ? 'product' : 'exchange');
    }
  }

  private publishMenu(): void {
    const menuItems = this.createMenuItems();
    this.contextMenuItems.set(menuItems);
    this.activePanelService.activatePanel(this, { showMenu: this.showMenu, editMenu: menuItems });
  }

  /**
   * The entry that starts a research. Only an administrator sees it. When the cause cannot be researched, the disabled
   * entry names the reason itself, because a disabled entry shows no tooltip.
   *
   * @param item - The translated entry
   * @param group - The selected instrument, undefined without a selection
   * @private
   */
  private createResearchItem(item: MenuItem, group: InstrumentDefectGroup | undefined): MenuItem {
    const block = group?.researchBlock;
    return {
      ...item,
      visible: this.isAdmin,
      disabled: !group?.researchable || isDefectResearchPending(group),
      label: block
        ? `${TranslateHelper.cutOffDialogDots(item.label!)} (${this.translateService.instant('DEFECT_RESEARCH_BLOCK_' + block)})`
        : item.label
    };
  }

  /** Shows the edit entry only with a selected row and the dismiss entry only on a dismissible defect. */
  private createMenuItems(): MenuItem[] {
    const row = this.selectedNode()?.data;
    return this.menuTemplate.map((item) => {
      switch (item.id) {
        case 'edit':
          return { ...item, disabled: !row };
        case 'hint':
          return { ...item, visible: !!row && this.hint()?.idSecuritycurrency === row.group.idSecuritycurrency };
        case 'research':
          return this.createResearchItem(item, row?.group);
        case 'dismiss':
          return { ...item, visible: !!row?.defect?.dismissible };
        case 'deleteInstrument': {
          const deletion = this.deletionCheck();
          return {
            ...item,
            visible: !!row && deletion?.id === row.group.idSecuritycurrency && deletion.check.deletable
          };
        }
        case 'lineChart':
        case 'historyquoteTable':
          return { ...item, disabled: !row };
        case 'stockexchangeLink':
        case 'productLink':
        case 'intradayUrl':
        case 'historicalUrl':
          return { ...item, disabled: !row?.group[item.id] };
        default:
          return item;
      }
    });
  }

  /** What repairs the instrument, in words. */
  private describeSolution({ solution }: InstrumentDefectGroup): string | null {
    if (!solution) {
      return null;
    }
    const { kind, event, date, mic } = solution;
    const key = kind === 'HINT' && !(event && date) ? 'HINT_UNKNOWN' : kind;
    return this.translateService.instant('DEFECT_SOLUTION_' + key, {
      event: event && this.translateService.instant(eventKey(event)),
      date: date && AppHelper.getDateByFormat(this.gps, date),
      mic
    });
  }

  /** Outcome of the stored result and the state of a research that waits, runs or failed. */
  private describeResearch({ research }: InstrumentDefectGroup): string | null {
    const outcomeKey = research?.outcome && 'DEFECT_RESEARCH_OUTCOME_' + research.outcome;
    return describeResearchProgress(this.translateService, outcomeKey, research) || null;
  }

  /**
   * Builds the two levels of the tree. The field and cause keys are translated first, so that the rows hold the
   * texts they show and sort by.
   */
  private buildNodes(groups: InstrumentDefectGroup[]): Observable<TreeNode<DefectRow>[]> {
    const keys = new Set<string>(['INSTRUMENT']);
    groups.forEach((group) =>
      group.defects.forEach((defect) => {
        keys.add(defect.field.toUpperCase());
        keys.add(defect.cause);
      })
    );
    return this.translateService
      .get([...keys])
      .pipe(map((texts: Record<string, string>) => groups.map((group) => this.createGroupNode(group, texts))));
  }

  private createGroupNode(group: InstrumentDefectGroup, texts: Record<string, string>): TreeNode<DefectRow> {
    const groupRow: DefectRow = {
      rowKey: String(group.idSecuritycurrency),
      instrumentField: group.name,
      identifierCause: group.isin ?? group.name,
      currencyOldValue: group.currency,
      lastSuccessDate: null,
      oldUrlExtend: null,
      detectedTime: null,
      retryCount: null,
      privateInstrument: group.idTenantPrivate != null,
      solution: this.describeSolution(group),
      research: this.describeResearch(group),
      resolved: group.defects.length === 0,
      group,
      defect: null
    };
    const children: TreeNode<DefectRow>[] = group.defects.map((defect) => ({
      data: {
        rowKey: `${group.idSecuritycurrency}_${defect.field}`,
        instrumentField: texts[defect.field.toUpperCase()] ?? defect.field,
        identifierCause: texts[defect.cause] ?? defect.cause,
        currencyOldValue: defect.oldValue,
        lastSuccessDate: defect.lastSuccessDate,
        oldUrlExtend: defect.oldUrlExtend,
        detectedTime: defect.detectedTime,
        retryCount: defect.retryCount,
        privateInstrument: null,
        solution: null,
        research: null,
        resolved: null,
        group,
        defect
      },
      leaf: true
    }));
    return { data: groupRow, children, expanded: true, leaf: children.length === 0 };
  }
}
