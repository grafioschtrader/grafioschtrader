import { Service, signal } from '@angular/core';
import type { SectorAllocation } from '../../entities/view/sector.allocation';

/** What the sector allocation hands to its chart after every load. */
export interface SectorAllocationChartInput {
  /** Translated title of the report, also the label of the root node. */
  title: string;
  /** The loaded allocation, drawn without another valuation. */
  allocation: SectorAllocation;
}

/**
 * Couples the sector allocation of the tenant or of a portfolio with its chart in the lower display area. The view
 * publishes every loaded allocation, so an open chart follows changes of portfolio, cutoff date, cash and macro groups.
 * The latest value is kept, so a chart opened after the load still receives it.
 */
@Service()
export class SectorAllocationChartService {
  private readonly chartInputState = signal<SectorAllocationChartInput | null>(null);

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
}
