import { Component, inject } from '@angular/core';
import { RouterOutlet } from '@angular/router';
import { SharedTabMenuComponent } from '../../lib/tabmenu/component/shared.tab.menu.component';
import { TabItem } from '../../lib/types/tab.item';
import { AppSettings } from '../../shared/app.settings';
import { SimulationContextService } from '../service/simulation.context.service';

/**
 * Tabs of the rule-based trading root node: the standalone alerts, which open by default, and the comparison of the
 * replays of all simulation environments. The comparison exists only in the main tenant, because the environments
 * belong to it; inside a simulation environment the alerts are the only tab.
 */
@Component({
  template: `
    <app-shared-tab-menu [tabs]="tabs" [defaultRoute]="defaultRoute">
      <router-outlet />
    </app-shared-tab-menu>
  `,
  imports: [SharedTabMenuComponent, RouterOutlet]
})
export class AlgoOverviewTabMenuComponent {
  private readonly simulationContext = inject(SimulationContextService);

  readonly defaultRoute = AppSettings.ALGO_ALERT_TAB_KEY;
  readonly tabs: TabItem[] = [
    { label: 'ALGO_ALERTS', route: AppSettings.ALGO_ALERT_TAB_KEY, icon: '' },
    ...(this.simulationContext.isInSimulation()
      ? []
      : [{ label: 'SIMULATION_COMPARISON', route: AppSettings.SIMULATION_COMPARISON_KEY, icon: '' }])
  ];
}
