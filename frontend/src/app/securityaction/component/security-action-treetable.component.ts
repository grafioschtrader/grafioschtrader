import type { PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { Component, DestroyRef, inject, OnDestroy, OnInit, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { forkJoin, Subscription } from 'rxjs';
import { TranslatePipe } from '@ngx-translate/core';
import { MenuItem, TreeNode } from '@openng/optimus-ui/api';
import { TreeTableConfigBase } from '../../lib/datashowbase/tree.table.config.base';
import { IGlobalMenuAttach } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { HelpIds } from '../../lib/help/help.ids';
import { DataType } from '../../lib/dynamic-form/models/data.type';
import { TranslateValue } from '../../lib/datashowbase/column.config';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { AuditHelper } from '../../lib/helper/audit.helper';
import { SecurityActionService } from '../service/security-action.service';
import {
  savedTarget,
  SecurityAction,
  SecurityActionApplication,
  SecurityActionTreeData,
  SecurityActionType,
  SecurityTransfer
} from '../model/security-action.model';
import {
  groupByOriginalSecurity,
  SecurityActionGroup,
  SecurityActionStatus,
  securityAfter,
  statusOfGroup
} from '../model/security-action-group';

import { Security } from '../../entities/security';
import { Button } from '@openng/optimus-ui/button';
import { SecurityActionHintTableComponent } from './security-action-hint-table.component';
import { SecurityTransferTableComponent } from './security-transfer-table.component';
import { ConfigurableTreeTableComponent } from '../../lib/datashowbase/configurable-tree-table.component';
import { BaseSettings } from '../../lib/base.settings';
import { Helper } from '../../lib/helper/helper';
import { MessageToastService } from '../../lib/message/message.toast.service';
import { InfoLevelType } from '../../lib/message/info.leve.type';
import { SecurityActionCreateDialogComponent } from './security-action-create-dialog.component';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { ProcessedAction } from '../../lib/types/processed.action';
import { MergerApplyDialogComponent } from './merger-apply-dialog.component';
import { SpinOffApplyDialogComponent } from './spin-off-apply-dialog.component';
import { SpinOffWithholdingDialogComponent } from './spin-off-withholding-dialog.component';
import { ConfirmationService } from '@openng/optimus-ui/api';
import { AppHelper } from '../../lib/helper/app.helper';
import { AppSettings } from '../../shared/app.settings';

enum NodeLevel {
  /** Several actions of one original security */
  ACTION_GROUP,
  SYSTEM_ACTION
}

/**
 * The system actions by original security, newest first, and below them the transfers of the own tenant. A security with
 * a single action is one row; several actions form a group, which the pages never divide because the tree table pages
 * its top level.
 */
@Component({
  template: `
    @if (isAdmin) {
      <p-button
        [label]="(showHints() ? 'SECURITY_ACTION' : 'SECURITY_ACTION_HINTS') | translate"
        [badge]="!showHints() && unsettledHints() > 0 ? '' + unsettledHints() : undefined"
        [text]="true"
        (onClick)="showHints.set(!showHints())" />
    }
    @if (showHints()) {
      <security-action-hint-table (unsettledChange)="unsettledHints.set($event)" (actionRecorded)="readData()" />
    } @else {
      <div
        class="data-container"
        (click)="onComponentClick($event)"
        [class]="{
          'active-border': isActivated(),
          'passiv-border': !isActivated()
        }">
        <configurable-tree-table
          [data]="treeNodes()"
          [fields]="fields"
          [fieldsRevision]="fieldsRevision()"
          dataKey="nodeKey"
          sortField="actionDate"
          [sortOrder]="-1"
          [paginator]="true"
          [rows]="rowsPerPage ?? 20"
          [rowsPerPageOptions]="[20, 30, 50, 100]"
          (pageChange)="onPage($event)"
          [scrollable]="true"
          [frozenColumnCount]="frozenColumnCount"
          [(selection)]="tableSelection"
          (nodeSelect)="onNodeSelect($event)"
          (nodeUnselect)="onNodeUnselect($event)"
          [contextMenuItems]="contextMenuItems()"
          [showContextMenu]="!!contextMenuItems()"
          [contextMenuAppendTo]="'body'"
          [valueGetterFn]="valueGetter">
          <h4 caption>{{ 'SECURITY_ACTION' | translate }}</h4>
        </configurable-tree-table>
        @if (visibleCreateDialog()) {
          <security-action-create
            [visibleDialog]="visibleCreateDialog()"
            [initialType]="createType()"
            [actionToEdit]="actionToEdit()"
            [initialSecurity]="initialSecurity()"
            (closeDialog)="handleCloseCreateDialog($event)" />
        }
        @if (spinOffToApply(); as actionId) {
          <spin-off-apply-dialog [actionId]="actionId" [visibleDialog]="true" (closeDialog)="closePreview($event)" />
        }
        @if (mergerToApply(); as actionId) {
          <merger-apply-dialog [actionId]="actionId" [visibleDialog]="true" (closeDialog)="closePreview($event)" />
        }
        @if (spinOffWithholding(); as actionId) {
          <spin-off-withholding-dialog
            [actionId]="actionId"
            [visibleDialog]="true"
            (closeDialog)="spinOffWithholding.set(null)" />
        }
      </div>
      <security-transfer-table [transfers]="transfers()" (transferReversed)="readData()" />
    }
  `,
  imports: [
    TranslatePipe,
    ConfigurableTreeTableComponent,
    SecurityActionCreateDialogComponent,
    MergerApplyDialogComponent,
    SpinOffApplyDialogComponent,
    SpinOffWithholdingDialogComponent,
    SecurityActionHintTableComponent,
    SecurityTransferTableComponent,
    Button
  ]
})
export class SecurityActionTreetableComponent
  extends TreeTableConfigBase
  implements OnInit, OnDestroy, IGlobalMenuAttach
{
  private securityActionService: SecurityActionService = inject(SecurityActionService);
  private activePanelService: ActivePanelService = inject(ActivePanelService);
  private messageToastService: MessageToastService = inject(MessageToastService);
  private readonly confirmationService = inject(ConfirmationService);
  readonly mergerToApply = signal<number | null>(null);
  readonly spinOffToApply = signal<number | null>(null);
  /** Spin-off whose withheld tax the tenant corrects, null while the dialog is closed */
  readonly spinOffWithholding = signal<number | null>(null);

  readonly treeNodes = signal<TreeNode[]>([]);
  readonly transfers = signal<SecurityTransfer[]>([]);
  /** Row highlighted by the single-selection tree table. */
  tableSelection: TreeNode | null = null;
  /** Translated menu of the selected node, shown as context menu and in the menu bar */
  readonly contextMenuItems = signal<MenuItem[] | null>(null);
  isAdmin: boolean;
  /** Work list of the hints to missing actions instead of the tree, for administrators only */
  readonly showHints = signal(false);
  readonly unsettledHints = signal(0);
  readonly visibleCreateDialog = signal(false);
  readonly createType = signal<SecurityActionType>('ISIN_CHANGE');
  readonly actionToEdit = signal<SecurityAction | null>(null);
  /** Security of the selected row, with which the dialog for a new action opens */
  readonly initialSecurity = signal<Security | null>(null);
  /**
   * An administrator sees every system action; this switch narrows them to those that concern the own tenant. It is
   * saved with the other settings of the table.
   */
  readonly showOnlyAffected = signal(false);

  private selectedNode: TreeNode | null = null;
  private readonly destroyRef = inject(DestroyRef);
  /** Latest tree request; a reload replaces one still outstanding */
  private loadSubscription?: Subscription;
  /** Translation of the latest menu; a newer menu replaces one that is still being translated */
  private menuSubscription?: Subscription;

  constructor() {
    super();
    this.isAdmin = AuditHelper.hasAdminRole(this.gps);
    this.frozenColumnsSelectable = true;
    this.addColumnFeqH(DataType.String, 'name', true, false, { width: 250 });
    this.addColumnFeqH(DataType.String, 'actionType', true, false, {
      width: 100,
      translateValues: TranslateValue.NORMAL
    });
    this.addColumn(DataType.String, 'status', 'PROGRESS_STATE_TYPE', true, false, {
      width: 120,
      translateValues: TranslateValue.NORMAL
    });
    this.addColumnFeqH(DataType.Numeric, 'costAllocation', true, false, {
      width: 110,
      headerSuffix: '%',
      maxFractionDigits: 4
    });
    this.addColumnFeqH(DataType.String, 'taxTreatmentDe', true, true, {
      width: 130,
      translateValues: TranslateValue.NORMAL
    });
    // Whether the parent's history source is adjusted for a spin-off; an administrator resolves UNDETERMINED
    this.addColumnFeqH(DataType.String, 'historyBasis', this.isAdmin, this.isAdmin, {
      width: 100,
      translateValues: TranslateValue.NORMAL
    });
    this.addColumnFeqH(DataType.String, 'isinOld', true, false, { width: 100 });
    this.addColumnFeqH(DataType.String, 'isinNew', true, false, { width: 100 });
    this.addColumnFeqH(DataType.DateString, 'actionDate', true, false, {
      width: 80
    });
    this.addColumnFeqH(DataType.NumericInteger, 'fromFactor', true, false, {
      width: 60
    });
    this.addColumnFeqH(DataType.NumericInteger, 'toFactor', true, false, {
      width: 60
    });
    this.addColumnFeqH(DataType.Numeric, 'cashAmount', true, true, { width: 110, maxFractionDigits: 6 });
    this.addColumnFeqH(DataType.Numeric, 'fractionPrice', false, true, { width: 80 });
    this.addColumnFeqH(DataType.NumericInteger, 'affectedCount', true, true, {
      width: 80
    });
    this.addColumnFeqH(DataType.NumericInteger, 'appliedCount', true, true, {
      width: 80
    });
    this.translateHeadersAndColumns();
  }

  ngOnInit(): void {
    this.readTableDefinition(AppSettings.SECURITY_ACTION_TREETABLE_SETTINGS_STORE);
    this.readData();
    this.resetMenu();
    if (this.isAdmin) {
      this.securityActionService
        .getHints()
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe((list) => this.unsettledHints.set(list.unsettled));
    }
  }

  ngOnDestroy(): void {
    this.writeTableDefinition(AppSettings.SECURITY_ACTION_TREETABLE_SETTINGS_STORE);
    this.menuSubscription?.unsubscribe();
    this.activePanelService.destroyPanel(this);
  }

  protected override writeExtraTableSettings(key: string): void {
    if (this.isAdmin) {
      this.usersettingsService.saveSingleValue(key + '.onlyaffected', this.showOnlyAffected());
    }
  }

  protected override readExtraTableSettings(key: string): void {
    this.showOnlyAffected.set(this.isAdmin && this.usersettingsService.readSingleValue(key + '.onlyaffected') === true);
  }

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  hideContextMenu(): void {}

  callMeDeactivate(): void {}

  getHelpContextId(): string {
    return HelpIds.HELP_BASEDATA_SECURITY_ACTION;
  }

  onComponentClick(event: PanelClickEvent): void {
    this.resetMenu();
  }

  onNodeSelect(event: { node: TreeNode }): void {
    this.selectedNode = event.node;
    this.resetMenu();
  }

  onNodeUnselect(event: unknown): void {
    this.selectedNode = null;
    this.resetMenu();
  }

  readData(): void {
    this.loadSubscription?.unsubscribe();
    this.loadSubscription = this.securityActionService
      .getTree()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((data) => {
        const treeNodes = this.buildTree(data);
        this.createTranslateValuesStoreForTranslation(treeNodes);
        this.treeNodes.set(treeNodes);
        this.transfers.set(data.clientTransfers ?? []);
      });
  }

  /** One node per original security; what the user has expanded stays expanded over a reload. */
  private buildTree(data: SecurityActionTreeData): TreeNode[] {
    const affectedIds = new Set<number>(data.affectedByCurrentTenant ?? []);
    const expandedKeys = this.expandedKeys(this.treeNodes());
    return groupByOriginalSecurity(this.visibleSystemActions(data, affectedIds)).map((group) => {
      const nodes = group.actions.map((action) => this.actionNode(action, data, affectedIds, expandedKeys));
      return nodes.length === 1 ? nodes[0] : this.groupNode(group, nodes, expandedKeys);
    });
  }

  private expandedKeys(nodes: TreeNode[]): Set<string> {
    return new Set(
      nodes
        .flatMap((node) => [node, ...(node.children ?? [])])
        .filter((node) => node.expanded)
        .map((node) => node.data.nodeKey)
    );
  }

  /** The head row of several actions: the present name, the first and the present ISIN and the newest date. */
  private groupNode(group: SecurityActionGroup, children: TreeNode[], expandedKeys: Set<string>): TreeNode {
    const newest = group.actions[group.actions.length - 1];
    const present = group.latestIsinChange?.securityNew;
    const name = (present && 'name' in present && present.name) || newest.securityOld?.name || group.isinOriginal;
    const nodeKey = 'sg_' + group.key;
    return {
      data: {
        name: `${name} (${children.length})`,
        isinOld: group.isinOriginal,
        isinNew: group.latestIsinChange?.isinNew ?? null,
        actionDate: newest.actionDate,
        status: statusOfGroup(children.map((child) => child.data.status)),
        nodeLevel: NodeLevel.ACTION_GROUP,
        security: securityAfter(group.latestIsinChange ?? newest),
        nodeKey
      },
      children,
      expanded: expandedKeys.has(nodeKey),
      leaf: false
    };
  }

  private actionNode(
    action: SecurityAction,
    data: SecurityActionTreeData,
    affectedIds: Set<number>,
    expandedKeys: Set<string>
  ): TreeNode {
    const application =
      action.idSecurityAction == null ? undefined : data.appliedByCurrentTenant[action.idSecurityAction];
    const affected = action.idSecurityAction != null && affectedIds.has(action.idSecurityAction);
    const earlierActionDate =
      action.idSecurityAction == null ? undefined : data.earlierActionDates?.[action.idSecurityAction];
    const allotments = action.allotments ?? [];
    const spinOff = action.actionType === 'SPIN_OFF';
    const nodeKey = 'sa_' + action.idSecurityAction;
    return {
      data: {
        name: action.securityOld?.name || action.isinOld,
        actionType: action.actionType,
        costAllocation: spinOff ? allotments.reduce((sum, a) => sum + (a.costAllocation ?? 0), 0) * 100 : null,
        cashAmount: action.cashAmount ?? null,
        taxTreatmentDe: action.actionType === 'MERGER' ? (action.mergerTaxTreatmentDe ?? null) : null,
        historyBasis: action.historyBasis ?? null,
        isinOld: action.isinOld,
        isinNew: spinOff ? this.shortIsins(allotments.map((a) => a.isinNew ?? '')) : action.isinNew,
        actionDate: action.actionDate,
        fromFactor: action.fromFactor,
        toFactor: action.toFactor,
        fractionPrice: action.fractionPrice ?? null,
        affectedCount: action.affectedCount,
        appliedCount: action.appliedCount,
        status: this.statusOf(application, affected),
        nodeLevel: NodeLevel.SYSTEM_ACTION,
        entity: action,
        security: securityAfter(action),
        application,
        affected,
        earlierActionDate,
        nodeKey
      },
      // One child row per target; it opens the same menu as the spin-off it belongs to
      children: spinOff
        ? allotments.map((a) => ({
            data: {
              name: savedTarget(a)?.name ?? a.isinNew,
              costAllocation: a.costAllocation == null ? null : a.costAllocation * 100,
              taxTreatmentDe: a.taxTreatmentDe,
              isinNew: a.isinNew,
              fromFactor: a.fromFactor,
              toFactor: a.toFactor,
              nodeLevel: NodeLevel.SYSTEM_ACTION,
              entity: action,
              security: securityAfter(action),
              application,
              affected,
              earlierActionDate,
              nodeKey: 'sal_' + a.idSecurityActionAllotment
            },
            leaf: true
          }))
        : undefined,
      expanded: expandedKeys.has(nodeKey),
      leaf: !spinOff
    };
  }

  private statusOf(application: SecurityActionApplication | undefined, affected: boolean): SecurityActionStatus {
    if (application) {
      return application.reversed ? 'REVERSED' : 'APPLIED';
    }
    return affected ? 'APPLICATION_OPEN' : 'NOT_AFFECTED';
  }

  /**
   * The system actions to show. The server sends a user who is not an administrator only the actions that concern the
   * own tenant; an administrator receives all and can narrow them with the switch in the show menu.
   *
   * @param data - The tree data from the server
   * @param affectedIds - IDs of the actions that concern the own tenant
   * @returns The actions to show as rows
   * @private
   */
  private visibleSystemActions(data: SecurityActionTreeData, affectedIds: Set<number>): SecurityAction[] {
    const actions = data.systemActions || [];
    return this.showOnlyAffected()
      ? actions.filter((a) => a.idSecurityAction != null && affectedIds.has(a.idSecurityAction))
      : actions;
  }

  /** The ISINs of the targets of a spin-off for the head row, the first two and the number of the rest. */
  private shortIsins(isins: string[]): string {
    return isins.length <= 2 ? isins.join(', ') : isins.slice(0, 2).join(', ') + ' +' + (isins.length - 2);
  }

  /**
   * Publishes the translated menu of the selected node as context menu and in the menu bar, together with the show
   * menu that switches columns on and off and sets the number of frozen columns.
   */
  private resetMenu(): void {
    this.menuSubscription?.unsubscribe();
    this.menuSubscription = forkJoin([
      TranslateHelper.translateMenuItems$(this.prepareEditMenu(), this.translateService),
      TranslateHelper.translateMenuItems$([...this.getColumnsShow(), ...this.getFilterShow()], this.translateService)
    ]).subscribe(([menuItems, showMenu]) => {
      this.contextMenuItems.set(menuItems);
      this.activePanelService.activatePanel(this, {
        showMenu: showMenu.length > 0 ? showMenu : null,
        editMenu: menuItems
      });
    });
  }

  /**
   * The switch of an administrator between every system action and those that concern the own tenant. Other users
   * receive only the latter from the server, so they need no switch.
   *
   * @returns The switch as show menu item, empty for a user who is not an administrator
   * @private
   */
  private getFilterShow(): MenuItem[] {
    if (!this.isAdmin) {
      return [];
    }
    return [
      {
        label: 'SHOW_ONLY_AFFECTED_ACTIONS',
        icon: this.showOnlyAffected() ? BaseSettings.ICONNAME_SQUARE_CHECK : BaseSettings.ICONNAME_SQUARE_EMTPY,
        command: () => {
          this.showOnlyAffected.update((value) => !value);
          this.clearSelectionAndReload();
        }
      }
    ];
  }

  /** An administrator can always record an action; the other entries depend on the selected action. */
  private prepareEditMenu(): MenuItem[] {
    const menuItems =
      this.selectedNode?.data.nodeLevel === NodeLevel.SYSTEM_ACTION ? this.actionMenu(this.selectedNode) : [];
    if (!this.isAdmin) {
      return menuItems;
    }
    return [
      {
        label: 'CREATE_ISIN_CHANGE' + BaseSettings.DIALOG_MENU_SUFFIX,
        command: () => this.openActionDialog('ISIN_CHANGE')
      },
      { label: 'CREATE_MERGER' + BaseSettings.DIALOG_MENU_SUFFIX, command: () => this.openActionDialog('MERGER') },
      { label: 'CREATE_SPIN_OFF' + BaseSettings.DIALOG_MENU_SUFFIX, command: () => this.openActionDialog('SPIN_OFF') },
      ...(menuItems.length > 0 ? [{ separator: true }, ...menuItems] : [])
    ];
  }

  private actionMenu(node: TreeNode): MenuItem[] {
    const menuItems: MenuItem[] = [];
    const action: SecurityAction = node.data.entity;
    const app: SecurityActionApplication = node.data.application;
    const affected: boolean = node.data.affected;
    const merger = action.actionType === 'MERGER';
    if (action.actionType === 'SPIN_OFF' || merger) {
      if (app && !app.reversed) {
        menuItems.push({
          label: merger ? 'REVERSE_MERGER' : 'REVERSE_SPIN_OFF',
          command: () => this.confirmReversal(action)
        });
      } else if (affected) {
        menuItems.push({
          ...this.applyItem(node, merger ? 'APPLY_MERGER' : 'APPLY_SPIN_OFF', BaseSettings.DIALOG_MENU_SUFFIX),
          command: () => (merger ? this.mergerToApply : this.spinOffToApply).set(action.idSecurityAction)
        });
      }
      if (!merger && app && !app.reversed) {
        menuItems.push({
          label: 'SPIN_OFF_WITHHOLDING' + BaseSettings.DIALOG_MENU_SUFFIX,
          command: () => this.spinOffWithholding.set(action.idSecurityAction)
        });
      }
    }
    if (action.actionType === 'ISIN_CHANGE' && affected && (!app || app.reversed)) {
      menuItems.push({
        ...this.applyItem(node, 'APPLY_ISIN_CHANGE'),
        command: () => this.applyIsinChange()
      });
    }
    if (action.actionType === 'ISIN_CHANGE' && app && !app.reversed) {
      menuItems.push({
        label: 'REVERSE_ISIN_CHANGE',
        command: () => this.reverseIsinChange()
      });
    }
    if (this.isAdmin) {
      if (action.actionType === 'SPIN_OFF' || merger) {
        menuItems.push({
          label: (merger ? 'EDIT_MERGER' : 'EDIT_SPIN_OFF') + BaseSettings.DIALOG_MENU_SUFFIX,
          command: () => this.openActionDialog(action.actionType, action)
        });
      }
      if (action.appliedCount === 0) {
        menuItems.push({
          label: 'DELETE' + BaseSettings.DIALOG_MENU_SUFFIX,
          command: () => this.deleteAction()
        });
      }
    }

    return menuItems;
  }

  /**
   * Label and state of the entry that applies an action. While an earlier action has to be applied first, the entry is
   * disabled and names the date of that action.
   */
  private applyItem(node: TreeNode, labelKey: string, suffix = ''): Pick<MenuItem, 'label' | 'disabled'> {
    const earlierActionDate: string | undefined = node.data.earlierActionDate;
    if (!earlierActionDate) {
      return { label: labelKey + suffix };
    }
    return {
      label: this.translateService.instant('APPLY_AFTER_EARLIER_ACTION', {
        action: this.translateService.instant(labelKey),
        date: Helper.formatDateValueAsString(earlierActionDate, this.gps.getDateFormat())
      }),
      disabled: true
    };
  }

  private openActionDialog(type: SecurityActionType, action: SecurityAction | null = null): void {
    this.createType.set(type);
    this.actionToEdit.set(action);
    this.initialSecurity.set(this.selectedNode?.data.security ?? null);
    this.visibleCreateDialog.set(true);
  }

  closePreview(event: ProcessedActionData): void {
    this.mergerToApply.set(null);
    this.spinOffToApply.set(null);
    if (event.action === ProcessedAction.CREATED) {
      this.clearSelectionAndReload();
    }
  }

  private confirmReversal(action: SecurityAction): void {
    const id = action.idSecurityAction;
    if (id == null) return;
    const merger = action.actionType === 'MERGER';
    AppHelper.confirmationDialog(
      this.translateService,
      this.confirmationService,
      merger ? 'MERGER_REVERSE_CONFIRM' : 'SPIN_OFF_REVERSE_CONFIRM',
      () => {
        this.securityActionService
          .reverseSecurityAction(id)
          .pipe(takeUntilDestroyed(this.destroyRef))
          .subscribe(() => {
            this.messageToastService.showMessageI18n(
              InfoLevelType.SUCCESS,
              merger ? 'REVERSE_MERGER_SUCCESS' : 'REVERSE_SPIN_OFF_SUCCESS'
            );
            this.clearSelectionAndReload();
          });
      }
    );
  }

  private clearSelectionAndReload(): void {
    this.selectedNode = null;
    this.tableSelection = null;
    this.resetMenu();
    this.readData();
  }

  handleCloseCreateDialog(processedActionData: ProcessedActionData): void {
    this.visibleCreateDialog.set(false);
    if (
      processedActionData?.action === ProcessedAction.CREATED ||
      processedActionData?.action === ProcessedAction.UPDATED
    ) {
      this.selectedNode = null;
      this.tableSelection = null;
      this.resetMenu();
      this.readData();
    }
  }

  private applyIsinChange(): void {
    const action: SecurityAction | undefined = this.selectedNode?.data.entity;
    const actionId = action?.idSecurityAction;
    if (actionId == null) return;
    this.securityActionService.applySecurityAction(actionId).subscribe((application) => {
      if ((application?.alreadyPerformedCount ?? 0) > 0) {
        this.messageToastService.showMessageI18n(InfoLevelType.INFO, 'APPLY_ISIN_CHANGE_ALREADY_PERFORMED', {
          count: application.alreadyPerformedCount
        });
      } else if (!this.showPairPriceFallback(application)) {
        this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'APPLY_ISIN_CHANGE_SUCCESS');
      }
      this.readData();
    });
  }

  /**
   * Tells the user that the pair of an ISIN change was not priced with the close of the action date, together with
   * the price and its source, so that an unexpected realized gain can be traced.
   *
   * @param application - The answer to applying the ISIN change
   * @returns True when a message was shown
   * @private
   */
  private showPairPriceFallback(application: SecurityActionApplication): boolean {
    const price = application?.pairPrice;
    if (price == null || application.pairPriceSource == null) {
      return false;
    }
    const formattedPrice = AppHelper.numberFormat(this.gps, price, this.gps.getMaxFractionDigits());
    if (application.pairPriceSource === 'FRACTION_EXCHANGE_VALUE') {
      this.messageToastService.showMessageI18n(InfoLevelType.INFO, 'APPLY_ISIN_CHANGE_PRICE_FRACTION', {
        price: formattedPrice
      });
      return true;
    }
    if (application.pairPriceSource === 'LAST_CLOSE_BEFORE') {
      this.messageToastService.showMessageI18n(InfoLevelType.INFO, 'APPLY_ISIN_CHANGE_PRICE_LAST_CLOSE', {
        price: formattedPrice,
        date: Helper.formatDateValueAsString(application.pairPriceDate, this.gps.getDateFormat())
      });
      return true;
    }
    return false;
  }

  private reverseIsinChange(): void {
    const action: SecurityAction | undefined = this.selectedNode?.data.entity;
    const actionId = action?.idSecurityAction;
    if (actionId == null) return;
    this.securityActionService.reverseSecurityAction(actionId).subscribe(() => {
      this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'REVERSE_ISIN_CHANGE_SUCCESS');
      this.readData();
    });
  }

  private deleteAction(): void {
    const action: SecurityAction | undefined = this.selectedNode?.data.entity;
    const actionId = action?.idSecurityAction;
    if (actionId == null) return;
    this.securityActionService.deleteSecurityAction(actionId).subscribe(() => this.clearSelectionAndReload());
  }
}
