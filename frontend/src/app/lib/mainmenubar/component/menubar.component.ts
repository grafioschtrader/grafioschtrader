import { Component, OnDestroy, OnInit, effect, inject, signal, untracked } from '@angular/core';
import { SETTINGS_MENU_EXTENSIONS } from '../service/settings-menu-extensions';
import { withoutDemoRefusedEntries } from '../service/demo-account-menu';
import { LoginService } from '../../login/service/log-in.service';
import { ActivePanelService } from '../service/active.panel.service';
import { TopMenuTypes } from './top.menu.types';
import { TranslateService } from '@ngx-translate/core';
import { AppHelper } from '../../helper/app.helper';
import { MainDialogService } from '../service/main.dialog.service';
import { ViewSizeChangedService } from '../../layout/service/view.size.changed.service';
import { Location } from '@angular/common';
import { GlobalparameterService } from '../../services/globalparameter.service';
import { UserDataService } from '../service/user.data.service';
import { PERSONAL_DATA_ZIP_NAME } from '../service/personal.data.zip.token';
import { InfoLevelType } from '../../message/info.leve.type';
import { MessageToastService } from '../../message/message.toast.service';
import { UserSettingsDialogs } from './user-settings-dialogs';
import { Subscription } from 'rxjs';
import { TranslateHelper } from '../../helper/translate.helper';
import { ConfirmationService, MenuItem } from '@openng/optimus-ui/api';
import saveAs from '../../filesaver/filesaver';
import { BaseSettings } from '../../base.settings';
import { HelpIds } from '../../help/help.ids';
import { MenubarModule } from '@openng/optimus-ui/menubar';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import { DynamicDialogHelper } from '../../dynamicdialog/component/dynamicDialogHelper';
import { ManageClientService } from '../../manageclient/service/manage-client.service';
import { ClientCreateDynamicDialogComponent } from '../../manageclient/component/client-create-dynamic-dialog.component';
import { ManagedClientsTableDialogComponent } from '../../manageclient/component/managed-clients-table-dialog.component';
import { ShareReadAccessDynamicDialogComponent } from '../../manageclient/component/share-read-access-dynamic-dialog.component';
import { SharedViewersTableDialogComponent } from '../../manageclient/component/shared-viewers-table-dialog.component';
import { GlobalSessionNames } from '../../global.session.names';
import { ThemeService } from '../../theme/theme.service';
import { ThemeMode } from '../../theme/theme.helper';

/**
 * Represents the menubar of GT
 */
@Component({
  selector: 'menubar',
  template: ` <p-menubar [model]="activePanelService.topMenuItems()" /> `,
  imports: [MenubarModule],
  providers: [DialogService]
})
export class MenubarComponent implements OnInit, OnDestroy {
  private static readonly THEME_MODES: ReadonlyArray<{ mode: ThemeMode; key: string }> = [
    { mode: 'system', key: 'THEME_SYSTEM' },
    { mode: 'light', key: 'THEME_LIGHT' },
    { mode: 'dark', key: 'THEME_DARK' }
  ];
  private static readonly THEME_ACTIVE = 'THEME_ACTIVE';

  translateService = inject(TranslateService);
  mainDialogService = inject(MainDialogService);
  private messageToastService = inject(MessageToastService);
  activePanelService = inject(ActivePanelService);
  private loginService = inject(LoginService);
  private viewSizeChangedService = inject(ViewSizeChangedService);
  private location = inject(Location);
  private gps = inject(GlobalparameterService);
  private userDataService = inject(UserDataService);
  private confirmationService = inject(ConfirmationService);
  private manageClientService = inject(ManageClientService);
  private dialogService = inject(DialogService);
  private personalDataZipName = inject(PERSONAL_DATA_ZIP_NAME);
  private settingsExtensions = inject(SETTINGS_MENU_EXTENSIONS, { optional: true });
  private readonly themeService = inject(ThemeService);

  menuItems: MenuItem[] = new Array<MenuItem>(4);
  private subscriptionViewSizeChanged?: Subscription;
  /** The appearance submenu; created with the settings menu, which exists only after login. */
  private themeItem?: MenuItem;
  /** Translated labels of the appearance entries, loaded once; null until the translation has arrived. */
  private readonly themeLabels = signal<Record<string, string> | null>(null);

  constructor() {
    this.activePanelService.topMenuItems.set(this.menuItems);
    // Clicks, a change in another tab and the initial mode all take this path. The entries are rebuilt as new objects
    // and the menu is republished, because the OnPush menubar does not see a change inside an existing item.
    effect(() => {
      const mode = this.themeService.mode();
      const labels = this.themeLabels();
      untracked(() => this.refreshThemeItems(mode, labels));
    });
  }

