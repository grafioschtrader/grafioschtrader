import { Component, inject } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { BaseSettings } from '../../base.settings';
import { SharedTabMenuComponent } from '../../tabmenu/component/shared.tab.menu.component';
import { ADMIN_ONLY_TABS, AdminOnlyTab } from '../admin-only-tabs';

@Component({
  selector: 'admin-only-tabmenu',
  imports: [SharedTabMenuComponent, RouterOutlet],
  styles: [':host { display: block; height: 100%; }'],
  template: `
    <app-shared-tab-menu [tabs]="tabs" [defaultRoute]="defaultRoute">
      <router-outlet />
    </app-shared-tab-menu>
  `
})
export class AdminOnlyTabMenuComponent {
  readonly defaultRoute = BaseSettings.USER_ADMIN_KEY;
  readonly tabs: AdminOnlyTab[] = [
    { order: 10, label: 'USER_SETTINGS', route: this.defaultRoute },
    { order: 20, label: 'ENTITY_LIMIT_INFO_CLASS', route: BaseSettings.ENTITY_LIMIT_KEY },
    { order: 30, label: 'CONNECTOR_API_KEY', route: BaseSettings.CONNECTOR_API_KEY_KEY },
    ...(inject(ADMIN_ONLY_TABS, { optional: true }) ?? []).flat().map((tab) => ({ ...tab }))
  ].sort((a, b) => a.order - b.order);
}
