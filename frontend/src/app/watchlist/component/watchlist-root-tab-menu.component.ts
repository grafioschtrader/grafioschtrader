import { Component } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { SharedTabMenuComponent } from '../../lib/tabmenu/component/shared.tab.menu.component';
import { TabItem } from '../../lib/types/tab.item';
import { AppSettings } from '../../shared/app.settings';

/**
 * Tabs of the watchlist root node: the correlation matrix, which opens by default, and the instruments whose
 * connectors or product links no longer work and need a repair.
 */
@Component({
  template: `
    <app-shared-tab-menu [tabs]="tabs" [defaultRoute]="defaultRoute">
      <router-outlet />
    </app-shared-tab-menu>
  `,
  imports: [SharedTabMenuComponent, RouterOutlet]
})
export class WatchlistRootTabMenuComponent {
  readonly defaultRoute = AppSettings.CORRELATION_TAB_KEY;
  readonly tabs: TabItem[] = [
    { label: 'CORRELATION_MATRIX', route: AppSettings.CORRELATION_TAB_KEY, icon: '' },
    { label: 'INSTRUMENT_DEFECTS', route: AppSettings.INSTRUMENT_DEFECT_TAB_KEY, icon: '' }
  ];
}