  ngOnInit() {
    // The tooltip of this entry names the archive file and is therefore translated with a parameter, which the
    // leading-underscore tooltip convention of TranslateHelper.translateMenuItems can not supply.
    const exportDataItem: MenuItem = {
      label: 'EXPORT_DATA_SQL',
      command: () => this.downloadPersonalDataAsZip()
    };
    this.menuItems[TopMenuTypes.COLLAPSE_TREE] = {
      command: (event) => this.toggleMainTree(false)
    };
    this.toggleMainTree(true);
    this.menuItems[TopMenuTypes.SHOW] = {
      label: 'SHOW',
      icon: 'pi pi-fw pi-list',
      visible: true
    };
    this.menuItems[TopMenuTypes.EDIT] = {
      label: 'EDIT',
      icon: 'pi pi-fw pi-pencil',
      visible: true
    };
    // Password and nickname belong to the user, exporting and deleting the account to their own portfolio. Switched
    // into a managed client or a simulation environment the latter two would address the wrong tenant, which the
    // backend refuses, so they are not offered there.
    const settingsItems: MenuItem[] = [
      {
        label: 'PASSWORD_CHANGE' + BaseSettings.DIALOG_MENU_SUFFIX,
        command: () => this.mainDialogService.visibleDialog(true, UserSettingsDialogs.Password)
      },
      {
        label: 'NICKNAME_LOCALE_CHANGE' + BaseSettings.DIALOG_MENU_SUFFIX,
        command: () => this.mainDialogService.visibleDialog(true, UserSettingsDialogs.NicknameLocale)
      },
      {
        label: 'SIGN_IN_SECURITY' + BaseSettings.DIALOG_MENU_SUFFIX,
        command: () => this.mainDialogService.visibleDialog(true, UserSettingsDialogs.SignInSecurity)
      },
      {
        label: 'PUSH_DEVICES' + BaseSettings.DIALOG_MENU_SUFFIX,
        command: () => this.openPushDevices()
      },
      this.createThemeItem()
    ];
    const accountOperationsAvailable = !this.isInManagedClient();
    for (const extension of this.settingsExtensions ?? []) {
      settingsItems.push(
        ...extension({
          accountOperationsAvailable,
          useMcp: this.gps.useMcp(),
          demoAccount: this.gps.isDemoAccount(),
          dialogService: this.dialogService,
          translateService: this.translateService
        })
      );
    }
    if (accountOperationsAvailable) {
      settingsItems.push(exportDataItem, {
        label: 'DELETE_MY',
        command: () => this.deleteMyDataAndUserAccount()
      });
    }
    // A demo account is shared by visitors with a public password; it does not see what the backend refuses for it.
    this.menuItems[TopMenuTypes.SETTINGS] = {
      label: 'SETTINGS',
      icon: 'pi pi-fw pi-wrench',
      visible: true,
      items: withoutDemoRefusedEntries(settingsItems, this.gps.isDemoAccount())
    };
    this.menuItems[TopMenuTypes.LOGOUT] = {
      label: 'LOGOUT',
      icon: 'pi pi-fw pi-sign-out',
      visible: true,
      command: (event) => this.loginService.logoutWithLoginView()
    };
    this.menuItems[TopMenuTypes.CONTEXT_HELP] = {
      icon: 'pi pi-fw pi-question-circle',
      visible: true,
      command: (event) => this.contextHelp()
    };
    TranslateHelper.translateMenuItems(this.menuItems, this.translateService);
    // Set after translateMenuItems, so that the already resolved text is not treated as a translation key.
    if (accountOperationsAvailable) {
      exportDataItem.tooltipOptions = {
        tooltipLabel: this.translateService.instant('EXPORT_DATA_SQL_TITLE', {
          fileName: this.personalDataZipName
        })
      };
    }
    this.addManageClientMenu();
    this.refreshTopMenu();
    this.subscriptionViewSizeChanged = this.viewSizeChangedService.viewSizeChanged$.subscribe(() =>
      this.toggleMainTree(true)
    );
  }

  /**
   * Opens the list of the devices that receive push notifications. The dialog is loaded on first use, so the menu bar
   * does not pull it into the start bundle.
   */
  private openPushDevices(): void {
    import('../../webpush/component/web-push-devices-dialog.component').then((m) =>
      new DynamicDialogHelper(
        this.translateService,
        this.dialogService,
        m.WebPushDevicesDialogComponent,
        'PUSH_DEVICES'
      )
        .openDynamicDialog(1000)
        .subscribe()
    );
  }

