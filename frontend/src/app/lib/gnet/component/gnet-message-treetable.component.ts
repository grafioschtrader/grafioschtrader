import { requireInitialized } from '../../helper/required-state';
import { buildGNetMessageTree } from '../model/gnet-message-tree';
import type { PanelClickEvent } from '../../mainmenubar/component/iglobal.menu.attach';
import { Component, DestroyRef, inject, OnInit, signal, output, viewChild, input } from '@angular/core';
import { Subscription } from 'rxjs';

import { FormsModule } from '@angular/forms';
import { TreeTableConfigBase } from '../../datashowbase/tree.table.config.base';
import { DataType } from '../../dynamic-form/models/data.type';
import {
  DeliveryStatus,
  getReverseCode,
  GNetMessage,
  hasGNetMessageId,
  GTNetMessageCodeType,
  MessageVisibility,
  MsgCallParam,
  SendReceivedType
} from '../model/gnet.message';
import { MsgRequest } from '../model/gnet';
import { GNetService } from '../service/gnet.service';
import { GNetProtocolService } from '../service/gnet.protocol.service';
import { FilterService, MenuItem, TreeNode } from '@openng/optimus-ui/api';
import { TranslateModule } from '@ngx-translate/core';
import { IGlobalMenuAttach } from '../../mainmenubar/component/iglobal.menu.attach';
import { HelpIds } from '../../help/help.ids';
import { ActivePanelService } from '../../mainmenubar/service/active.panel.service';
import { ColumnConfig, TranslateValue } from '../../datashowbase/column.config';
import { ClassDescriptorInputAndShow } from '../../dynamicfield/field.descriptor.input.and.show';
import { TreeTable, TreeTableModule } from '@openng/optimus-ui/treetable';
import { ContextMenuModule } from '@openng/optimus-ui/contextmenu';
import { TooltipModule } from '@openng/optimus-ui/tooltip';
import { DatePickerModule } from '@openng/optimus-ui/datepicker';
import { MultiSelectModule } from '@openng/optimus-ui/multiselect';
import { InputTextModule } from '@openng/optimus-ui/inputtext';
import { CheckboxModule } from '@openng/optimus-ui/checkbox';
import { GNetMessageEditComponent } from './gnet-message-edit.component';
import { ProcessedActionData } from '../../types/processed.action.data';
import { ProcessedAction } from '../../types/processed.action';
import { GNetMessageService } from '../service/gnet.message.service';
import { AngularSvgIconModule, SvgIconRegistryService } from 'angular-svg-icon';
import { BaseSettings } from '../../base.settings';
import { TranslateHelper } from '../../helper/translate.helper';
import { Helper } from '../../helper/helper';
import { FilterType } from '../../datashowbase/filter.type';

/**
 * It shows the messages in a tree table.
 */
/** State of a GTNet message that is highlighted in the message tree. */
export type GNetMessageState = 'failed' | 'awaitingOwn' | 'awaitingRemote';

