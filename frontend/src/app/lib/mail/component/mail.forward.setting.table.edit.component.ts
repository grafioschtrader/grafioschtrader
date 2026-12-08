import { requireInitialized } from '../../helper/required-state';
import { Component, DestroyRef, inject, OnInit, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { Subscription } from 'rxjs';
import { IGlobalMenuAttach } from '../../mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../mainmenubar/service/active.panel.service';
import { ConfirmationService, MenuItem } from '@openng/optimus-ui/api';
import { MailSettingForwardService } from '../service/mail.setting.forward.service';
import {
  MailSendForwardDefault,
  MailSettingForward,
  MailSettingForwardVar,
  MessageComType,
  MessageTargetType
} from '../model/mail.send.recv';
import { DataType } from '../../dynamic-form/models/data.type';
import { ValueKeyHtmlSelectOptions } from '../../dynamic-form/models/value.key.html.select.options';
import { ColumnConfig, TranslateValue } from '../../datashowbase/column.config';
import { TableEditConfigBase } from '../../datashowbase/table.edit.config.base';
import { SelectOptionsHelper } from '../../helper/select.options.helper';
import { TranslateHelper } from '../../helper/translate.helper';
import { AppHelper } from '../../helper/app.helper';
import { InfoLevelType } from '../../message/info.leve.type';
import { MessageToastService } from '../../message/message.toast.service';
import { HelpIds } from '../../help/help.ids';
import { EditableTableComponent, RowEditSaveEvent } from '../../datashowbase/editable-table.component';
import { TranslateModule } from '@ngx-translate/core';

/**
 * Component for editing mail forwarding settings using the reusable EditableTableComponent.
 * Allows users to configure how different message types should be forwarded (internal mail,
 * external mail, or no forwarding).
 */
@Component({
  template: `
    <editable-table
      [(data)]="mailSettingForwardList"
      [fields]="fields"
      [fieldsRevision]="fieldsRevision()"
      dataKey="rowKey"
      [selectionMode]="'single'"
      [(selection)]="selectedEntity"
      [valueGetterFn]="valueGetter"
      [baseLocale]="baseLocale"
      [customSortFn]="customSorter"
      [createNewEntityFn]="createNewEntity"
      [contextMenuItems]="contextMenuItems()"
      [contextMenuAppendTo]="'body'"
      [showContextMenu]="isActivated()"
      [containerClass]="{
        'data-container': true,
        'active-border': isActivated(),
        'passiv-border': !isActivated()
      }"
      (rowEditSave)="onRowEditSave($event)"
      (rowEditCancel)="onRowEditCancel($event)"
      (rowAdded)="onRowAdded($event)"
      (rowSelect)="onRowSelect($event)"
      (rowUnselect)="onRowUnselect($event)"
      (componentClick)="onComponentClick($event)" />
  `,
  imports: [EditableTableComponent, TranslateModule]
})
export class MailForwardSettingTableEditComponent extends TableEditConfigBase implements OnInit, IGlobalMenuAttach {
  private activePanelService: ActivePanelService = inject(ActivePanelService);
  private mailSettingForwardService: MailSettingForwardService = inject(MailSettingForwardService);
  private messageToastService: MessageToastService = inject(MessageToastService);
  private confirmationService: ConfirmationService = inject(ConfirmationService);

  /** Translated menu of the selection, shown as context menu and in the menu bar */
  readonly contextMenuItems = signal<MenuItem[]>([]);
  readonly mailSettingForwardList = signal<MailSettingForward[]>([]);
  readonly selectedEntity = signal<MailSettingForward | null>(null);

  private readonly destroyRef = inject(DestroyRef);
  /** Translation of the latest menu; a newer menu replaces one that is still being translated */
  private menuSubscription?: Subscription;

  private initializedMailSendForwardDefault?: MailSendForwardDefault;

  private get mailSendForwardDefault(): MailSendForwardDefault {
    return requireInitialized(
      this.initializedMailSendForwardDefault,
      'MailForwardSettingTableEditComponent.mailSendForwardDefault'
    );
  }

  private set mailSendForwardDefault(value: MailSendForwardDefault) {
    this.initializedMailSendForwardDefault = value;
  }
  private newRowCounter = 0;

  private readonly MAIL_SETTING_FORWARD = 'MAIL_SETTING_FORWARD';

  constructor() {
    super();

    // Configure MESSAGE_COM_TYPE column
    this.addEditColumnFeqH(DataType.String, MailSettingForwardVar.MESSAGE_COM_TYPE, true, {
      translateValues: TranslateValue.NORMAL,
      width: 450
    });
    const comTypeCol = this.requireEditColumnByField(MailSettingForwardVar.MESSAGE_COM_TYPE);
    comTypeCol.cec.canEditFn = (row: MailSettingForward) => !row.idMailSettingForward;

    // Configure MESSAGE_TARGET_TYPE column with dependent dropdown
    this.addEditColumnFeqH(DataType.String, MailSettingForwardVar.MESSAGE_TARGET_TYPE, true, {
      translateValues: TranslateValue.NORMAL,
      width: 450
    });
    const targetTypeCol = this.requireEditColumnByField(MailSettingForwardVar.MESSAGE_TARGET_TYPE);
    targetTypeCol.cec.dependsOnField = MailSettingForwardVar.MESSAGE_COM_TYPE;
    targetTypeCol.cec.optionsProviderFn = (row: MailSettingForward) => this.getTargetTypeOptions(row);

    // Configure ID_USER_REDIRECT column as an admin-only dependent dropdown of other admins
    this.addEditColumnFeqH(DataType.String, MailSettingForwardVar.ID_USER_DIRECT, false, {
      fieldValueFN: this.getRedirectNickname.bind(this)
    });
    const redirectCol = this.requireEditColumnByField(MailSettingForwardVar.ID_USER_DIRECT);
    redirectCol.cec.dependsOnField = MailSettingForwardVar.MESSAGE_COM_TYPE;
    redirectCol.cec.optionsProviderFn = (row: MailSettingForward) => this.getRedirectUserOptions(row);
    redirectCol.cec.canEditFn = (row: MailSettingForward) => this.canRedirect(row);

    // Configure PUSH_NOTIFICATION column; a row without a stored value shows the default of its message type
    const pushCol = this.addEditColumnFeqH(DataType.Boolean, MailSettingForwardVar.PUSH_NOTIFICATION, false, {
      templateName: 'check',
      width: 120
    });
    pushCol.cec.dependsOnField = MailSettingForwardVar.MESSAGE_COM_TYPE;
    pushCol.cec.canEditFn = (row: MailSettingForward) => this.isPushPossible(row);
    this.destroyRef.onDestroy(() => this.menuSubscription?.unsubscribe());
  }

  // ============================================================================
  // IGlobalMenuAttach Implementation
  // ============================================================================

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  hideContextMenu(): void {}

  callMeDeactivate(): void {}

  getHelpContextId(): string {
    return HelpIds.HELP_MESSAGE_SYSTEM;
  }

  // ============================================================================
  // Lifecycle
  // ============================================================================

  ngOnInit(): void {
    this.mailSettingForwardService
      .getSendForwardDefault()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((msfd: MailSendForwardDefault) => {
        this.mailSendForwardDefault = msfd;
        this.readData();
      });
  }

  // ============================================================================
  // Data Loading
  // ============================================================================

  private readData(): void {
    this.mailSettingForwardService
      .getMailSettingForwardByUser()
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((msfList: MailSettingForward[]) => {
        const rows = msfList.map((msf) => {
          (msf as any).rowKey = msf.idMailSettingForward
            ? `existing_${msf.idMailSettingForward}`
            : `new_${this.newRowCounter++}`;
          this.applyPushDefault(msf);
          return msf;
        });
        this.mailSettingForwardList.set(rows);
        this.refreshMessageComTypeOptions();
        this.prepareTableAndTranslate();
        this.createTranslatedValueStoreAndFilterField(rows);
      });
  }

  // ============================================================================
  // Dropdown Options
  // ============================================================================

  /** Provides options for MESSAGE_TARGET_TYPE based on selected MESSAGE_COM_TYPE */
  private getTargetTypeOptions(row: MailSettingForward): any[] {
    if (row.messageComType != null && this.initializedMailSendForwardDefault) {
      const msfdc = this.mailSendForwardDefault.mailSendForwardDefaultMapForUser[row.messageComType];
      if (msfdc) {
        // Set default value if not already set
        if (row.messageTargetType == null && msfdc.messageTargetDefaultType != null) {
          row.messageTargetType = msfdc.messageTargetDefaultType as MessageTargetType;
        }
        this.applyPushDefault(row);
        return SelectOptionsHelper.createHtmlOptionsFromEnum(
          this.translateService,
          MessageTargetType,
          msfdc.mttPossibleTypeSet,
          false
        );
      }
    }
    return [];
  }

  /** Updates available MESSAGE_COM_TYPE options (excludes already used types) */
  private refreshMessageComTypeOptions(): void {
    const usedTypes: (string | number)[] = this.mailSettingForwardList()
      .map((msf) => msf.messageComType)
      .filter((type) => type != null)
      .map((type) => MessageComType[MessageComType[type] as keyof typeof MessageComType]);

    const availableTypes = Object.keys(this.mailSendForwardDefault.mailSendForwardDefaultMapForUser).filter(
      (mct) => usedTypes.indexOf(MessageComType[MessageComType[mct as keyof typeof MessageComType]]) === -1
    );

    this.requireEditColumnByField(MailSettingForwardVar.MESSAGE_COM_TYPE).cec.valueKeyHtmlOptions =
      SelectOptionsHelper.createHtmlOptionsFromEnum(this.translateService, MessageComType, availableTypes, false);
  }

  /**
   * Determines whether the redirect target may be edited for the given row. Only an admin (the backend only
   * populates canRedirectToUsers for admins) may redirect, and only for message com types whose configuration
   * allows redirection (today only MAIN_ADMIN_RELEASE_LOGOUT).
   */
  private canRedirect(row: MailSettingForward): boolean {
    return (
      row.messageComType != null &&
      (this.initializedMailSendForwardDefault?.canRedirectToUsers?.length ?? 0) > 0 &&
      this.mailSendForwardDefault.mailSendForwardDefaultMapForUser[row.messageComType]?.canRedirect === true
    );
  }

  /** Whether the message type of the row may be pushed; the backend decides this per type. */
  private isPushPossible(row: MailSettingForward): boolean {
    return (
      row.messageComType != null &&
      this.initializedMailSendForwardDefault?.mailSendForwardDefaultMapForUser[row.messageComType]?.pushPossible ===
        true
    );
  }

  /**
   * Replaces a missing push flag with the default of the row's message type, so the table shows the flag in effect and
   * a save always sends an explicit value. A type that cannot be pushed keeps null.
   */
  private applyPushDefault(row: MailSettingForward): void {
    if (row.pushNotification == null && row.messageComType != null && this.initializedMailSendForwardDefault) {
      const msfdc = this.mailSendForwardDefault.mailSendForwardDefaultMapForUser[row.messageComType];
      if (msfdc?.pushPossible) {
        row.pushNotification = msfdc.pushDefault;
      }
    }
  }

  /**
   * Provides the dropdown options for the redirect target: an empty entry (to clear the optional redirect) followed
   * by the other admins served by the backend. Returns an empty list when redirection is not allowed for the row.
   */
  private getRedirectUserOptions(row: MailSettingForward): ValueKeyHtmlSelectOptions[] {
    if (!this.canRedirect(row)) {
      return [];
    }
    return [new ValueKeyHtmlSelectOptions(null, ''), ...this.mailSendForwardDefault.canRedirectToUsers];
  }

  /** Non-edit display: maps the redirect target user id to the admin's nickname served by the backend. */
  private getRedirectNickname(dataobject: MailSettingForward, field: ColumnConfig, value: any): string {
    if (value == null || !this.initializedMailSendForwardDefault?.canRedirectToUsers) {
      return '';
    }
    const option = this.mailSendForwardDefault.canRedirectToUsers.find((o) => o.key === String(value));
    return option ? option.value : '';
  }

  // ============================================================================
  // Entity Factory
  // ============================================================================

  /** Creates a new MailSettingForward entity for inline editing */
  createNewEntity = (): MailSettingForward => {
    const entity = new MailSettingForward();
    (entity as any).rowKey = `new_${this.newRowCounter++}`;
    return entity;
  };

  // ============================================================================
  // Context Menu
  // ============================================================================

  onComponentClick(event: any): void {
    this.resetMenu();
  }

  /** Publishes the translated menu as context menu and in the menu bar. */
  private resetMenu(): void {
    this.menuSubscription?.unsubscribe();
    this.menuSubscription = TranslateHelper.translateMenuItems$(this.getEditMenu(), this.translateService).subscribe(
      (menuItems) => {
        this.contextMenuItems.set(menuItems);
        this.activePanelService.activatePanel(this, { showMenu: null, editMenu: menuItems });
      }
    );
  }

  private getEditMenu(): MenuItem[] {
    const selected = this.selectedEntity();
    return [
      {
        label: 'DELETE_RECORD|' + this.MAIL_SETTING_FORWARD,
        command: () => {
          if (selected) this.handleDeleteEntity(selected);
        },
        disabled: !selected?.idMailSettingForward
      }
    ];
  }

  // ============================================================================
  // Edit Event Handlers
  // ============================================================================

  onRowEditSave(event: RowEditSaveEvent<MailSettingForward>): void {
    const entity = event.row;

    if (entity.messageComType == null || entity.messageTargetType == null) {
      this.messageToastService.showMessageI18n(InfoLevelType.WARNING, 'REQUIRED_FIELDS_MISSING');
      return;
    }

    // The native select binds string keys; normalize the optional redirect to a number or null (empty option).
    entity.idUserRedirect = entity.idUserRedirect ? Number(entity.idUserRedirect) : null;

    this.mailSettingForwardService.update(entity).subscribe({
      next: () => {
        this.messageToastService.showMessageI18n(
          InfoLevelType.SUCCESS,
          event.isNew ? 'MSG_RECORD_CREATED' : 'MSG_RECORD_SAVED',
          { i18nRecord: this.MAIL_SETTING_FORWARD }
        );
        this.readData();
      }
    });
  }

  onRowEditCancel(event: any): void {
    // Refresh options since a new row might have been cancelled
    this.refreshMessageComTypeOptions();
  }

  onRowAdded(event: any): void {
    // Refresh MESSAGE_COM_TYPE options when a new row is added
    this.refreshMessageComTypeOptions();
  }

  // ============================================================================
  // Selection Handlers
  // ============================================================================

  onRowSelect(event: any): void {
    this.resetMenu();
  }

  onRowUnselect(event: any): void {
    this.resetMenu();
  }

  // ============================================================================
  // Delete Handler
  // ============================================================================

  private handleDeleteEntity(entity: MailSettingForward): void {
    const id = entity?.idMailSettingForward;
    if (id == null) {
      return;
    }

    AppHelper.confirmationDialog(
      this.translateService,
      this.confirmationService,
      'MSG_CONFIRM_DELETE_RECORD|' + this.MAIL_SETTING_FORWARD,
      () => {
        this.mailSettingForwardService.deleteEntity(id).subscribe(() => {
          this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'MSG_DELETE_RECORD', {
            i18nRecord: this.MAIL_SETTING_FORWARD
          });
          this.selectedEntity.set(null);
          this.resetMenu();
          this.readData();
        });
      }
    );
  }
}