  /**
   * Adds the "Client" menu directly after the "Settings" menu when the manage-client library feature
   * (g.use.manageclient) is enabled. The contents depend on the user:
   * <ul>
   *   <li>An advisor (ROLE_USER or higher) can create managed clients.</li>
   *   <li>Any non-read-only user can switch into a tenant they manage or that was shared with them, share read access
   *       to their own portfolio, and manage who they shared it with.</li>
   *   <li>A read-only user who has switched into a shared portfolio only gets the way back to their own tenant.</li>
   * </ul>
   */
  private addManageClientMenu(): void {
    if (!this.gps.useManageClient()) {
      return;
    }
    let items: MenuItem[] = [];
    if (this.gps.isReadOnlyUser()) {
      // A read-only user who switched into a portfolio shared with them only needs the way back.
      if (this.isInManagedClient()) {
        items.push(this.backToMyClientItem());
      }
    } else {
      if (this.isAdvisor()) {
        items.push({
          label: 'CREATE_CLIENT' + BaseSettings.DIALOG_MENU_SUFFIX,
          command: () => this.openCreateClientDialog()
        });
      }
      // Switch into a tenant the user manages or that has been shared with them (read access).
      items.push({
        label: 'SWITCH_TO_CLIENT' + BaseSettings.DIALOG_MENU_SUFFIX,
        command: () => this.openManageClientsDialog()
      });
      if (this.isInManagedClient()) {
        items.push(this.backToMyClientItem());
      } else {
        // Sharing your own portfolio is available to any registered user, but only while in your own home tenant.
        items.push({
          label: 'SHARE_READ_ACCESS' + BaseSettings.DIALOG_MENU_SUFFIX,
          command: () => this.openShareReadAccessDialog()
        });
        items.push({
          label: 'MANAGE_SHARED_VIEWERS' + BaseSettings.DIALOG_MENU_SUFFIX,
          command: () => this.openSharedViewersDialog()
        });
      }
    }
    items = withoutDemoRefusedEntries(items, this.gps.isDemoAccount());
    if (items.length === 0) {
      return;
    }
    const clientMenu: MenuItem = {
      label: 'MANAGE_CLIENT',
      icon: 'pi pi-fw pi-users',
      visible: true,
      items
    };
    TranslateHelper.translateMenuItems([clientMenu], this.translateService);
    // Insert right after the Settings menu.
    this.menuItems.splice(TopMenuTypes.SETTINGS + 1, 0, clientMenu);
    this.refreshTopMenu();
  }

  private backToMyClientItem(): MenuItem {
    return {
      label: 'BACK_TO_MY_CLIENT',
      command: () => {
        const tenantId = sessionStorage.getItem(GlobalSessionNames.MAIN_ID_TENANT);
        if (tenantId != null) this.manageClientService.switchAndReload(+tenantId, true);
      }
    };
  }

  private openShareReadAccessDialog(): void {
    this.dialogService.open(ShareReadAccessDynamicDialogComponent, {
      header: this.translateService.instant('SHARE_READ_ACCESS'),
      width: '450px',
      modal: true,
      closable: true,
      closeOnEscape: true
    });
  }

  private openSharedViewersDialog(): void {
    this.dialogService.open(SharedViewersTableDialogComponent, {
      header: this.translateService.instant('SHARED_VIEWERS'),
      width: '700px',
      modal: true,
      closable: true,
      closeOnEscape: true
    });
  }

  /**
   * Creates the appearance submenu. The appearance is a preference of the browser, not a write to the tenant, so it is
   * offered regardless of managed-client and read-only state. Its entries are added by {@link refreshThemeItems}.
   */
  private createThemeItem(): MenuItem {
    this.themeItem = { label: 'THEME', items: [] };
    this.translateService
      .get([...MenubarComponent.THEME_MODES.map((m) => m.key), MenubarComponent.THEME_ACTIVE])
      .subscribe((labels: Record<string, string>) => this.themeLabels.set(labels));
    return this.themeItem;
  }

  /**
   * Rebuilds the three appearance entries. The entry of the stored mode is marked with a check icon and carries the
   * translated "active" text as title, which assistive technology exposes as the item's description; with a dark
   * operating system and mode `system`, `System` stays marked.
   */
  private refreshThemeItems(mode: ThemeMode, labels: Record<string, string> | null): void {
    if (!this.themeItem || !labels) {
      return;
    }
    this.themeItem.items = MenubarComponent.THEME_MODES.map((m): MenuItem => ({
      label: labels[m.key],
      icon: m.mode === mode ? 'pi pi-check' : 'pi pi-fw',
      ...(m.mode === mode ? { title: labels[MenubarComponent.THEME_ACTIVE] } : {}),
      command: () => this.themeService.setMode(m.mode)
    }));
    this.refreshTopMenu();
  }