@Component({
  selector: 'gnet-message-treetable',
  imports: [
    FormsModule,
    TreeTableModule,
    ContextMenuModule,
    TooltipModule,
    DatePickerModule,
    MultiSelectModule,
    InputTextModule,
    CheckboxModule,
    TranslateModule,
    GNetMessageEditComponent,
    AngularSvgIconModule
  ],
  template: `
    <div
      #cmDiv
      class="data-container"
      (click)="onComponentClick($event)"
      [class]="{
        'active-border': isActivated(),
        'passiv-border': !isActivated()
      }">
      <div class="datatable nestedtable">
        <p-treeTable
          #tt
          [value]="rootNode.children"
          [columns]="fields"
          dataKey="idGNetMessage"
          selectionMode="single"
          [(selection)]="selectedNode"
          (selectionChange)="onSelectionChange($event)"
          showGridlines="true">
          <ng-template #header let-fields>
            <tr>
              @if (canAdministerGNet) {
                <th style="width: 40px; text-align: center;">
                  @if (hasDeletableMessages()) {
                    <p-checkbox
                      [binary]="true"
                      [ngModel]="areAllDeletableSelected()"
                      (onChange)="onSelectAllChange($event)"
                      [pTooltip]="'SELECT_DESELECT_ALL' | translate" />
                  }
                </th>
              }
              @for (field of fields; track field) {
                <th [style.width.px]="field.width">
                  {{ field.headerTranslated }}
                </th>
              }
            </tr>
            @if (showFilter() && hasFilter) {
              <tr>
                @if (canAdministerGNet) {
                  <th></th>
                }
                @for (field of fields; track field) {
                  <th style="overflow:visible;">
                    @switch (field.filterType) {
                      @case (FilterType.likeDataType) {
                        @if (field.dataType === DataType.DateTimeString) {
                          <p-datepicker
                            [ngModel]="null"
                            [dateFormat]="baseLocale.dateFormat"
                            (onSelect)="filterDate($event, field, tt)"
                            appendTo="body" />
                        } @else if (field.dataType === DataType.String) {
                          <input
                            pInputText
                            type="text"
                            (input)="tt.filter($any($event.target).value, field.field, 'contains')" />
                        }
                      }
                      @case (FilterType.withOptions) {
                        <!-- Several values can be selected, they are combined with OR. The clear icon reports only
                             through onClear, never through onChange, so both must reach the tree table. -->
                        <p-multiSelect
                          [options]="field.filterValues"
                          [style]="{ width: '100%' }"
                          appendTo="body"
                          [maxSelectedLabels]="1"
                          [showClear]="true"
                          [filter]="$safeNavigationMigration(field.filterValues?.length) > 10"
                          (onChange)="tt.filter($event.value?.length ? $event.value : null, field.field, 'in')"
                          (onClear)="tt.filter([], field.field, 'in')" />
                      }

                      <!-- Columns without a supported filter render no control. -->
                      @default {}
                    }
                  </th>
                }
              </tr>
            }
          </ng-template>
          <ng-template #body let-rowNode let-rowData="rowData" let-columns="fields">
            @let messageState = getMessageState(rowData);
            <tr
              [ttSelectableRow]="rowNode"
              [class.gt-msg-failed]="messageState === 'failed'"
              [class.gt-msg-awaiting-own]="messageState === 'awaitingOwn'"
              [class.gt-msg-awaiting-remote]="messageState === 'awaitingRemote'">
              @if (canAdministerGNet) {
                <td style="width: 40px; text-align: center;">
                  @if (rowData.canDelete && !rowData.replyTo) {
                    <p-checkbox
                      [binary]="true"
                      [ngModel]="selectedDeletableIds().has(rowData.idGNetMessage)"
                      (onChange)="onDeleteCheckChange($event, rowData)" />
                  }
                </td>
              }
              @for (field of fields; track field; let i = $index) {
                @if (field.visible) {
                  <td
                    [class]="
                      field.dataType === DataType.Numeric || field.dataType === DataType.DateTimeNumeric
                        ? 'text-end'
                        : ''
                    "
                    [style.width.px]="field.width">
                    @if (i === 0) {
                      <p-treeTableToggler [rowNode]="rowNode" />
                      @if (messageState) {
                        @let display = MESSAGE_STATE_DISPLAY[messageState];
                        <i
                          [class]="display.icon"
                          class="me-1"
                          [pTooltip]="display.key | translate"
                          tooltipPosition="top"
                          [attr.aria-label]="display.key | translate"></i>
                      }
                    }
                    @switch (field.templateName) {
                      @case ('greenRed') {
                        <span
                          [pTooltip]="getValueByPath(rowData, field)"
                          [class.gt-loss]="isValueByPathMinus(rowData, field)"
                          tooltipPosition="top">
                          {{ getValueByPath(rowData, field) }}
                        </span>
                      }
                      @case ('icon') {
                        <svg-icon
                          [name]="getValueByPath(rowData, field)"
                          [svgStyle]="{ 'width.px': 16, 'height.px': 16 }" />
                      }
                      @case ('check') {
                        <span
                          ><i
                            class="gt-icon"
                            [class.pi]="getValueByPath(rowData, field)"
                            [class.pi-check]="getValueByPath(rowData, field)"
                            aria-hidden="true"></i
                        ></span>
                      }
                      @default {
                        <span [pTooltip]="getValueByPath(rowData, field)">{{ getValueByPath(rowData, field) }}</span>
                      }
                    }
                  </td>
                }
              }
            </tr>
          </ng-template>
        </p-treeTable>
        <p-contextMenu #cm [target]="cmDiv" [model]="contextMenuItems()" appendTo="body" />
      </div>
    </div>
    @if (visibleDialogMsg()) {
      <gnet-message-edit
        [visibleDialog]="visibleDialogMsg()"
        [msgCallParam]="msgCallParam"
        (closeDialog)="handleCloseDialogMsg($event)" />
    }
  `
})
export class GNetMessageTreeTableComponent extends TreeTableConfigBase implements OnInit, IGlobalMenuAttach {
  protected override filterService = inject(FilterService);
  private activePanelService: ActivePanelService = inject(ActivePanelService);
  private gnetMessageService: GNetMessageService = inject(GNetMessageService);
  private gnetService: GNetService = inject(GNetService);
  private gnetProtocolService: GNetProtocolService = inject(GNetProtocolService);
  private iconReg: SvgIconRegistryService = inject(SvgIconRegistryService);

