import { requireInitialized } from '../../helper/required-state';
import type { PanelClickEvent } from '../../mainmenubar/component/iglobal.menu.attach';
import { afterNextRender, Component, computed, signal, viewChildren, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

import { FormsModule } from '@angular/forms';
import { TableCrudSupportMenu } from '../../datashowbase/table.crud.support.menu';
import { GNet, GNetWithMessages } from '../model/gnet';
import { GNetMessage, GTNetMessageCodeType, MsgCallParam, SendReceivedType } from '../model/gnet.message';
import { GNetService } from '../service/gnet.service';
import { MenuItem } from '@openng/optimus-ui/api';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import { TranslateModule } from '@ngx-translate/core';
import { DataType } from '../../dynamic-form/models/data.type';
import { ColumnConfig } from '../../datashowbase/column.config';
import { HelpIds } from '../../help/help.ids';
import { GNetMessageTreeTableComponent } from './gnet-message-treetable.component';
import { combineLatest } from 'rxjs';
import { GNetMessageService } from '../service/gnet.message.service';
import { GNetProtocolService } from '../service/gnet.protocol.service';
import { ClassDescriptorInputAndShow } from '../../dynamicfield/field.descriptor.input.and.show';
import { BaseSettings } from '../../base.settings';
import { ContextMenuModule } from '@openng/optimus-ui/contextmenu';
import { TooltipModule } from '@openng/optimus-ui/tooltip';
import { GNetMessageEditComponent } from './gnet-message-edit.component';
import { ConfigurableTableComponent } from '../../datashowbase/configurable-table.component';
import { ProcessedAction } from '../../types/processed.action';
import { ProcessedActionData } from '../../types/processed.action.data';

/**
 * Component for displaying admin-only messages in a dedicated tab.
 * Shows GTNet domains in read-only mode with expandable admin messages.
 * Messages are filtered to only show visibility=ADMIN_ONLY.
 */
@Component({
  selector: 'gnet-admin-messages',
  imports: [
    FormsModule,
    TranslateModule,
    ConfigurableTableComponent,
    ContextMenuModule,
    TooltipModule,
    GNetMessageEditComponent,
    GNetMessageTreeTableComponent
  ],
  template: `
    <configurable-table
      [data]="filteredGNetList()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      [dataKey]="'idGNet'"
      [selectionMode]="'multiple'"
      [(selection)]="selectedEntities"
      [contextMenuItems]="contextMenuItems()"
      [showContextMenu]="isUserAdmin"
      [containerClass]="{
        'data-container-full': true,
        'active-border': isActivated(),
        'passiv-border': !isActivated()
      }"
      [expandable]="true"
      [expandedRowTemplate]="expandedRow"
      [canExpandFn]="canExpand"
      [ownerHighlightFn]="isMyEntry"
      [valueGetterFn]="valueGetter"
      [contextMenuAppendTo]="'body'"
      (componentClick)="onComponentClick($event)"
      (rowExpand)="onRowExpand($event)">
      <h4 caption>{{ 'GT_NET_ADMIN_MESSAGES' | translate }}</h4>
    </configurable-table>

    <ng-template #expandedRow let-row>
      @if (gnetMessageMap()[row.idGNet]?.length) {
        <gnet-message-treetable
          [gnetMessages]="gnetMessageMap()[row.idGNet]"
          [incomingPendingIds]="getIncomingPendingIds(row.idGNet)"
          [outgoingPendingIds]="getOutgoingPendingIds(row.idGNet)"
          [formDefinitions]="formDefinitions"
          [showFilter]="false"
          (dataChanged)="onTreeTableDataChanged($event)" />
      } @else {
        <div style="padding: 1rem; text-align: center; color: var(--p-text-muted-color);">
          {{ 'NO_DATA_FOUND' | translate }}
        </div>
      }
    </ng-template>

    @if (visibleDialogMsg()) {
      <gnet-message-edit
        [visibleDialog]="visibleDialogMsg()"
        [msgCallParam]="msgCallParam"
        (closeDialog)="handleCloseDialogMsg($event)" />
    }
  `,
  providers: [DialogService]
})
export class GNetAdminMessagesComponent extends TableCrudSupportMenu<GNet> {
  private gnetService: GNetService = inject(GNetService);
  private gnetMessageService: GNetMessageService = inject(GNetMessageService);
  private gnetProtocolService: GNetProtocolService = inject(GNetProtocolService);

  readonly messageTreeTables = viewChildren(GNetMessageTreeTableComponent);

  private readonly domainRemoteName = 'domainRemoteName';
  readonly gnetMyEntryId = signal<number | null>(null);
  /** Selected entities for multi-select checkbox mode */
  readonly selectedEntities = signal<GNet[]>([]);
  /**
   * The peers an admin message can go to: every entry except the own one with a completed handshake (both tokens
   * present, not merely a configuration row).
   */
  readonly filteredGNetList = computed(() =>
    this.entityList().filter((gnet) => gnet.idGNet !== this.gnetMyEntryId() && !!gnet.gnetConfig?.authorizedRemoteEntry)
  );
  /** Message count per idGNet from admin message counts */
  gnetMessageCountMap: { [key: number]: number } = {};
  /** Admin messages per idGNet of the expanded rows; every change publishes a new map */
  readonly gnetMessageMap = signal<{ [key: number]: GNetMessage[] }>({});
  outgoingPendingReplies: { [key: number]: number[] } = {};
  incomingPendingReplies: { [key: number]: number[] } = {};
  private initializedFormDefinitions?: { [type: string]: ClassDescriptorInputAndShow };

  get formDefinitions(): { [type: string]: ClassDescriptorInputAndShow } {
    return requireInitialized(this.initializedFormDefinitions, 'GNetAdminMessagesComponent.formDefinitions');
  }

  set formDefinitions(value: { [type: string]: ClassDescriptorInputAndShow }) {
    this.initializedFormDefinitions = value;
  }
  readonly visibleDialogMsg = signal(false);
  private initializedMsgCallParam?: MsgCallParam;

  get msgCallParam(): MsgCallParam {
    return requireInitialized(this.initializedMsgCallParam, 'GNetAdminMessagesComponent.msgCallParam');
  }

  set msgCallParam(value: MsgCallParam) {
    this.initializedMsgCallParam = value;
  }

  /** Only rows with admin messages have something to expand */
  readonly canExpand = (row: GNet): boolean => row.idGNet != null && (this.gnetMessageCountMap[row.idGNet] ?? 0) > 0;

  /** Highlights the own entry */
  readonly isMyEntry = (row: GNet, field: ColumnConfig): boolean => row.idGNet === this.gnetMyEntryId();
  /** All admin messages loaded from backend */
  private allAdminMessages: GNetMessage[] = [];
  /** Whether current user has admin role (only admins can send admin messages) */
  protected isUserAdmin: boolean;

  constructor() {
    // No CRUD options - this is a read-only view for GTNet entities
    super(BaseSettings.G_NET, inject(GNetService), []);

    this.isUserAdmin = this.gps.hasRole(BaseSettings.ROLE_ADMIN);

    this.addColumnFeqH(DataType.String, this.domainRemoteName, true, false, {
      width: 200,
      templateName: 'owner'
    });
    this.addColumnFeqH(DataType.String, 'timeZone', true, false, {
      width: 120
    });
    this.addColumn(DataType.NumericInteger, 'adminMessageCount', 'GT_NET_ADMIN_MESSAGE_COUNT', true, false, {
      fieldValueFN: this.getAdminMessageCount.bind(this)
    });
    this.addColumnFeqH(DataType.NumericInteger, 'toBeAnswered', true, false, {
      fieldValueFN: this.getToBeAnsweredCount.bind(this)
    });
    this.addColumnFeqH(DataType.Numeric, 'answerExpected', true, false, {
      fieldValueFN: this.getAnswerExpectedCount.bind(this)
    });
    this.multiSortMeta.push({ field: this.domainRemoteName, order: 1 });
    this.prepareTableAndTranslate();
  }

  override prepareCallParam(entity: GNet | null): void {
    // No edit dialog for this read-only view
  }

  protected override readData(): void {
    // The protocol comes first because calculatePendingReplies() below asks it which codes expect an answer.
    const observable = [
      this.gnetProtocolService.load(),
      this.gnetService.getAllGNetsWithMessages(),
      this.gnetMessageService.getAdminMessages(),
      this.gnetMessageService.getAdminMessageCounts(),
      ...(!this.initializedFormDefinitions ? [this.gnetMessageService.getAllFormDefinitionsWithClass()] : [])
    ];

    combineLatest(observable)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((data) => {
        const gnetWithMessages = <GNetWithMessages>data[1];
        this.allAdminMessages = <GNetMessage[]>data[2];
        this.gnetMessageCountMap = <{ [key: number]: number }>data[3];
        this.initializedFormDefinitions ??= <{ [type: string]: ClassDescriptorInputAndShow }>data[4];

        // Calculate pending replies from admin messages only
        this.calculatePendingReplies();

        this.createTranslatedValueStoreAndFilterField(gnetWithMessages.gnetList);

        // Re-populate messages for previously expanded rows
        const gnetMessageMap: { [key: number]: GNetMessage[] } = {};
        Object.keys(this.gnetMessageMap()).forEach((key) => {
          const idGNet = Number(key);
          const messages = this.allAdminMessages.filter((msg) => msg.idGNet === idGNet);
          if (messages.length > 0) {
            gnetMessageMap[idGNet] = messages;
          }
        });
        this.gnetMessageMap.set(gnetMessageMap);

        this.gnetMyEntryId.set(gnetWithMessages.gnetMyEntryId);
        // Show all GTNet domains so admins can send messages to any of them
        this.entityList.set(gnetWithMessages.gnetList);
        this.prepareTableAndTranslate();
      });
  }

  /**
   * Calculates pending replies from admin messages grouped by idGNet.
   * For admin messages, any incoming message (root or reply) that hasn't been replied to
   * is considered pending, allowing ongoing back-and-forth conversations.
   */
  private calculatePendingReplies(): void {
    this.incomingPendingReplies = {};
    this.outgoingPendingReplies = {};

    // Build a set of message IDs that have been replied to
    const repliedToIds = new Set<number>();
    this.allAdminMessages.forEach((msg) => {
      if (msg.replyTo != null) {
        repliedToIds.add(msg.replyTo);
      }
    });

    this.allAdminMessages.forEach((msg) => {
      // Check if this message type supports replies
      if (msg.idGNetMessage == null) return;
      const validResponses = this.gnetProtocolService.getValidResponseCodes(msg.messageCode);
      if (validResponses.length === 0) {
        return;
      }
      // Skip if already replied to
      if (repliedToIds.has(msg.idGNetMessage)) {
        return;
      }
      const idGNet = msg.idGNet;
      if (idGNet == null) return;
      const isReceived =
        msg.sendRecv === 'RECEIVED' || msg.sendRecv === 'RECEIVE' || msg.sendRecv === SendReceivedType.RECEIVE;
      if (isReceived) {
        // Incoming message I need to answer (can be root or reply)
        this.incomingPendingReplies[idGNet] ??= [];
        this.incomingPendingReplies[idGNet].push(msg.idGNetMessage);
      } else {
        // Outgoing message awaiting response (can be root or reply)
        this.outgoingPendingReplies[idGNet] ??= [];
        this.outgoingPendingReplies[idGNet].push(msg.idGNetMessage);
      }
    });
  }

  override onComponentClick(event: PanelClickEvent): void {
    if (!event[GNetMessageTreeTableComponent.consumedGT]) {
      this.resetMenu(this.selectedEntities()[0] ?? null);
    }
  }

  protected override getEditMenuItems(entity: GNet | null): MenuItem[] {
    const menuItems: MenuItem[] = [];
    // Only admins can send admin messages
    if (this.isUserAdmin) {
      menuItems.push({
        label: 'GT_NET_ADMIN_MESSAGE_SEND',
        command: (e) => this.sendAdminMsg(),
        disabled: this.selectedEntities().length === 0
      });
    }
    return menuItems;
  }

  private sendAdminMsg(): void {
    if (!this.isUserAdmin) {
      return;
    }
    const targetIds = this.selectedEntities()
      .map((e) => e.idGNet)
      .filter((id): id is number => id != null);
    if (targetIds.length === 0) return;
    this.msgCallParam = new MsgCallParam(this.formDefinitions, null, null, null, false, null, null);
    this.msgCallParam.targetIds = targetIds;
    this.msgCallParam.preselectedMessageCode = GTNetMessageCodeType.GT_NET_ADMIN_MESSAGE_SEL_C;
    this.visibleDialogMsg.set(true);
  }

  public override getHelpContextId(): string {
    return HelpIds.HELP_GT_NET_ADMIN_MGS;
  }

  handleCloseDialogMsg(processedActionData: ProcessedActionData): void {
    this.visibleDialogMsg.set(false);
    if (processedActionData.action !== ProcessedAction.NO_CHANGE) {
      this.readData();
    }
  }

  /**
   * Handles row expansion event - takes the admin messages of this GTNet from the data loaded with the table.
   */
  onRowExpand(event: { data: GNet }): void {
    const idGNet = event.data.idGNet;
    if (idGNet == null) return;
    const hasMessages = (this.gnetMessageCountMap[idGNet] ?? 0) > 0;
    if (hasMessages && !this.gnetMessageMap()[idGNet]) {
      this.gnetMessageMap.update((map) => ({
        ...map,
        [idGNet]: this.allAdminMessages.filter((msg) => msg.idGNet === idGNet)
      }));
      this.clearTreeTableSelection();
    }
  }

  /**
   * Clears the selection in all message tree table components once the expanded row is rendered.
   */
  private clearTreeTableSelection(): void {
    afterNextRender(() => this.messageTreeTables()?.forEach((treeTable) => treeTable.clearSelection()), {
      injector: this.injector
    });
  }

  protected override hasRightsForUpdateEntity(row: GNet): boolean {
    return false; // Read-only view
  }

  /** Returns admin message count for this GTNet */
  getAdminMessageCount(dataobject: GNet, field: ColumnConfig, valueField: any): number {
    return dataobject.idGNet == null ? 0 : (this.gnetMessageCountMap[dataobject.idGNet] ?? 0);
  }

  /** Returns count of incoming pending replies (requests I need to answer) */
  getToBeAnsweredCount(dataobject: GNet, field: ColumnConfig, valueField: any): number {
    return dataobject.idGNet == null ? 0 : (this.incomingPendingReplies?.[dataobject.idGNet]?.length ?? 0);
  }

  /** Returns count of outgoing pending replies (requests awaiting response) */
  getAnswerExpectedCount(dataobject: GNet, field: ColumnConfig, valueField: any): number {
    return dataobject.idGNet == null ? 0 : (this.outgoingPendingReplies?.[dataobject.idGNet]?.length ?? 0);
  }

  /** Returns set of incoming pending message IDs (requests I need to answer) */
  getIncomingPendingIds(idGNet: number | undefined): Set<number> {
    return new Set(idGNet == null ? [] : (this.incomingPendingReplies?.[idGNet] ?? []));
  }

  /** Returns set of outgoing pending message IDs (requests awaiting response) */
  getOutgoingPendingIds(idGNet: number | undefined): Set<number> {
    return new Set(idGNet == null ? [] : (this.outgoingPendingReplies?.[idGNet] ?? []));
  }

  /** Handle data changes from the tree table (e.g., reply sent, batch deletion) */
  onTreeTableDataChanged(processedActionData: ProcessedActionData): void {
    if (processedActionData.action !== ProcessedAction.NO_CHANGE) {
      this.readData();
    }
  }
}
