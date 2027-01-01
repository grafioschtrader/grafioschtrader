import { requireInitialized } from '../../helper/required-state';
import type { PanelClickEvent } from '../../mainmenubar/component/iglobal.menu.attach';
import { afterNextRender, Component, signal, viewChildren, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';

import { FormsModule } from '@angular/forms';
import { Observable, of } from 'rxjs';
import { TableCrudSupportMenu, CrudMenuOptions } from '../../datashowbase/table.crud.support.menu';
import {
  AcceptRequestTypes,
  ExchangeKindTypeInfo,
  GNet,
  GNetCallParam,
  GNetMaintenanceWindow,
  GNetWithMessages
} from '../model/gnet';
import { GNetMessage, MsgCallParam } from '../model/gnet.message';
import { GNetService } from '../service/gnet.service';
import { MenuItem } from '@openng/optimus-ui/api';
import { InfoLevelType } from '../../message/info.leve.type';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import { TranslateModule } from '@ngx-translate/core';
import { GlobalparameterService } from '../../services/globalparameter.service';
import { DataType } from '../../dynamic-form/models/data.type';
import { ColumnConfig, TranslateValue } from '../../datashowbase/column.config';
import { HelpIds } from '../../help/help.ids';
import { GNetExpandedComponent } from './gnet-expanded.component';
import { GNetMessageTreeTableComponent } from './gnet-message-treetable.component';
import { combineLatest } from 'rxjs';
import { GNetMessageService } from '../service/gnet.message.service';
import { ClassDescriptorInputAndShow } from '../../dynamicfield/field.descriptor.input.and.show';
import { BaseSettings } from '../../base.settings';
import { ContextMenuModule } from '@openng/optimus-ui/contextmenu';
import { TooltipModule } from '@openng/optimus-ui/tooltip';
import { GNetEditComponent } from './gnet-edit.component';
import { GNetConfigEditComponent } from './gnet-config-edit.component';
import { GNetMessageEditComponent } from './gnet-message-edit.component';
import { GNetConfigService } from '../service/gnet.config.service';
import { ConfigurableTableComponent } from '../../datashowbase/configurable-table.component';
import { ProcessedAction } from '../../types/processed.action';
import { ProcessedActionData } from '../../types/processed.action.data';
import { GlobalSessionNames } from '../../global.session.names';
import { TranslateHelper } from '../../helper/translate.helper';
import { UploadFileDialogComponent } from '../../generaldialog/component/upload-file-dialog.component';
import { FileUploadParam, UploadServiceFunction } from '../../generaldialog/model/file.upload.param';
import saveAs from '../../filesaver/filesaver';
import { GNetMessageAttemptView } from '../model/gnet-message-attempt';

@Component({
  imports: [
    FormsModule,
    TranslateModule,
    ConfigurableTableComponent,
    ContextMenuModule,
    TooltipModule,
    GNetEditComponent,
    GNetConfigEditComponent,
    GNetMessageEditComponent,
    GNetExpandedComponent,
    UploadFileDialogComponent
  ],
  template: `
    <configurable-table
      [data]="entityList()"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      [dataKey]="'idGNet'"
      [(selection)]="selectedEntity"
      [contextMenuItems]="contextMenuItems()"
      [showContextMenu]="canAdministerGNet"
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
      [multiSortMeta]="multiSortMeta"
      [customSortFn]="customSorter"
      [contextMenuAppendTo]="'body'"
      (componentClick)="onComponentClick($event)"
      (rowExpand)="onRowExpand($event)"
      (rowCollapse)="onRowCollapse($event)">
      <h4 caption>
        {{ 'GT_NET_NET_AND_MESSAGE' | translate }}
        @if (!gnetMyEntryId()) {
          <div>
            <span class="gt-loss" style="font-size: 80%">{{ 'GT_NET_COMM_REQUIREMENT' | translate }}</span>
          </div>
        } @else if (entityList().length === 1) {
          <div>
            <span style="color: var(--gt-accent-text-color); font-size: 80%">{{
              'GT_NET_COMM_REQUIREMENT_REMOTE' | translate
            }}</span>
          </div>
        }
      </h4>

      <!-- The peer asked to start over and was refused because we still hold its token. It cannot tell us any other
           way, so the marker is the message: clicking it allows the new handshake, exactly as the context menu does. -->
      <ng-template #svgIconCell let-row let-field="field" let-value="value">
        @if (value) {
          <button
            type="button"
            class="reconnect-flag"
            [disabled]="!canAdministerGNet"
            [pTooltip]="'GT_NET_RECONNECT_REQUESTED_TOOLTIP' | translate: { date: value }"
            tooltipPosition="top"
            (click)="resetHandshake(row)">
            <i class="pi pi-arrow-right-arrow-left gt-icon" aria-hidden="true"></i>
          </button>
        }
      </ng-template>
    </configurable-table>

    <ng-template #expandedRow let-row>
      <gnet-expanded
        [gnet]="row"
        [exchangeKindTypes]="exchangeKindTypes"
        [gnetMessages]="gnetMessageMap()[row.idGNet]"
        [maintenanceWindows]="gnetMaintenanceWindowMap()[row.idGNet]"
        [messageAttempts]="gnetMessageAttemptMap()[row.idGNet]"
        [messageCount]="gnetMessageCountMap()[row.idGNet] ?? 0"
        [maintenanceWindowCount]="gnetMaintenanceWindowCountMap()[row.idGNet] ?? 0"
        [messageAttemptCount]="gnetMessageAttemptCountMap()[row.idGNet] ?? 0"
        [canAdministerGNet]="canAdministerGNet"
        [incomingPendingIds]="getIncomingPendingIds(row.idGNet)"
        [outgoingPendingIds]="getOutgoingPendingIds(row.idGNet)"
        [formDefinitions]="formDefinitions"
        [loading]="loadingMessageIds().has(row.idGNet)"
        [openPanels]="getOpenPanels(row.idGNet)"
        (openPanelsChange)="openPanelsMap[row.idGNet] = $event"
        (configEntityDataChanged)="onConfigEntityDataChanged($event)"
        (messageDataChanged)="onTreeTableDataChanged($event)" />
    </ng-template>

    @if (visibleDialog()) {
      <gnet-edit [visibleDialog]="visibleDialog()" [callParam]="callParam" (closeDialog)="handleCloseDialog($event)" />
    }
    @if (visibleDialogConfig()) {
      @if (selectedEntity()?.gnetConfig; as config) {
        <gnet-config-edit
          [visibleDialog]="visibleDialogConfig()"
          [gnetConfig]="config"
          (closeDialog)="handleCloseDialogConfig($event)" />
      }
    }
    @if (visibleDialogMsg()) {
      <gnet-message-edit
        [visibleDialog]="visibleDialogMsg()"
        [msgCallParam]="msgCallParam"
        (closeDialog)="handleCloseDialogMsg($event)" />
    }
    @if (visibleUploadDialog()) {
      <upload-file-dialog
        [visibleDialog]="visibleUploadDialog()"
        [fileUploadParam]="fileUploadParam"
        (closeDialog)="handleCloseUploadDialog($event)" />
    }
  `,
  styles: [
    `
      /* The marker has to be found without being hunted for: it is the only warm colour in a table of ticks and
         numbers, and it is a button because pressing it is the whole point. */
      .reconnect-flag {
        display: inline-flex;
        align-items: center;
        justify-content: center;
        width: 1.6rem;
        height: 1.6rem;
        padding: 0;
        border: 1px solid var(--gt-warning-color);
        border-radius: 50%;
        background: color-mix(in srgb, var(--gt-warning-color) 12%, transparent);
        color: var(--gt-warning-color);
        cursor: pointer;
        font-size: 0.85rem;
        line-height: 1;
      }
      .reconnect-flag:hover:not(:disabled) {
        background: var(--gt-warning-color);
        color: var(--p-content-background);
      }
      .reconnect-flag:disabled {
        cursor: default;
        opacity: 0.6;
      }
      @media (prefers-reduced-motion: no-preference) {
        .reconnect-flag {
          transition:
            background-color 120ms ease,
            color 120ms ease;
        }
      }
    `
  ],
  providers: [DialogService, GNetConfigService]
})
export class GNetSetupTableComponent extends TableCrudSupportMenu<GNet> {
  private gnetService: GNetService = inject(GNetService);
  private gnetMessageService: GNetMessageService = inject(GNetMessageService);

  readonly expandedRows = viewChildren(GNetExpandedComponent);

  minDate: Date = new Date(
    sessionStorage.getItem(GlobalSessionNames.OLDEST_TRADING_DAY) ?? BaseSettings.OLDEST_TRADING_DAY_FALLBACK
  );
  maxDate: Date = new Date('2099-12-31');
  private readonly domainRemoteName = 'domainRemoteName';
  /** Translated label of the id in the domain tooltip; resolved on first use, when the bundle is loaded. */
  private idLabel?: string;
  /** Every write on GTNet belongs to an administrator, so a non-administrator gets no context menu at all. */
  protected readonly canAdministerGNet: boolean;
  private initializedCallParam?: GNetCallParam;

  get callParam(): GNetCallParam {
    return requireInitialized(this.initializedCallParam, 'GNetSetupTableComponent.callParam');
  }

  set callParam(value: GNetCallParam) {
    this.initializedCallParam = value;
  }
  readonly gnetMyEntryId = signal<number | null>(null);
  /** Message count per idGNet - used to determine if expander should show */
  readonly gnetMessageCountMap = signal<{ [key: number]: number }>({});
  /** Cache for loaded messages (lazy loaded when row is expanded); every change publishes a new map */
  readonly gnetMessageMap = signal<{ [key: number]: GNetMessage[] }>({});
  /** Set of idGNet values for which messages have been loaded */
  private readonly loadedMessageIds = new Set<number>();
  /** idGNet values currently being loaded; every change publishes a new set */
  readonly loadingMessageIds = signal<ReadonlySet<number>>(new Set());
  /**
   * idGNet of the rows the user has expanded. The table keeps such a row expanded across a reload, but does not fire
   * rowExpand again, so the lazily loaded panels are refilled from this set.
   */
  private readonly expandedGNetIds = new Set<number>();
  /** Open accordion panels per expanded row, so that a reload, which recreates the row content, keeps them open. */
  openPanelsMap: { [key: number]: string[] } = {};
  private static readonly NO_OPEN_PANELS: string[] = [];
  /** Announced maintenance window count per idGNet - drives the panel header before the windows are loaded */
  readonly gnetMaintenanceWindowCountMap = signal<{ [key: number]: number }>({});
  /** Cache for loaded maintenance windows (lazy loaded when a row is expanded) */
  readonly gnetMaintenanceWindowMap = signal<{ [key: number]: GNetMaintenanceWindow[] }>({});
  /** Administrator-only attempt count per source idGNet. */
  readonly gnetMessageAttemptCountMap = signal<{ [key: number]: number }>({});
  /** Cache for lazily loaded per-target delivery outcomes. */
  readonly gnetMessageAttemptMap = signal<{ [key: number]: GNetMessageAttemptView[] }>({});
  outgoingPendingReplies?: { [key: number]: number[] };
  incomingPendingReplies?: { [key: number]: number[] };
  idOpenDiscontinuedMessage: number | null = null;
  idOpenMaintenanceMessage: number | null = null;
  exchangeKindTypes: ExchangeKindTypeInfo[] = [];
  private dynamicKindFields: ColumnConfig[] = [];
  private initializedFormDefinitions?: { [type: string]: ClassDescriptorInputAndShow };

  get formDefinitions(): { [type: string]: ClassDescriptorInputAndShow } {
    return requireInitialized(this.initializedFormDefinitions, 'GNetSetupTableComponent.formDefinitions');
  }

  set formDefinitions(value: { [type: string]: ClassDescriptorInputAndShow }) {
    this.initializedFormDefinitions = value;
  }
  readonly visibleDialogMsg = signal(false);
  readonly visibleDialogConfig = signal(false);
  readonly visibleUploadDialog = signal(false);
  private initializedFileUploadParam?: FileUploadParam;

  get fileUploadParam(): FileUploadParam {
    return requireInitialized(this.initializedFileUploadParam, 'GNetSetupTableComponent.fileUploadParam');
  }

  set fileUploadParam(value: FileUploadParam) {
    this.initializedFileUploadParam = value;
  }
  private initializedMsgCallParam?: MsgCallParam;

  get msgCallParam(): MsgCallParam {
    return requireInitialized(this.initializedMsgCallParam, 'GNetSetupTableComponent.msgCallParam');
  }

  set msgCallParam(value: MsgCallParam) {
    this.initializedMsgCallParam = value;
  }

  /** A row expands when it has messages, maintenance windows, delivery attempts or an entity configuration */
  readonly canExpand = (row: GNet): boolean => {
    if (row.idGNet == null) return false;
    const hasMessages = (this.gnetMessageCountMap()[row.idGNet] ?? 0) > 0;
    const hasWindows = (this.gnetMaintenanceWindowCountMap()[row.idGNet] ?? 0) > 0;
    const hasAttempts = (this.gnetMessageAttemptCountMap()[row.idGNet] ?? 0) > 0;
    return hasMessages || hasWindows || hasAttempts || this.hasConfigEntity(row);
  };

  /** Highlights the own entry */
  readonly isMyEntry = (row: GNet, field: ColumnConfig | null): boolean => row.idGNet === this.gnetMyEntryId();

  constructor() {
    super(
      BaseSettings.G_NET,
      inject(GNetService),
      inject(GlobalparameterService).hasRole(BaseSettings.ROLE_ADMIN)
        ? [CrudMenuOptions.Allow_Create, CrudMenuOptions.Allow_Edit, CrudMenuOptions.Allow_Delete]
        : []
    );

    this.canAdministerGNet = this.gps.hasRole(BaseSettings.ROLE_ADMIN);

    this.addColumnFeqH(DataType.String, this.domainRemoteName, true, false, {
      width: 200,
      templateName: 'owner',
      cellTooltipFN: this.getDomainTooltip.bind(this)
    });
    this.addColumnFeqH(DataType.String, 'timeZone', true, false, {
      width: 120
    });
    this.addColumnFeqH(DataType.Boolean, 'spreadCapability', true, false, {
      templateName: 'check',
      width: 30
    });
    this.addColumnFeqH(DataType.NumericInteger, 'dailyRequestLimit', true, false);
    this.addColumnFeqH(DataType.String, 'serverOnline', true, false, {
      translateValues: TranslateValue.NORMAL
    });
    this.addColumnFeqH(DataType.Boolean, 'serverBusy', true, false, {
      templateName: 'check'
    });
    this.addColumnFeqH(DataType.Boolean, 'allowServerCreation', true, false, {
      templateName: 'check'
    });
    this.addColumnFeqH(DataType.Boolean, 'authorized', true, false, {
      templateName: 'check',
      fieldValueFN: this.isAuthorizedRemote.bind(this)
    });
    this.addColumn(
      DataType.DateTimeNumeric,
      'gnetConfig.reconnectRequestedTime',
      'GT_NET_RECONNECT_REQUESTED',
      true,
      false,
      { templateName: 'svgIcon', width: 70 }
    );
    this.addColumnFeqH(DataType.NumericInteger, 'connectionTimeout', true, false, {
      fieldValueFN: this.getConnectionTimeout.bind(this)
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
    this.callParam = {
      gnet: entity,
      isMyEntry: this.entityList().length === 0 || (!!entity && this.isMyEntry(entity, null)),
      exchangeKindTypes: this.exchangeKindTypes
    };
  }

  protected override readData(): void {
    const observable = [
      this.gnetService.getAllGNetsWithMessages(),
      ...(!this.initializedFormDefinitions ? [this.gnetMessageService.getAllFormDefinitionsWithClass()] : [])
    ];

    combineLatest(observable)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((data) => {
        const response = <GNetWithMessages>data[0];
        const gnetList = response.gnetList;
        this.exchangeKindTypes = response.exchangeKindTypes || [];
        this.addSyncableKindColumns();
        this.mapGNetEntityToGNet(gnetList);
        this.gnetMyEntryId.set(response.gnetMyEntryId);
        this.idOpenDiscontinuedMessage = response.idOpenDiscontinuedMessage;
        this.idOpenMaintenanceMessage = response.idOpenMaintenanceMessage;
        this.createTranslatedValueStoreAndFilterField(gnetList);
        this.gnetMessageCountMap.set(response.gnetMessageCountMap || {});
        this.gnetMaintenanceWindowCountMap.set(response.gnetMaintenanceWindowCountMap || {});
        this.gnetMessageAttemptCountMap.set(response.gnetMessageAttemptCountMap || {});
        // Clear message cache on data refresh
        this.gnetMessageMap.set({});
        this.gnetMaintenanceWindowMap.set({});
        this.gnetMessageAttemptMap.set({});
        this.loadedMessageIds.clear();
        this.loadingMessageIds.set(new Set());
        this.outgoingPendingReplies = response.outgoingPendingReplies;
        this.incomingPendingReplies = response.incomingPendingReplies;
        this.initializedFormDefinitions ??= <{ [type: string]: ClassDescriptorInputAndShow }>data[1];
        this.entityList.set(gnetList);
        this.refreshSelectedEntity();
        this.prepareTableAndTranslate();
        this.reloadExpandedRows();
      });
  }

  /**
   * Refills the panels of the rows that are still expanded after the cache was cleared by a reload. Rows of a peer that
   * no longer exists are forgotten.
   */
  private reloadExpandedRows(): void {
    for (const idGNet of Array.from(this.expandedGNetIds)) {
      if (this.entityList().some((gnet) => gnet.idGNet === idGNet)) {
        this.loadExpandedRowData(idGNet);
      } else {
        this.expandedGNetIds.delete(idGNet);
        delete this.openPanelsMap[idGNet];
      }
    }
  }

  /**
   * Returns the open accordion panels of an expanded row.
   *
   * @param idGNet the peer of the row
   * @returns the values of the open panels, a shared empty array when none is open
   */
  getOpenPanels(idGNet: number): string[] {
    return this.openPanelsMap[idGNet] ?? GNetSetupTableComponent.NO_OPEN_PANELS;
  }

  override onComponentClick(event: PanelClickEvent): void {
    if (!event[GNetMessageTreeTableComponent.consumedGT]) {
      this.resetMenu(this.selectedEntity());
    }
  }

  private addSyncableKindColumns(): void {
    this.dynamicKindFields.forEach((f) => {
      const idx = this.fields.indexOf(f);
      if (idx >= 0) {
        this.fields.splice(idx, 1);
      }
    });
    this.dynamicKindFields = [];
    for (const kind of this.exchangeKindTypes.filter((k) => k.syncable)) {
      this.dynamicKindFields.push(
        this.addColumn(DataType.String, `accept_${kind.name}`, 'ACCEPT_REQUEST', true, false, {
          translateValues: TranslateValue.NORMAL,
          headerGroupKey: kind.name
        }),
        this.addColumn(DataType.String, `serverState_${kind.name}`, 'SERVER_STATE', true, false, {
          translateValues: TranslateValue.NORMAL,
          headerGroupKey: kind.name
        }),
        this.addColumn(DataType.NumericInteger, `maxLimit_${kind.name}`, 'GT_NET_MAX_LIMIT', true, false, {
          headerGroupKey: kind.name
        })
      );
    }
  }

  private mapGNetEntityToGNet(gnetList: GNet[]): void {
    const syncableKinds = this.exchangeKindTypes.filter((k) => k.syncable);
    const syncableValues = new Set(syncableKinds.map((k) => k.value));
    gnetList.forEach((gnet) =>
      gnet.gnetEntities.forEach((e) => {
        const kindValue = typeof e.entityKind === 'number' ? e.entityKind : Number(e.entityKind);
        if (!syncableValues.has(kindValue)) {
          return;
        }
        const kindName = this.exchangeKindTypes.find((k) => k.value === kindValue)?.name ?? String(kindValue);
        const acceptRequestName =
          typeof e.acceptRequest === 'number' ? AcceptRequestTypes[e.acceptRequest] : e.acceptRequest;
        Object.assign(gnet, {
          [`accept_${kindName}`]: acceptRequestName,
          [`serverState_${kindName}`]: e.serverState,
          [`maxLimit_${kindName}`]: e.maxLimit
        });
      })
    );
  }

  isAuthorizedRemote(dataobject: any, field: ColumnConfig, valueField: any): boolean {
    return this.isAuthorizedRemoteEntry(dataobject);
  }

  protected override getEditMenuItems(entity: GNet | null): MenuItem[] {
    if (!this.gps.hasRole(BaseSettings.ROLE_ADMIN)) {
      return [];
    }
    const menuItems: MenuItem[] = super.getEditMenuItems(entity);
    menuItems.push({ separator: true });
    menuItems.push({
      label: 'GT_NET_CONFIG_EDIT' + BaseSettings.DIALOG_MENU_SUFFIX,
      command: (e) => this.editConfig(),
      disabled: !entity?.gnetConfig
    });
    menuItems.push({ separator: true });
    menuItems.push({
      label: 'GT_NET_MESSAGE_SEND',
      command: (e) => this.sendMsg(),
      disabled: !this.canSendMessage()
    });
    menuItems.push({ separator: true });
    menuItems.push({
      label: 'GT_NET_CHECK_STATUS_NOW',
      command: () => this.checkPeerStatusNow(),
      disabled: !entity || entity.idGNet === this.gnetMyEntryId()
    });
    menuItems.push({
      label: 'GT_NET_RESET_HANDSHAKE',
      command: () => this.resetHandshake(),
      disabled: !entity || entity.idGNet === this.gnetMyEntryId() || !entity.gnetConfig
    });
    return menuItems;
  }

  /**
   * Discards the tokens shared with a peer so that it may handshake again.
   *
   * A peer whose own copy of the tokens is gone - after a rebuilt database, a restored backup or a moved instance -
   * cannot repair the connection from its side: its first handshake arrives unauthenticated and is refused as long as
   * a token for it is on record here. Re-admitting it is a decision of this administrator, which is why it is
   * confirmed by name before anything is discarded.
   *
   * @param gnet the peer to re-admit; omitted when called from the context menu, which acts on the selected row
   */
  resetHandshake(gnet?: GNet): void {
    const peer = gnet ?? this.selectedEntity();
    if (!this.gps.hasRole(BaseSettings.ROLE_ADMIN) || !peer) {
      return;
    }
    const id = peer.idGNet;
    if (id == null) return;
    const domain = peer.domainRemoteName;
    this.confirmationService.confirm({
      header: this.translateService.instant('MSG_GENERAL_HEADER'),
      message: this.translateService.instant('GT_NET_RESET_HANDSHAKE_CONFIRM', { domain }),
      accept: () =>
        this.gnetService.resetHandshake(id).subscribe({
          next: () => {
            this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'GT_NET_RESET_HANDSHAKE_SUCCESS', {
              domain
            });
            this.resetMenu(null);
            this.readData();
          }
        })
    });
  }

  private checkPeerStatusNow(): void {
    if (!this.gps.hasRole(BaseSettings.ROLE_ADMIN)) {
      return;
    }
    const selected = this.selectedEntity();
    if (!selected) return;
    const id = selected.idGNet;
    if (id == null) return;
    this.gnetService.checkPeerStatus(id).subscribe({
      next: (updated) => {
        if (this.entityList().some((g) => g.idGNet === id)) {
          const gnetList = this.entityList().map((g) => (g.idGNet === id ? updated : g));
          this.mapGNetEntityToGNet(gnetList);
          this.createTranslatedValueStoreAndFilterField(gnetList);
          this.entityList.set(gnetList);
          this.refreshSelectedEntity();
          this.prepareTableAndTranslate();
        }
        this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'GT_NET_CHECK_STATUS_DONE');
      },
      error: () => this.messageToastService.showMessageI18n(InfoLevelType.ERROR, 'GT_NET_CHECK_STATUS_FAILED')
    });
  }

  /**
   * Checks if sending a message is possible:
   * - Own entry selected or no selection: broadcast mode (own status announcements)
   * - Remote peer selected: single-target mode
   */
  private canSendMessage(): boolean {
    if (!this.gps.hasRole(BaseSettings.ROLE_ADMIN)) {
      return false;
    }
    if (!this.selectedEntity()) {
      return true;
    }
    // Both own entry (broadcast) and remote peers (single-target) can receive messages
    return true;
  }

  /**
   * Checks if at least one remote GTNet entry has been authorized (handshake completed with token exchange).
   * Authorization requires both tokenThis and tokenRemote to be present in gnetConfig.
   * Required for sending ALL broadcast messages.
   */
  private hasAuthorizedRemoteEntry(): boolean {
    return this.entityList().some((gnet) => this.isAuthorizedRemoteEntry(gnet));
  }

  private isAuthorizedRemoteEntry(gnet: GNet): boolean {
    return gnet.gnetConfig?.authorizedRemoteEntry ?? false;
  }

  private sendMsg(): void {
    if (!this.gps.hasRole(BaseSettings.ROLE_ADMIN)) {
      return;
    }
    // Broadcast mode: no selection OR own peer selected (broadcast codes describe own server status)
    const selected = this.selectedEntity();
    const isAllMessage = !selected || selected.idGNet === this.gnetMyEntryId();
    const idGNet = selected?.idGNet ?? null;
    this.msgCallParam = new MsgCallParam(
      this.formDefinitions,
      idGNet,
      null,
      null,
      isAllMessage,
      null,
      this.idOpenDiscontinuedMessage
    );
    // Exclude admin messages - they should only be sent from GNetAdminMessagesComponent
    this.msgCallParam.excludeAdminMessages = true;
    // Pass target peer and context for state-aware filtering
    this.msgCallParam.targetGNet = isAllMessage ? null : selected;
    this.msgCallParam.idOpenMaintenanceMessage = this.idOpenMaintenanceMessage;
    this.msgCallParam.exchangeKindTypes = this.exchangeKindTypes;
    this.visibleDialogMsg.set(true);
  }

  public override getHelpContextId(): string {
    return HelpIds.HELP_GT_NET_SETUP;
  }

  private editConfig(): void {
    if (this.gps.hasRole(BaseSettings.ROLE_ADMIN)) {
      this.visibleDialogConfig.set(true);
    }
  }

  handleCloseDialogConfig(processedActionData: ProcessedActionData): void {
    this.visibleDialogConfig.set(false);
    if (processedActionData.action !== ProcessedAction.NO_CHANGE) {
      this.readData();
    }
  }

  handleCloseDialogMsg(processedActionData: ProcessedActionData): void {
    this.visibleDialogMsg.set(false);
    if (processedActionData.action !== ProcessedAction.NO_CHANGE) {
      this.readData();
    }
  }

  /**
   * Handles row expansion event - lazy loads the messages and the maintenance windows if not already loaded. The
   * counts the accordion headers show come with the table data, so nothing is fetched only to answer whether a panel
   * holds anything.
   */
  onRowExpand(event: { data: GNet }): void {
    const id = event.data.idGNet;
    if (id == null) return;
    this.expandedGNetIds.add(id);
    this.loadExpandedRowData(id);
  }

  /**
   * Forgets a collapsed row, so that its panels start closed again when it is expanded the next time.
   */
  onRowCollapse(event: { data: GNet }): void {
    const id = event.data.idGNet;
    if (id == null) return;
    this.expandedGNetIds.delete(id);
    delete this.openPanelsMap[id];
  }

  /**
   * Loads the messages, maintenance windows and delivery attempts of an expanded row, unless they are already loaded
   * or being loaded.
   *
   * @param idGNet the peer of the expanded row
   */
  private loadExpandedRowData(idGNet: number): void {
    const hasMessages = (this.gnetMessageCountMap()[idGNet] ?? 0) > 0;
    const hasWindows = (this.gnetMaintenanceWindowCountMap()[idGNet] ?? 0) > 0;
    const hasAttempts = this.canAdministerGNet && (this.gnetMessageAttemptCountMap()[idGNet] ?? 0) > 0;

    // Only load if there is something to load and it is not already loaded or loading
    if (
      (hasMessages || hasWindows || hasAttempts) &&
      !this.loadedMessageIds.has(idGNet) &&
      !this.loadingMessageIds().has(idGNet)
    ) {
      this.setLoading(idGNet, true);
      combineLatest([
        hasMessages ? this.gnetService.getMessagesByIdGNet(idGNet) : of([]),
        hasWindows ? this.gnetService.getMaintenanceWindowsByIdGNet(idGNet) : of([]),
        hasAttempts ? this.gnetService.getMessageAttemptsByIdGNet(idGNet) : of([])
      ])
        .pipe(takeUntilDestroyed(this.destroyRef))
        .subscribe({
          next: ([messages, maintenanceWindows, messageAttempts]) => {
            this.gnetMessageMap.update((map) => ({ ...map, [idGNet]: messages }));
            this.gnetMaintenanceWindowMap.update((map) => ({ ...map, [idGNet]: maintenanceWindows }));
            this.gnetMessageAttemptMap.update((map) => ({ ...map, [idGNet]: messageAttempts }));
            this.loadedMessageIds.add(idGNet);
            this.setLoading(idGNet, false);
            // Clear selection in tree table after messages are loaded
            this.clearTreeTableSelection();
          },
          error: () => this.setLoading(idGNet, false)
        });
    }
  }

  /**
   * Marks the panels of an expanded row as loading or loaded.
   *
   * @param idGNet the peer of the row
   * @param loading true while its panels are being fetched
   */
  private setLoading(idGNet: number, loading: boolean): void {
    this.loadingMessageIds.update((ids) => {
      const next = new Set(ids);
      loading ? next.add(idGNet) : next.delete(idGNet);
      return next;
    });
  }

  /**
   * Clears the selection in all message tree table components once the refilled rows are rendered.
   */
  private clearTreeTableSelection(): void {
    afterNextRender(() => this.expandedRows()?.forEach((expandedRow) => expandedRow.clearMessageSelection()), {
      injector: this.injector
    });
  }

  /**
   * Puts the numeric id in front of the domain in the cell's tooltip. The id has no column of its own, but an
   * administrator needs to read it off somewhere: where the own entry cannot be detected automatically - the
   * application in a container never matches its public address against a local interface - the global parameter
   * 'g.gnet.my.entry.id' has to be set to that id by hand.
   *
   * @param gnet - The peer of this row
   * @param field - The column configuration of the domain column
   * @param value - The displayed domain
   * @returns The tooltip text, for example 'ID=17, https://example.com'
   */
  getDomainTooltip(gnet: GNet, field: ColumnConfig, value: any): string {
    this.idLabel ??= this.translateService.instant('ID');
    return `${this.idLabel}=${gnet.idGNet}, ${value}`;
  }

  protected override hasRightsForUpdateEntity(row: GNet): boolean {
    return this.isMyEntry(row, null);
  }

  protected override hasRightsForDeleteEntity(row: GNet): boolean {
    return row && row.idGNet !== this.gnetMyEntryId();
  }

  /** Returns connection timeout from nested gnetConfig, or null if not set */
  getConnectionTimeout(dataobject: GNet, field: ColumnConfig, valueField: any): number | null {
    return dataobject.gnetConfig?.connectionTimeout ?? null;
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
      // Check if this is a deletion with idGNet - reload only messages for that GTNet
      if (processedActionData.action === ProcessedAction.DELETED && typeof processedActionData.data === 'number') {
        const idGNet = processedActionData.data as number;
        this.reloadMessagesForGNet(idGNet);
      } else {
        this.readData();
      }
    }
  }

  /**
   * Reloads messages for a specific GTNet without reloading the entire table.
   * Used after batch deletion to refresh only the affected messages.
   */
  private reloadMessagesForGNet(idGNet: number): void {
    // Mark as not loaded to allow reload
    this.loadedMessageIds.delete(idGNet);
    this.setLoading(idGNet, true);

    combineLatest([
      this.gnetService.getMessagesByIdGNet(idGNet),
      this.canAdministerGNet ? this.gnetService.getMessageAttemptsByIdGNet(idGNet) : of([])
    ])
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe({
        next: ([messages, messageAttempts]) => {
          this.gnetMessageMap.update((map) => ({ ...map, [idGNet]: messages }));
          // Same visibility filter as the backend count, so the panel header follows the deletion
          this.gnetMessageCountMap.update((map) => ({ ...map, [idGNet]: messages.length }));
          this.gnetMessageAttemptMap.update((map) => ({ ...map, [idGNet]: messageAttempts }));
          this.gnetMessageAttemptCountMap.update((map) => ({ ...map, [idGNet]: messageAttempts.length }));
          this.loadedMessageIds.add(idGNet);
          this.setLoading(idGNet, false);
          // Clear selection in tree table after messages are loaded
          this.clearTreeTableSelection();
        },
        error: () => this.setLoading(idGNet, false)
      });
  }

  /** Handle data changes from the config entity table */
  onConfigEntityDataChanged(processedActionData: ProcessedActionData): void {
    if (processedActionData.action !== ProcessedAction.NO_CHANGE) {
      this.readData();
    }
  }

  /** Check if any GNetEntity has a GNetConfigEntity */
  hasConfigEntity(row: GNet): boolean {
    return row.gnetEntities?.some((entity) => entity.gnetConfigEntity != null) ?? false;
  }

  protected override prepareShowMenu(): MenuItem[] | null {
    if (!this.gps.hasRole(BaseSettings.ROLE_ADMIN)) {
      return null;
    }
    const menuItems: MenuItem[] = [
      { label: 'GT_NET_EXPORT', command: () => this.exportGNet() },
      { label: 'GT_NET_IMPORT', command: () => this.openImportDialog() }
    ];
    TranslateHelper.translateMenuItems(menuItems, this.translateService);
    return menuItems;
  }

  private async exportGNet(): Promise<void> {
    if (!this.gps.hasRole(BaseSettings.ROLE_ADMIN)) {
      return;
    }
    try {
      const response = await this.gnetService.exportGNetData();
      if (response.body) {
        const fileName = /filename="([^"]+)"/.exec(response.headers.get('Content-Disposition') ?? '')?.[1];
        saveAs(response.body, fileName ?? 'gtnet_export.sql');
        this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'GT_NET_EXPORT_SUCCESS');
      }
    } catch {
      this.messageToastService.showMessageI18n(InfoLevelType.ERROR, 'GT_NET_EXPORT_FAILED');
    }
  }

  private openImportDialog(): void {
    if (!this.gps.hasRole(BaseSettings.ROLE_ADMIN)) {
      return;
    }
    const uploadService: UploadServiceFunction = {
      uploadFiles: (_id: number, formData: FormData): Observable<any> => {
        return this.gnetService.importGNetData(formData);
      }
    };
    this.fileUploadParam = new FileUploadParam(
      HelpIds.HELP_GT_NET_SETUP,
      null,
      'sql',
      'GT_NET_IMPORT',
      false,
      uploadService,
      0
    );
    this.visibleUploadDialog.set(true);
  }

  handleCloseUploadDialog(processedActionData: ProcessedActionData): void {
    this.visibleUploadDialog.set(false);
    if (processedActionData.action !== ProcessedAction.NO_CHANGE) {
      this.readData();
    }
  }
}