  readonly gnetMessages = input<GNetMessage[]>([]);
  readonly incomingPendingIds = input<Set<number>>();
  readonly outgoingPendingIds = input<Set<number>>();
  readonly formDefinitions = input.required<{
    [type: string]: ClassDescriptorInputAndShow;
  }>();
  /** Controls whether the filter row is displayed. Default is true. */
  readonly showFilter = input<boolean>(true);
  readonly dataChanged = output<ProcessedActionData>();
  readonly contextMenu = viewChild<any>('cm');
  readonly treeTable = viewChild<TreeTable>('tt');

  public static readonly consumedGT = 'consumedGT';

  /** Maps sendRecv values to icon names */
  public static sendRecvIconMap: { [key: string]: string } = {
    [SendReceivedType.SEND]: 'send',
    ['SEND']: 'send',
    [SendReceivedType.RECEIVE]: 'envelope',
    ['RECEIVED']: 'envelope'
  };

  private static iconLoadDone = false;

  rootNode: TreeNode & { children: TreeNode[] } = { children: [] };
  selectedNode: TreeNode | null = null;
  /** Translated menu of the selection, shown as context menu and in the menu bar */
  readonly contextMenuItems = signal<MenuItem[]>([]);
  readonly visibleDialogMsg = signal(false);
  private initializedMsgCallParam?: MsgCallParam;

  get msgCallParam(): MsgCallParam {
    return requireInitialized(this.initializedMsgCallParam, 'GNetMessageTreeTableComponent.msgCallParam');
  }

  set msgCallParam(value: MsgCallParam) {
    this.initializedMsgCallParam = value;
  }
  protected readonly canAdministerGNet: boolean;

  /** IDs of the messages selected for batch deletion; every change publishes a new set */
  readonly selectedDeletableIds = signal<ReadonlySet<number>>(new Set());

  /** Translation of the latest menu; a newer menu replaces one that is still being translated */
  private menuSubscription?: Subscription;

  constructor() {
    super();
    this.canAdministerGNet = this.gps.hasRole(BaseSettings.ROLE_ADMIN);
    GNetMessageTreeTableComponent.registerIcons(this.iconReg);
    inject(DestroyRef).onDestroy(() => this.menuSubscription?.unsubscribe());
  }

  private static registerIcons(iconReg: SvgIconRegistryService): void {
    if (!GNetMessageTreeTableComponent.iconLoadDone) {
      const uniqueIcons = new Set(Object.values(GNetMessageTreeTableComponent.sendRecvIconMap));
      for (const iconName of uniqueIcons) {
        iconReg.loadSvg(BaseSettings.PATH_ASSET_ICONS + iconName + BaseSettings.SVG, iconName);
      }
      GNetMessageTreeTableComponent.iconLoadDone = true;
    }
  }

  /**
   * Returns the icon name for a given sendRecv value.
   */
  getSendRecvIcon(entity: GNetMessage, field: ColumnConfig, valueField: any): string {
    return entity.sendRecv == null
      ? 'envelope'
      : GNetMessageTreeTableComponent.sendRecvIconMap[entity.sendRecv] || 'envelope';
  }

