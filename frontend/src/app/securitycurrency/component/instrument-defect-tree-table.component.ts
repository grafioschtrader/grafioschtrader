import { SecurityActionService } from '../../securityaction/service/security-action.service';
import { SecurityActionHintRow, splitHintOf } from '../../securityaction/model/security-action-hint';
import { AppHelper } from '../../lib/helper/app.helper';
import { WatchlistService } from '../../watchlist/service/watchlist.service';
import { TimeSeriesQuotesService } from '../../historyquote/service/time.series.quotes.service';
import { AppSettings } from '../../shared/app.settings';
import { Component, computed, DestroyRef, inject, OnInit, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ConfirmationService, MenuItem, TreeNode } from '@openng/optimus-ui/api';
import { combineLatest, Observable, Subject, switchMap } from 'rxjs';
import { map } from 'rxjs/operators';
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
  type DefectSuggestion,
  DefectSuggestionKind,
  type InstrumentDefect,
  type InstrumentDefectGroup,
  type InstrumentDeletionCheck
} from '../model/instrument-defect';
import type { SecurityActionPrefill } from '../../securityaction/model/security-action.model';
import { SecurityActionCreateDialogComponent } from '../../securityaction/component/security-action-create-dialog.component';
import { SecurityActionSplitDialogComponent } from '../../securityaction/component/security-action-split-dialog.component';
import { CurrencypairService } from '../service/currencypair.service';
import { InstrumentDefectService } from '../service/instrument-defect.service';
import { SecurityService } from '../service/security.service';
import { DefectSuggestionTableComponent } from './defect-suggestion-table.component';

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
  /** Set on the instrument level when an edit removed its last defect; the row stays until the next load. */
  resolved: boolean | null;
  group: InstrumentDefectGroup;
  /** The defect of a second level row; null on the instrument level. */
  defect: InstrumentDefect | null;
}

