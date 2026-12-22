import { inject, Service, signal } from '@angular/core';
import { Router } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { BaseSettings } from '../../lib/base.settings';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { AppSettings } from '../../shared/app.settings';
import type { ChartData } from '../model/sector.allocation.chart';

/** Data the active allocation tab hands to the chart after every load or grouping switch. */
export interface SectorAllocationChartInput {
  /** Translation key for the title of the report and the root node. */
  titleKey: 'SECTOR_ALLOCATION' | 'COUNTRIES' | 'COMPANIES' | 'BONDS' | 'COMMODITIES';
  /** The loaded allocation or company-total data, drawn without another valuation. */
  allocation: ChartData;
}

/**
 * Connects the sector, company, country and bond tabs to the same chart in the lower display area. The latest value is
 * kept so a chart opened after the load still receives it.
 */
@Service()
export class SectorAllocationChartService {
  private readonly router = inject(Router);
  private readonly chartInputState = signal<SectorAllocationChartInput | null>(null);

  /** The same menu opens the chart from any of the three tabs. */
  readonly showMenu$ = TranslateHelper.translateMenuItems$(
    [{ label: 'SHOW_CHART', command: () => this.showChart() }],
    inject(TranslateService)
  );

  /** Latest loaded chart data; null until a view has loaded once. */
  readonly chartInput = this.chartInputState.asReadonly();

  /**
   * Publishes a newly loaded or regrouped allocation.
   *
   * @param chartInput - The data and the title of its report
   */
  publish(chartInput: SectorAllocationChartInput): void {
    this.chartInputState.set(chartInput);
  }

  private showChart(): void {
    this.router.navigate([
      BaseSettings.MAINVIEW_KEY + '/',
      { outlets: { mainbottom: [AppSettings.SECTOR_ALLOCATION_CHART] } }
    ]);
  }
}