  /** Publishes a fresh array reference so the Optimus menubar picks up structural changes. */
  private refreshTopMenu(): void {
    this.menuItems = this.menuItems.slice();
    this.activePanelService.topMenuItems.set(this.menuItems);
  }

  private openCreateClientDialog(): void {
    this.dialogService.open(ClientCreateDynamicDialogComponent, {
      header: this.translateService.instant('CREATE_CLIENT'),
      width: '450px',
      modal: true,
      closable: true,
      closeOnEscape: true
    });
  }

  private openManageClientsDialog(): void {
    this.dialogService.open(ManagedClientsTableDialogComponent, {
      header: this.translateService.instant('MANAGED_CLIENTS'),
      width: '700px',
      modal: true,
      closable: true,
      closeOnEscape: true
    });
  }

  private isAdvisor(): boolean {
    return (
      this.gps.hasRole(BaseSettings.ROLE_ADMIN) ||
      this.gps.hasRole(BaseSettings.ROLE_ALL_EDIT) ||
      this.gps.hasRole(BaseSettings.ROLE_USER)
    );
  }

  private isInManagedClient(): boolean {
    return sessionStorage.getItem(GlobalSessionNames.MAIN_ID_TENANT) != null;
  }

  public async downloadPersonalDataAsZip(): Promise<void> {
    const blob = await this.userDataService
      .getExportPersonalDataAsZip()
      .catch((error) => this.messageToastService.showMessageI18n(InfoLevelType.ERROR, 'DOWNLOAD_PERSONAL_DATA_FAILED'));
    if (blob) {
      saveAs(blob, this.personalDataZipName);
      this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'DOWNLOAD_PERSONAL_DATA_SUCCESS');
    }
  }

  ngOnDestroy(): void {
    this.subscriptionViewSizeChanged?.unsubscribe();
  }

  /**
   * Starts the account-deletion flow. When the manage-client feature is enabled the user may still manage clients or
   * share their portfolio with viewers; deletion is then refused by the backend. To avoid asking the user to confirm a
   * deletion that would be rejected afterwards, a read-only pre-check is queried first and an explanatory warning is
   * shown up front. Only when deletion is actually possible (or the feature is off) is the confirmation dialog opened.
   */
  private deleteMyDataAndUserAccount(): void {
    if (!this.gps.useManageClient()) {
      this.confirmAndDelete();
      return;
    }
    this.userDataService.getAccountDeletionEligibility().subscribe((eligibility) => {
      switch (eligibility.status) {
        case 'HAS_CLIENTS':
          this.messageToastService.showMessageI18n(InfoLevelType.WARNING, 'DELETE_MY_HAS_CLIENTS');
          break;
        case 'HAS_VIEWERS':
          this.messageToastService.showMessageI18n(InfoLevelType.WARNING, 'DELETE_MY_HAS_VIEWERS');
          break;
        default:
          this.confirmAndDelete();
      }
    });
  }

  private confirmAndDelete(): void {
    AppHelper.confirmationDialog(this.translateService, this.confirmationService, 'DELETE_MY_SURE', () => {
      this.userDataService.deleteMyDataAndUserAccount().subscribe((response) => {
        this.messageToastService.showMessageI18n(InfoLevelType.SUCCESS, 'DELETE_MY_SUCCESS');
        this.loginService.logoutWithLoginView();
      });
    });
  }

  private toggleMainTree(setOnlyIcon: boolean) {
    !setOnlyIcon && this.viewSizeChangedService.toggleMainTree();
    this.menuItems[TopMenuTypes.COLLAPSE_TREE].icon =
      'pi ' + (this.viewSizeChangedService.isMainTreeVisible() ? 'pi-chevron-left' : 'pi-chevron-right');
    // The item is shared with the published model, which is republished as a new array so the menubar shows the icon
    this.activePanelService.topMenuItems.update((items) => [...items]);
  }

  private contextHelp() {
    if (this.activePanelService.activatedPanel) {
      const helpIds = this.activePanelService.activatedPanel.getHelpContextId();
      if (helpIds) {
        this.gps.toExternalHelpWebpage(this.gps.getUserLang(), helpIds);
      } else {
        // Show first steps
        this.gps.toExternalHelpWebpage(this.gps.getUserLang(), HelpIds.HELP_INTRO);
      }
    } else {
      this.gps.toExternalHelpWebpage(this.gps.getUserLang(), HelpIds.HELP_INTRO);
    }
  }
}
