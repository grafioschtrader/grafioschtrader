import { Component, input, signal } from '@angular/core';
import { TranslateModule } from '@ngx-translate/core';
import { TabsModule } from '@openng/optimus-ui/tabs';
import { LookThroughBondsComponent } from './look-through-bonds.component';
import { LookThroughCommoditiesComponent } from './look-through-commodities.component';
import { LookThroughCompaniesComponent } from './look-through-companies.component';
import { LookThroughCountriesComponent } from './look-through-countries.component';
import { LookThroughOverlapComponent } from './look-through-overlap.component';
import { SectorAllocationComponent } from './sector-allocation.component';

/** Tabs of the look-through view. */
type LookThroughTab = 'SECTORS' | 'COMPANIES' | 'COUNTRIES' | 'BONDS' | 'COMMODITIES' | 'OVERLAP';

/**
 * The look-through of the tenant or of one portfolio: the split across economic sectors, the companies behind the
 * held equities and funds, the countries of equity and bond issuers by asset class, the bond structure by issuer type
 * and market class, and the overlap of the funds.
 * Only the selected tab is rendered, so only its panel publishes a menu and reads data.
 */
@Component({
  selector: 'look-through',
  template: `
    <p-tabs [value]="activeTab()" (valueChange)="selectTab($event)">
      <p-tablist>
        @for (tab of tabs; track tab) {
          <p-tab [value]="tab">{{ tab | translate }}</p-tab>
        }
      </p-tablist>
    </p-tabs>
    @let tab = activeTab();
    @switch (tab) {
      @case ('SECTORS') {
        <sector-allocation [id]="id()" />
      }
      @case ('COMPANIES') {
        <look-through-companies [id]="id()" />
      }
      @case ('COUNTRIES') {
        <look-through-countries [id]="id()" />
      }
      @case ('BONDS') {
        <look-through-bonds [id]="id()" />
      }
      @case ('COMMODITIES') {
        <look-through-commodities [id]="id()" />
      }
      @case ('OVERLAP') {
        <look-through-overlap [id]="id()" />
      }
      @default never;
    }
  `,
  imports: [
    TabsModule,
    TranslateModule,
    SectorAllocationComponent,
    LookThroughCompaniesComponent,
    LookThroughCountriesComponent,
    LookThroughBondsComponent,
    LookThroughCommoditiesComponent,
    LookThroughOverlapComponent
  ]
})
export class LookThroughComponent {
  /** Portfolio of the route; absent for the tab of the client. */
  readonly id = input<number | null, unknown>(null, {
    transform: (value: unknown) => (value == null || value === '' ? null : Number(value))
  });

  readonly tabs: LookThroughTab[] = ['SECTORS', 'COMPANIES', 'COUNTRIES', 'BONDS', 'COMMODITIES', 'OVERLAP'];
  readonly activeTab = signal<LookThroughTab>('SECTORS');

  selectTab(value: unknown): void {
    if (this.tabs.includes(value as LookThroughTab)) {
      this.activeTab.set(value as LookThroughTab);
    }
  }
}