  ngOnInit(): void {
    // The reply gate reads which codes answer which; the request is made once for the whole application.
    this.gnetProtocolService.load().subscribe();
    this.addColumn(DataType.DateTimeString, 'timestamp', 'SEND_RECV_TIME', true, false, {
      width: 160,
      filterType: FilterType.likeDataType
    });
    this.addColumn(DataType.String, 'sendRecv', 'A', true, false, {
      fieldValueFN: this.getSendRecvIcon.bind(this),
      templateName: 'icon',
      width: 25
    });
    this.addColumnFeqH(DataType.String, 'messageCode', true, false, {
      translateValues: TranslateValue.NORMAL,
      filterType: FilterType.withOptions
    });
    this.addColumnFeqH(DataType.String, 'message', true, false, {
      filterType: FilterType.likeDataType
    });
    this.addColumnFeqH(DataType.String, 'visibility', true, false, {
      translateValues: TranslateValue.NORMAL,
      filterType: FilterType.withOptions,
      width: 100
    });
    this.addColumnFeqH(DataType.Boolean, 'hasBeenRead', true, false, {
      templateName: 'check',
      width: 60
    });
    this.prepareData();
    this.createTranslateValuesStoreForTranslation(this.rootNode.children);
    this.prepareTreeTableAndTranslate();
    this.prepareFilter(this.extractDataFromTree());
  }

  /**
   * Extracts all GNetMessage data from the tree structure for filter initialization.
   */
  private extractDataFromTree(): GNetMessage[] {
    const data: GNetMessage[] = [];
    const traverse = (nodes: TreeNode[]) => {
      nodes?.forEach((node) => {
        if (node.data) {
          data.push(node.data);
        }
        if (node.children) {
          traverse(node.children);
        }
      });
    };
    traverse(this.rootNode.children);
    return data;
  }

  private prepareData(): void {
    const { roots, nodeMap } = buildGNetMessageTree(this.gnetMessages());
    this.rootNode.children = roots;

    // Auto-expand nodes that have unread received messages
    this.expandNodesWithUnreadMessages(this.rootNode.children, nodeMap);
  }

  /**
   * Expands parent nodes that contain unread received messages.
   */
  private expandNodesWithUnreadMessages(nodes: TreeNode[], nodeMap: Map<number, TreeNode>): void {
    nodes?.forEach((node) => {
      const msg: GNetMessage = node.data;
      const isReceived =
        msg.sendRecv === 'RECEIVED' || msg.sendRecv === 'RECEIVE' || msg.sendRecv === SendReceivedType.RECEIVE;
      if (isReceived && !msg.hasBeenRead) {
        // Mark parent nodes as expanded
        if (msg.replyTo) {
          const parentNode = nodeMap.get(msg.replyTo);
          if (parentNode) {
            parentNode.expanded = true;
          }
        }
      }
      // Recurse into children
      if (node.children?.length) {
        this.expandNodesWithUnreadMessages(node.children, nodeMap);
      }
    });
  }

  /**
   * Called when a tree node is selected. Marks received messages as read and updates context menu.
   */
  onSelectionChange(selection: TreeNode | TreeNode[] | null): void {
    const node = Helper.singleSelection(selection);
    // Update context menu items based on new selection
    this.setMenuItemsToActivePanel();

    if (!node?.data) {
      return;
    }
    const msg: GNetMessage = node.data;
    const isReceived =
      msg.sendRecv === 'RECEIVED' || msg.sendRecv === 'RECEIVE' || msg.sendRecv === SendReceivedType.RECEIVE;

    // Mark as read if it's a received message that hasn't been read. The flag is instance-wide rather than per user,
    // so setting it is an administrative act and the endpoint requires ROLE_ADMIN. This tree table is also embedded in
    // the admin-message feed, which every authenticated user may open, so a non-admin selecting a row would otherwise
    // fire a request that can only come back 403.
    if (isReceived && !msg.hasBeenRead && this.canAdministerGNet && hasGNetMessageId(msg)) {
      this.gnetMessageService.markAsRead(msg.idGNetMessage).subscribe(() => {
        // Update local state immediately
        msg.hasBeenRead = true;
        this.notifyViewChanged();
      });
    }
  }

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  onComponentClick(event: PanelClickEvent): void {
    event[GNetMessageTreeTableComponent.consumedGT] = true;
    const contextMenu = this.contextMenu();
    contextMenu && contextMenu.hide();
    this.setMenuItemsToActivePanel();
  }

