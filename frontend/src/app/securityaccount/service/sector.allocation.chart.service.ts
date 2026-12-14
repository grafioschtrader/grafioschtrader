import { inject, Service, signal } from '@angular/core';
import { Router } from '@angular/router';
import { TranslateService } from '@ngx-translate/core';
import { BaseSettings } from '../../lib/base.settings';
import { TranslateHelper } from '../../lib/helper/translate.helper';
import { AppSettings } from '../../shared/app.settings';
import type { AllocationChartData } from '../model/sector.allocation.chart';

/** Data the active allocation tab hands to the chart after every load. */
export interface SectorAllocationChartInput {
  /** Translation key for the title of the report and the root node. */
  titleKey: 'SECTOR_ALLOCATION' | 'COUNTRIES';
  /** The loaded allocation, drawn without another valuation. */
  allocation: AllocationChartData;
}

/**
 * Connects the sector and country tabs to the same chart in the lower display area. The latest value is kept
 * so a chart opened after the load still receives it.
 */
@Service()
export class SectorAllocationChartService {
  private readonly router = inject(Router);
  private readonly chartInputState = signal<SectorAllocationChartInput | null>(null);

  /** The same menu opens the chart from either allocation. */
  readonly showMenu$ = TranslateHelper.translateMenuItems$(
    [{ label: 'SHOW_CHART', command: () => this.showChart() }],
    inject(TranslateService)
  );

  /** Latest loaded allocation; null until the view has loaded once. */
  readonly chartInput = this.chartInputState.asReadonly();

  /**
   * Publishes a newly loaded allocation.
   *
   * @param chartInput - The allocation and the title of its report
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
