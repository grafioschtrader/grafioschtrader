import { Component } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { SharedTabMenuComponent } from '../../lib/tabmenu/component/shared.tab.menu.component';
import { SECTOR_ADMIN_TABS } from '../sector-admin.routes';

/** Administration of classifications and keys used in look-through reports. */
@Component({
  selector: 'sector-admin-tabmenu',
  imports: [SharedTabMenuComponent, RouterOutlet],
  styles: [':host { display: block; height: 100%; }'],
  template: `
    <app-shared-tab-menu [tabs]="tabs" [defaultRoute]="tabs[0].route">
      <router-outlet />
    </app-shared-tab-menu>
  `
})
export class SectorAdminTabMenuComponent {
  readonly tabs = SECTOR_ADMIN_TABS.map(({ label, route }) => ({ label, route }));
}