  hideContextMenu(): void {
    const contextMenu = this.contextMenu();
    contextMenu && contextMenu.hide();
  }

  callMeDeactivate(): void {}

  /** Publishes the translated menu of the selection as context menu and in the menu bar. */
  private setMenuItemsToActivePanel(): void {
    this.menuSubscription?.unsubscribe();
    this.menuSubscription = TranslateHelper.translateMenuItems$(this.getMenuItems(), this.translateService).subscribe(
      (menuItems) => {
        this.contextMenuItems.set(menuItems);
        this.activePanelService.activatePanel(this, { editMenu: menuItems });
      }
    );
  }

  public getHelpContextId(): string {
    return HelpIds.HELP_GT_NET_SETUP;
  }

  private getMenuItems(): MenuItem[] {
    const menuItems: MenuItem[] = [];
    if (!this.canAdministerGNet) {
      return menuItems;
    }
    if (this.selectedNode?.data && this.canReplyToSelected()) {
      menuItems.push({
        label: 'REPLY',
        command: () => this.replyToSelected()
      });
    }
    if (this.selectedNode?.data && this.canReverseSelected()) {
      menuItems.push({
        label: 'REVERSE',
        command: () => this.reverseSelected()
      });
    }
    if (this.canDeleteSelected()) {
      menuItems.push({
        label: 'DELETE_SELECTED',
        command: () => this.deleteSelected()
      });
    }
    return menuItems;
  }

  /**
   * Checks if the selected message can be replied to:
   * - Must be an incoming message (sendRecv === 'RECEIVED', 'RECEIVE', or SendReceivedType.RECEIVE)
   * - Must have valid response codes defined
   * - For a threadable code: always allow reply (supports ongoing conversations)
   * - For other messages: must be pending (unanswered request)
   */
  private canReplyToSelected(): boolean {
    if (!this.canAdministerGNet) {
      return false;
    }
    const msg: GNetMessage = this.selectedNode?.data;
    if (!msg || !hasGNetMessageId(msg)) {
      return false;
    }
    const isIncoming =
      msg.sendRecv === 'RECEIVED' || msg.sendRecv === 'RECEIVE' || msg.sendRecv === SendReceivedType.RECEIVE;
    const validResponses = this.gnetProtocolService.getValidResponseCodes(msg.messageCode);
    if (!isIncoming || validResponses.length === 0) {
      return false;
    }
    // A threadable code - the admin message is the only one - continues a conversation instead of closing a request,
    // so it may always be answered.
    if (this.gnetProtocolService.isThreadable(msg.messageCode)) {
      return true;
    }
    // For other message types, require pending status
    const isPending = this.incomingPendingIds()?.has(msg.idGNetMessage) ?? false;
    return isPending;
  }

  private replyToSelected(): void {
    if (!this.canAdministerGNet) {
      return;
    }
    const msg: GNetMessage | undefined = this.selectedNode?.data;
    if (!msg || !hasGNetMessageId(msg)) return;
    const validResponses = this.gnetProtocolService.getValidResponseCodes(msg.messageCode);
    // Get parent's visibility for inheritance rules
    const parentVisibility = this.getParentVisibility(msg);
    this.msgCallParam = new MsgCallParam(
      this.formDefinitions(),
      msg.idGNet,
      msg.idGNetMessage,
      null,
      false,
      validResponses,
      null,
      parentVisibility
    );
    this.visibleDialogMsg.set(true);
  }

  /**
   * Gets the visibility of the thread root message for inheritance rules.
   * If the message being replied to is itself a reply, we traverse up to find the root.
   * For simplicity, we use the immediate parent's visibility - backend will enforce
   * the full inheritance rule.
   */
  private getParentVisibility(msg: GNetMessage): MessageVisibility {
    const visibilityValue =
      typeof msg.visibility === 'string'
        ? MessageVisibility[msg.visibility as keyof typeof MessageVisibility]
        : msg.visibility;
    return visibilityValue ?? MessageVisibility.ALL_USERS;
  }

