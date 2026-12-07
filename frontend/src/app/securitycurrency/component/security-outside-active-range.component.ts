import { Component, computed, DestroyRef, inject, linkedSignal, signal } from '@angular/core';
import { rxResource, takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { TranslateService } from '@ngx-translate/core';
import { MenuItem } from '@openng/optimus-ui/api';
import { DialogService } from '@openng/optimus-ui/dynamicdialog';
import { forkJoin, Subscription } from 'rxjs';
import type { Security } from '../../entities/security';
import { TimeSeriesQuotesService } from '../../historyquote/service/time.series.quotes.service';
import { BaseSettings } from '../../lib/base.settings';
import { HelpIds } from '../../lib/help/help.ids';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { IGlobalMenuAttach, PanelClickEvent } from '../../lib/mainmenubar/component/iglobal.menu.attach';
import { ActivePanelService } from '../../lib/mainmenubar/service/active.panel.service';
import { ProcessedAction } from '../../lib/types/processed.action';
import { ProcessedActionData } from '../../lib/types/processed.action.data';
import { BusinessHelper } from '../../shared/helper/business.helper';
import { SecurityEditComponent } from '../../shared/securitycurrency/security-edit.component';
import type {
  ActiveToExtensionParam,
  OutsideActiveRangeDetail,
  OutsideActiveRangeNoticeParam,
  SecurityOutsideActiveRange
} from '../model/security-outside-active-range';
import { SecurityOutsideActiveRangeService } from '../service/security-outside-active-range.service';
import { SecurityActiveToExtensionDialogComponent } from './security-active-to-extension-dialog.component';
import { SecurityOutsideActiveRangeDetailTableComponent } from './security-outside-active-range-detail-table.component';
import { SecurityOutsideActiveRangeNoticeDialogComponent } from './security-outside-active-range-notice-dialog.component';
import { SecurityOutsideActiveRangeTableComponent } from './security-outside-active-range-table.component';

/**
 * Tab of the administrator view listing every security that main clients traded outside its active range or still
 * hold after its end. Such a transaction or holding removes days from the period performance without the calendar of
 * missing prices showing them.
 *
 * The administrator resolves every row: by loading the missing prices from another data provider and widening the
 * active range in the security editor, by moving the end to a redemption booked a few days later and filling those
 * days with the redemption price, or, where only the client can act, by sending the client a notice. Below the
 * securities the transactions and open positions of the selected security show what that notice will report.
 */
@Component({
  template: `
    <div
      class="data-container-full"
      (click)="onComponentClick($event)"
      (contextmenu)="onRightClick()"
      [class]="{ 'active-border': isActivated(), 'passiv-border': !isActivated() }">
      <security-outside-active-range-table
        [rows]="rows()"
        [loading]="securitiesResource.isLoading()"
        [contextMenuItems]="contextMenuItems()"
        [activated]="isActivated()"
        (changedSecurity)="onSecuritySelected($event)" />
      @if (selectedSecurity(); as selected) {
        <security-outside-active-range-detail-table
          [rows]="details()"
          [caption]="selected.security.name ?? ''"
          [loading]="detailsResource.isLoading()"
          [contextMenuItems]="contextMenuItems()"
          [activated]="isActivated()"
          (changedDetail)="onDetailSelected($event)" />
      }
    </div>
    @if (visibleEditSecurityDialog()) {
      <security-edit
        (closeDialog)="handleCloseEditSecurityDialog($event)"
        [securityCurrencypairCallParam]="editedSecurity()"
        [visibleEditSecurityDialog]="visibleEditSecurityDialog()" />
    }
    @if (extensionParam(); as param) {
      <security-active-to-extension-dialog
        [visibleDialog]="visibleExtensionDialog()"
        [extensionParam]="param"
        (closeDialog)="handleCloseExtensionDialog($event)" />
    }
    @if (noticeParam(); as param) {
      <security-outside-active-range-notice-dialog
        [visibleDialog]="visibleNoticeDialog()"
        [noticeParam]="param"
        (closeDialog)="handleCloseNoticeDialog()" />
    }
  `,
  imports: [
    SecurityOutsideActiveRangeTableComponent,
    SecurityOutsideActiveRangeDetailTableComponent,
    SecurityOutsideActiveRangeNoticeDialogComponent,
    SecurityActiveToExtensionDialogComponent,
    SecurityEditComponent
  ],
  providers: [DialogService]
})
export class SecurityOutsideActiveRangeComponent implements IGlobalMenuAttach {
  private readonly securityOutsideActiveRangeService = inject(SecurityOutsideActiveRangeService);
  private readonly timeSeriesQuotesService = inject(TimeSeriesQuotesService);
  private readonly activePanelService = inject(ActivePanelService);
  private readonly translateService = inject(TranslateService);
  private readonly destroyRef = inject(DestroyRef);
  private menuSubscription?: Subscription;

  readonly securitiesResource = rxResource({ stream: () => this.securityOutsideActiveRangeService.getSecurities() });
  readonly rows = computed(() => (this.securitiesResource.hasValue() ? this.securitiesResource.value() : []));

  /** The selected security; it is dropped when a reload no longer contains it. */
  readonly selectedSecurity = linkedSignal<SecurityOutsideActiveRange[], SecurityOutsideActiveRange | null>({
    source: this.rows,
    computation: (rows, previous) =>
      rows.find((row) => row.idSecuritycurrency === previous?.value?.idSecuritycurrency) ?? null
  });

  readonly detailsResource = rxResource({
    params: () => {
      const id = this.selectedSecurity()?.idSecuritycurrency;
      return id == null ? undefined : { id };
    },
    stream: ({ params }) => this.securityOutsideActiveRangeService.getDetails(params.id)
  });
  readonly details = computed<OutsideActiveRangeDetail[]>(() =>
    this.detailsResource.hasValue() ? this.detailsResource.value() : []
  );

  /** The selected transaction or open position of the selected security. */
  readonly selectedDetail = linkedSignal<OutsideActiveRangeDetail[], OutsideActiveRangeDetail | null>({
    source: this.details,
    computation: (rows, previous) => rows.find((row) => row.rowKey === previous?.value?.rowKey) ?? null
  });

  readonly contextMenuItems = signal<MenuItem[]>([]);
  readonly visibleEditSecurityDialog = signal(false);
  readonly editedSecurity = signal<Security | null>(null);
  readonly visibleNoticeDialog = signal(false);
  readonly noticeParam = signal<OutsideActiveRangeNoticeParam | null>(null);
  readonly visibleExtensionDialog = signal(false);
  readonly extensionParam = signal<ActiveToExtensionParam | null>(null);

  constructor() {
    this.destroyRef.onDestroy(() => this.activePanelService.destroyPanel(this));
  }

  onSecuritySelected(row: SecurityOutsideActiveRange | null): void {
    this.selectedSecurity.set(row);
    this.selectedDetail.set(null);
    this.resetMenu();
  }

  onDetailSelected(row: OutsideActiveRangeDetail | null): void {
    this.selectedDetail.set(row);
    this.resetMenu();
  }

  isActivated(): boolean {
    return this.activePanelService.isActivated(this);
  }

  onComponentClick(event: PanelClickEvent): void {
    this.resetMenu();
  }

  onRightClick(): void {
    this.resetMenu();
  }

  hideContextMenu(): void {}

  callMeDeactivate(): void {}

  getHelpContextId(): string {
    return HelpIds.HELP_SECURITY_OUTSIDE_ACTIVE_RANGE;
  }

  handleCloseEditSecurityDialog(processedActionData: ProcessedActionData): void {
    this.visibleEditSecurityDialog.set(false);
    if (processedActionData.action !== ProcessedAction.NO_CHANGE) {
      // A security whose active range now covers its trading drops out of the list.
      this.securitiesResource.reload();
    }
  }

  handleCloseExtensionDialog(processedActionData: ProcessedActionData): void {
    this.visibleExtensionDialog.set(false);
    this.extensionParam.set(null);
    if (processedActionData.action !== ProcessedAction.NO_CHANGE) {
      this.securitiesResource.reload();
      this.detailsResource.reload();
    }
  }

  handleCloseNoticeDialog(): void {
    this.visibleNoticeDialog.set(false);
    this.noticeParam.set(null);
  }

  private openEditSecurity(): void {
    const selected = this.selectedSecurity();
    if (selected) {
      this.editedSecurity.set(selected.security);
      this.visibleEditSecurityDialog.set(true);
    }
  }

  /**
   * Reads the proposal of the server first, so that the dialog renders with its start values.
   */
  private openActiveToExtension(): void {
    const id = this.selectedSecurity()?.idSecuritycurrency;
    if (id == null) {
      return;
    }
    this.securityOutsideActiveRangeService
      .getActiveToExtension(id)
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((proposal) => {
        this.extensionParam.set({ idSecuritycurrency: id, proposal });
        this.visibleExtensionDialog.set(true);
      });
  }

  /**
   * Opens the notice dialog for every client of the selected security, or only for the client of the selected detail.
   */
  private openNotice(onlySelectedClient: boolean): void {
    const selected = this.selectedSecurity();
    const detail = this.selectedDetail();
    const rows = onlySelectedClient ? (detail ? [detail] : []) : this.details();
    const recipients = [...new Map(rows.map((row) => [row.idTenant, row])).values()].map((row) => ({
      idTenant: row.idTenant,
      tenantName: row.tenantName,
      nicknames: row.nicknames
    }));
    if (selected && recipients.length) {
      this.noticeParam.set({ security: selected.security, recipients });
      this.visibleNoticeDialog.set(true);
    }
  }

  private getEditMenu(): MenuItem[] | null {
    const selected = this.selectedSecurity();
    if (!selected) {
      return null;
    }
    const menuItems: MenuItem[] = [
      {
        label: 'EDIT_RECORD|SECURITY' + BaseSettings.DIALOG_MENU_SUFFIX,
        command: () => this.openEditSecurity()
      }
    ];
    // Only transactions after the end can be covered by moving the end; the server rejects the other cases as well.
    if (selected.countTransactionAfter > 0 && !selected.security.stockexchange?.noMarketValue) {
      menuItems.push({
        label: 'EXTEND_ACTIVE_TO_DATE' + BaseSettings.DIALOG_MENU_SUFFIX,
        command: () => this.openActiveToExtension()
      });
    }
    menuItems.push({
      label: 'NOTIFY_CLIENTS' + BaseSettings.DIALOG_MENU_SUFFIX,
      command: () => this.openNotice(false)
    });
    if (this.selectedDetail()) {
      menuItems.push({
        label: 'NOTIFY_CLIENT' + BaseSettings.DIALOG_MENU_SUFFIX,
        command: () => this.openNotice(true)
      });
    }
    return menuItems;
  }

  /**
   * The price views of the selected security, opened in the lower display area, followed by the links to the trading
   * place and the product page, where the administrator looks up the last trading day or the redemption. The position
   * chart shows the administrator's own client; it stays because the shared menu builder offers it.
   */
  private getShowMenu(): MenuItem[] | null {
    const security = this.selectedSecurity()?.security;
    const id = security?.idSecuritycurrency;
    if (security == null || id == null) {
      return null;
    }
    return [
      ...this.timeSeriesQuotesService.getMenuItems(id, security.currency ?? null, false, {
        noMarketValue: security.stockexchange?.noMarketValue ?? false,
        noTransactionReceipts: true
      }),
      ...BusinessHelper.getUrlLinkMenus(security)
    ];
  }

  /** Translates both menus, shows them in the context menu of the tables and publishes them to the main menu bar. */
  private resetMenu(): void {
    this.menuSubscription?.unsubscribe();
    this.menuSubscription = forkJoin({
      showMenu: TranslateHelper.translateMenuItems$(this.getShowMenu(), this.translateService),
      editMenu: TranslateHelper.translateMenuItems$(this.getEditMenu(), this.translateService)
    })
      .pipe(takeUntilDestroyed(this.destroyRef))
      .subscribe((menus) => {
        const contextMenu = [...(menus.editMenu ?? [])];
        if (menus.showMenu?.length) {
          contextMenu.push({ separator: true }, ...menus.showMenu);
        }
        this.contextMenuItems.set(contextMenu);
        this.activePanelService.activatePanel(this, menus);
      });
  }
}