/**
 * Tab of the watchlist root node listing the instruments the user can see whose connector was removed, is no longer
 * available or has exhausted its retries, or whose dividend connector or product link is missing.
 *
 * The user repairs an instrument in its edit dialog, opened from the context menu. A user without the right to edit
 * the instrument creates a change request for its creator instead. After a direct save the tab reads the defects of
 * that instrument again: once none remain, it marks the instrument as resolved and keeps the row until the next load.
 * A stored defect that the user may edit can also be dismissed without a repair. A security that nothing but
 * watchlists refers to can be deleted by a user who may edit it; it is then removed from the watchlists of every
 * tenant, which the user confirms separately.
 *
 * When other GTNet instances offer security metadata, a defect of a public security with currency and with ISIN or
 * ticker can be expanded. Its detail row lists the corrections those instances use; taking one over opens the edit
 * dialog with the suggested value. The suggestions are read once per security, for all its defects together.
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
        [selection]="selectedNode()"
        (selectionChange)="selectedNode.set($event)"
        (nodeSelect)="onNodeSelect($event)"
        (nodeUnselect)="onNodeUnselect()"
        [contextMenuItems]="contextMenuItems()"
        [showContextMenu]="true"
        [contextMenuAppendTo]="'body'"
        [valueGetterFn]="valueGetter"
        [expandable]="suggestionsAvailable()"
        [canExpandFn]="canExpandDefect"
        [expandedRowTemplate]="suggestionTemplate"
        (rowExpand)="onRowExpand($event)">
        <h4 caption>{{ title() }}</h4>
      </configurable-tree-table>
    </div>
    <ng-template #suggestionTemplate let-row>
      <defect-suggestion-table
        [suggestions]="suggestionsByRowKey()[row.rowKey] ?? null"
        (takeOver)="takeOverSuggestion(row, $event)" />
    </ng-template>
    @if (visibleEditSecurityDialog()) {
      <security-edit
        (closeDialog)="handleCloseEditDialog($event)"
        [securityCurrencypairCallParam]="editedSecurity()"
        [defectSuggestionPrefill]="suggestionPrefill()"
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
    @if (visibleEditCurrencypairDialog()) {
      <currencypair-edit
        (closeDialog)="handleCloseEditDialog($event)"
        [securityCurrencypairCallParam]="editedCurrencypair()"
        [visibleEditCurrencypairDialog]="visibleEditCurrencypairDialog()" />
    }
  `,
  imports: [
    ConfigurableTreeTableComponent,
    SecurityEditComponent,
    CurrencypairEditComponent,
    DefectSuggestionTableComponent,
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
  readonly editedCurrencypair = signal<Currencypair | null>(null);
  /** GTNet correction written into the security dialog when it was opened by taking a suggestion over. */
  readonly suggestionPrefill = signal<DefectSuggestion | null>(null);
  /** A security action of another GTNet instance being adopted; the create dialog is shown while it is set. */
  readonly securityActionPrefill = signal<SecurityActionPrefill | null>(null);
  protected readonly splitHintOf = splitHintOf;

  /** Whether other GTNet instances can be asked for corrections, as the last load reported. */
  readonly suggestionsAvailable = signal(false);
  /**
   * GTNet suggestions per security: absent while not requested, null while the request runs. One request serves all
   * defects of the security, so expanding a second defect asks GTNet no second time.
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

  /** A defect row can be expanded when GTNet may be asked about its instrument. */
  readonly canExpandDefect = (row: DefectRow): boolean => {
    const group = row.group;
    return (
      row.defect != null &&
      group.dtype === 'S' &&
      group.idTenantPrivate == null &&
      !!group.currency &&
      !!(group.isin || group.tickerSymbol)
    );
  };

  /** Translated entries of the context menu, prepared once so that the first right click already shows them. */
  private menuTemplate: MenuItem[] = [];
  /** A newer load supersedes the one still running. */
  private readonly loadRequests = new Subject<void>();

  constructor() {
    super();
    this.addColumnFeqH(DataType.String, 'instrumentField', true, false, { width: 280 });
    this.addColumnFeqH(DataType.String, 'identifierCause', true, false, { width: 200 });
    this.addColumnFeqH(DataType.String, 'currencyOldValue', true, false, { width: 180 });
    this.addColumnFeqH(DataType.DateString, 'lastSuccessDate', true, false, { width: 110 });
    this.addColumnFeqH(DataType.String, 'oldUrlExtend', true, false, { width: 260 });
    this.addColumnFeqH(DataType.DateTimeString, 'detectedTime', true, false, { width: 120 });
    this.addColumnFeqH(DataType.NumericInteger, 'retryCount', true, false, { width: 70 });
    this.addColumnFeqH(DataType.Boolean, 'privateInstrument', true, false, { templateName: 'check', width: 60 });
    this.addColumnFeqH(DataType.Boolean, 'resolved', true, false, { templateName: 'check', width: 60 });
    this.prepareTreeTableAndTranslate();

    this.loadRequests
      .pipe(
        switchMap(() => this.instrumentDefectService.getVisibleDefects()),
        switchMap((list) =>
          this.buildNodes(list.groups).pipe(
            map((nodes) => ({ nodes, suggestionsAvailable: list.gtnetSuggestionsAvailable }))
          )
        ),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe(({ nodes, suggestionsAvailable }) => {
        this.selectedNode.set(null);
        this.suggestionsById.set({});
        this.suggestionsAvailable.set(suggestionsAvailable);
        this.defectNodes.set(nodes);
        this.publishMenu();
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
        { label: 'REFRESH', command: () => this.loadData() }
      ],
      this.translateService
    )
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((menuItems) => {
        this.menuTemplate = menuItems;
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

  /** Reads the GTNet suggestions of the security on the first expansion of one of its defects. */
  onRowExpand(row: DefectRow): void {
    const id = row.group.idSecuritycurrency;
    if (!row.defect || id in this.suggestionsById()) {
      return;
    }
    this.suggestionsById.update((byId) => ({ ...byId, [id]: null }));
    this.instrumentDefectService
      .getSuggestions(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: (suggestions) => this.suggestionsById.update((byId) => ({ ...byId, [id]: suggestions })),
        error: () => this.forgetSuggestions(id)
      });
  }

  /**
   * Loads the security afresh and opens the dialog for the suggested correction: the create dialog of security actions
   * for a security action, otherwise the edit dialog of the security with the suggested value.
   */
  takeOverSuggestion(row: DefectRow, suggestion: DefectSuggestion): void {
    this.securityService
      .getSecurityByIdSecuritycurrency(row.group.idSecuritycurrency)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((security) => {
        if (suggestion.kind === DefectSuggestionKind.SECURITY_ACTION) {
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

  /** Reads the defects of one instrument again and drops its suggestions, so that the next expansion asks anew. */
  private reloadGroup(id: number): void {
    this.instrumentDefectService
      .getDefectGroup(id)
      .pipe(
        switchMap((group) => this.buildNodes([group])),
        takeUntilDestroyed(this.destroyRef)
      )
      .subscribe((nodes) => {
        this.forgetSuggestions(id);
        this.replaceGroupNode(id, nodes[0]);
      });
  }

  /** Drops the suggestions of a security, so that the next expansion asks GTNet again. */
  private forgetSuggestions(id: number): void {
    this.suggestionsById.update((byId) => {
      const rest = { ...byId };
      delete rest[id];
      return rest;
    });
  }

  /** Loads the instrument afresh, so that the dialog edits its current state, and opens the matching dialog. */
  private openEditDialog(): void {
    const group = this.selectedNode()?.data?.group;
    if (!group) {
      return;
    }
    if (group.dtype === 'S') {
      this.securityService
        .getSecurityByIdSecuritycurrency(group.idSecuritycurrency)
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((security) => {
          this.suggestionPrefill.set(null);
          this.editedSecurity.set(security);
          this.visibleEditSecurityDialog.set(true);
        });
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

  /** Shows the edit entry only with a selected row and the dismiss entry only on a dismissible defect. */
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
    const row = this.selectedNode()?.data;
    const menuItems = this.menuTemplate.map((item) => {
      switch (item.id) {
        case 'edit':
          return { ...item, disabled: !row };
        case 'hint':
          return { ...item, visible: !!row && this.hint()?.idSecuritycurrency === row.group.idSecuritycurrency };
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
    this.contextMenuItems.set(menuItems);
    this.activePanelService.activatePanel(this, { showMenu: null, editMenu: menuItems });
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
        resolved: null,
        group,
        defect
      },
      leaf: true
    }));
    return { data: groupRow, children, expanded: true, leaf: children.length === 0 };
  }
}