  /**
   * Checks if the selected message can be reversed (cancelled):
   * - Must be a sent message (sendRecv === 'SEND' or SendReceivedType.SEND)
   * - Must be a reversible message type (MAINTENANCE or OPERATION_DISCONTINUED)
   * - The dates in the message must be in the future
   */
  private canReverseSelected(): boolean {
    if (!this.canAdministerGNet) {
      return false;
    }
    const msg: GNetMessage = this.selectedNode?.data;
    if (!msg) {
      return false;
    }
    const isSent = msg.sendRecv === 'SEND' || msg.sendRecv === SendReceivedType.SEND;
    const reverseCode = getReverseCode(msg.messageCode);
    if (!isSent || !reverseCode) {
      return false;
    }
    // Check if dates are in the future
    return this.areDatesInFuture(msg);
  }

  /**
   * Checks if the dates in the message parameters are in the future.
   * For MAINTENANCE: checks fromDateTime
   * For OPERATION_DISCONTINUED: checks closeStartDate
   */
  private areDatesInFuture(msg: GNetMessage): boolean {
    const params = msg.gnetMessageParamMap;
    if (!params) {
      return false;
    }
    const now = new Date();
    // Check for maintenance message (fromDateTime)
    const fromDateTimeParam = params['fromDateTime'];
    if (fromDateTimeParam) {
      const fromDateTime = new Date((fromDateTimeParam.paramValue || fromDateTimeParam) as string);
      return fromDateTime > now;
    }
    // Check for discontinued message (closeStartDate)
    const closeStartDateParam = params['closeStartDate'];
    if (closeStartDateParam) {
      const closeStartDate = Helper.parseDateOnlyAsLocal(
        (closeStartDateParam.paramValue || closeStartDateParam) as string
      );
      return closeStartDate > now;
    }
    return false;
  }

  /**
   * Sends a cancel message for the selected announcement.
   * Sets idOriginalMessage to link the cancellation to the original message.
   */
  private reverseSelected(): void {
    if (!this.canAdministerGNet) {
      return;
    }
    const msg: GNetMessage | undefined = this.selectedNode?.data;
    if (!msg || !hasGNetMessageId(msg)) return;
    const reverseCode = getReverseCode(msg.messageCode);
    if (!reverseCode) {
      return;
    }
    const msgRequest = new MsgRequest(msg.idGNet, null, GTNetMessageCodeType[reverseCode], null);
    msgRequest.idOriginalMessage = msg.idGNetMessage;
    this.gnetService.submitMsg(msgRequest).subscribe({
      next: () => {
        this.dataChanged.emit(new ProcessedActionData(ProcessedAction.UPDATED, null));
      }
    });
  }

  handleCloseDialogMsg(processedActionData: ProcessedActionData): void {
    this.visibleDialogMsg.set(false);
    if (processedActionData.action !== ProcessedAction.NO_CHANGE) {
      this.dataChanged.emit(processedActionData);
    }
  }

  /** Icon and text of each message state; the state is shown by the row color and by this icon with its tooltip. */
  protected readonly MESSAGE_STATE_DISPLAY: Record<GNetMessageState, { icon: string; key: string }> = {
    failed: { icon: 'pi pi-exclamation-triangle', key: 'GT_NET_MSG_DELIVERY_FAILED' },
    awaitingOwn: { icon: 'pi pi-reply', key: 'GT_NET_MSG_AWAITING_OWN_ANSWER' },
    awaitingRemote: { icon: 'pi pi-clock', key: 'GT_NET_MSG_AWAITING_REMOTE_ANSWER' }
  };

  /**
   * Returns the state of a message that needs attention, in this precedence:
   * - failed: delivery failed (all targets are terminally unavailable or the message expired)
   * - awaitingOwn: incoming pending request, this instance has to answer
   * - awaitingRemote: outgoing pending request, the answer of the recipient is outstanding
   * - null: normal state
   */
  getMessageState(rowData: GNetMessage): GNetMessageState | null {
    if (rowData.deliveryStatus === DeliveryStatus.FAILED || rowData.deliveryStatus === 'FAILED') {
      return 'failed';
    }
    if (hasGNetMessageId(rowData) && this.incomingPendingIds()?.has(rowData.idGNetMessage)) {
      return 'awaitingOwn';
    }
    if (hasGNetMessageId(rowData) && this.outgoingPendingIds()?.has(rowData.idGNetMessage)) {
      return 'awaitingRemote';
    }
    return null;
  }

