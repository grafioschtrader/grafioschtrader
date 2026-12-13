import { Component, OnInit, inject } from '@angular/core';
import { AppSettings } from '../../shared/app.settings';
import { TabItem } from '../../lib/types/tab.item';
import { GlobalGTSessionNames } from '../../shared/global.gt.session.names';
import { SharedTabMenuComponent } from '../../lib/tabmenu/component/shared.tab.menu.component';
import { RouterModule } from '@angular/router';
import { GlobalparameterService } from '../../lib/services/globalparameter.service';

@Component({
  template: `
    <app-shared-tab-menu
      [tabs]="tabs"
      [defaultRoute]="defaultRoute"
      [useSessionStorage]="true"
      [sessionStorageKey]="sessionStorageKey">
      <router-outlet />
    </app-shared-tab-menu>
  `,
  imports: [SharedTabMenuComponent, RouterModule]
})
export class TenantTabMenuComponent implements OnInit {
  private readonly gps = inject(GlobalparameterService);
  tabs: TabItem[] = [];
  defaultRoute: string = AppSettings.PORTFOLIO_KEY;
  sessionStorageKey: string = GlobalGTSessionNames.TAB_MENU_TENANT;

  ngOnInit(): void {
    this.initializeTabs();
  }

  /**
   * Initialize the tabs of the tenant. The standalone alerts are not a tab here; they are the landing page of the
   * rule-based trading node in the main tree.
   */
  private initializeTabs(): void {
    // Base tab configuration
    const baseTabsConfig: [string, string][] = [
      ['PORTFOLIOS', AppSettings.PORTFOLIO_KEY],
      ['PEROIDPERFORMANCE', AppSettings.PERFORMANCE_TAB_KEY],
      ['SECURITYACCOUNTS', AppSettings.DEPOT_KEY],
      ['SECURITY_ASSETCLASS_WITH_CASH', AppSettings.DEPOT_CASH_KEY],
      ...(this.gps.useSector() ? [['SECTOR_ALLOCATION', AppSettings.SECTOR_ALLOCATION_KEY] as [string, string]] : []),
      ['PORTFOLIO_DIVIDENDS', AppSettings.DIVIDENDS_ROUTER_KEY],
      ['REALIZED_GAINS', AppSettings.REALIZED_GAINS_ROUTER_KEY],
      ['TRANSACTION_COST', AppSettings.TRANSACTION_COST_KEY],
      ['TRANSACTIONS', AppSettings.TENANT_TRANSACTION]
    ];

    // Add standing order tab (sub-tab menu with cashaccount and security)
    baseTabsConfig.push(['STANDING_ORDERS', AppSettings.STANDING_ORDER_TAB_KEY]);

    // Convert to TabItem array
    this.tabs = baseTabsConfig.map(([label, route]) => ({
      label,
      route,
      icon: ''
    }));
  }
}
