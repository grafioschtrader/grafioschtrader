import { Component, OnInit, signal, inject } from '@angular/core';
import { RouterModule } from '@angular/router';

import { SharedTabMenuComponent } from '../../tabmenu/component/shared.tab.menu.component';
import { TabItem } from '../../types/tab.item';
import { GNetService } from '../service/gnet.service';

/**
 * Tab menu component for GTNet Exchange Log.
 * Provides navigation between LAST_PRICE, HISTORICAL_PRICES, and SECURITY_METADATA logs.
 */
@Component({
  selector: 'gnet-exchange-log-tabmenu',
  imports: [SharedTabMenuComponent, RouterModule],
  template: `
    @if (tabs().length) {
      <app-shared-tab-menu [tabs]="tabs()" [defaultRoute]="defaultRoute()">
        <router-outlet />
      </app-shared-tab-menu>
    }
  `
})
export class GNetExchangeLogTabMenuComponent implements OnInit {
  private gnetService = inject(GNetService);

  /** One tab per exchange kind, known once the GTNet overview is loaded */
  readonly tabs = signal<TabItem[]>([]);
  readonly defaultRoute = signal('');

  ngOnInit(): void {
    this.gnetService.getAllGNetsWithMessages().subscribe((response) => {
      const tabs = response.exchangeKindTypes.map((kind) => ({
        label: kind.name,
        route: kind.name.toLowerCase(),
        icon: ''
      }));
      this.defaultRoute.set(tabs[0]?.route ?? '');
      this.tabs.set(tabs);
    });
  }
}