  /**
   * Handles checkbox change events for batch deletion selection.
   *
   * @param event the checkbox change event
   * @param rowData the message being selected/deselected
   */
  onDeleteCheckChange(event: any, rowData: GNetMessage): void {
    if (!this.canAdministerGNet || !hasGNetMessageId(rowData)) {
      return;
    }
    const selected = new Set(this.selectedDeletableIds());
    if (event.checked) {
      selected.add(rowData.idGNetMessage);
    } else {
      selected.delete(rowData.idGNetMessage);
    }
    this.selectedDeletableIds.set(selected);
    // Update menu items to reflect selection state
    this.setMenuItemsToActivePanel();
  }

  /**
   * Returns all deletable messages from the current tree, respecting the filter.
   * A message is deletable if canDelete=true and replyTo=null (request level only).
   */
  private getFilteredDeletableMessages(): (GNetMessage & { idGNetMessage: number })[] {
    const deletable: (GNetMessage & { idGNetMessage: number })[] = [];
    const filteredNodes = this.treeTable()?.filteredNodes ?? this.rootNode.children;

    const traverse = (nodes: TreeNode[]) => {
      nodes?.forEach((node) => {
        const msg: GNetMessage = node.data;
        if (msg?.canDelete && !msg.replyTo && hasGNetMessageId(msg)) {
          deletable.push(msg);
        }
        if (node.children) {
          traverse(node.children);
        }
      });
    };
    traverse(filteredNodes ?? []);
    return deletable;
  }

  /**
   * Checks if there are any deletable messages in the current view.
   */
  hasDeletableMessages(): boolean {
    return this.canAdministerGNet && this.getFilteredDeletableMessages().length > 0;
  }

  /**
   * Checks if all deletable messages are currently selected.
   */
  areAllDeletableSelected(): boolean {
    const deletable = this.getFilteredDeletableMessages();
    if (deletable.length === 0) {
      return false;
    }
    const selected = this.selectedDeletableIds();
    return deletable.every((msg) => selected.has(msg.idGNetMessage));
  }

  /**
   * Handles the select all checkbox change event.
   * Toggles selection of all deletable messages based on current state.
   */
  onSelectAllChange(event: any): void {
    if (!this.canAdministerGNet) {
      return;
    }
    const deletable = this.getFilteredDeletableMessages();
    const selected = new Set(this.selectedDeletableIds());
    if (event.checked) {
      // Select all deletable messages
      deletable.forEach((msg) => selected.add(msg.idGNetMessage));
    } else {
      // Deselect all deletable messages
      deletable.forEach((msg) => selected.delete(msg.idGNetMessage));
    }
    this.selectedDeletableIds.set(selected);
    // Update menu items to reflect selection state
    this.setMenuItemsToActivePanel();
  }

  /**
   * Checks if there are any messages selected for deletion.
   */
  canDeleteSelected(): boolean {
    return this.canAdministerGNet && this.selectedDeletableIds().size > 0;
  }

  /**
   * Deletes all selected messages.
   * Emits ProcessedActionData with idGNet so parent can reload only affected messages.
   */
  deleteSelected(): void {
    if (!this.canDeleteSelected()) {
      return;
    }
    const idsToDelete = Array.from(this.selectedDeletableIds());
    // Get idGNet from the first message (all messages in this component belong to the same GTNet)
    const idGNet = this.gnetMessages()?.[0]?.idGNet;
    this.gnetService.deleteMessageBatch(idsToDelete).subscribe({
      next: () => {
        this.selectedDeletableIds.set(new Set());
        this.dataChanged.emit(new ProcessedActionData(ProcessedAction.DELETED, idGNet));
      }
    });
  }

  /**
   * Clears the selection of deletable messages.
   * Called from parent component when messages are reloaded.
   */
  clearSelection(): void {
    this.selectedDeletableIds.set(new Set());
    this.setMenuItemsToActivePanel();
  }
}
