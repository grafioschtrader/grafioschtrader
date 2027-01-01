import { FieldConfig } from '../../lib/dynamic-form/models/field.config';
import { FieldDescriptorInputAndShow } from '../../lib/dynamicfield/field.descriptor.input.and.show';
import { MenuItem } from '@openng/optimus-ui/api';
import type { Subscription } from 'rxjs';
import { MACD_AXIS, PRICE_AXIS, RSI_AXIS, SubPanelAxis } from '../model/ta-indicator.chart';

/**
 * Registry of indicator definitions for the chart.
 * Each indicator type has a definition that includes whether it's shown, menu items, and trace data.
 */
export class IndicatorDefinitions {
  defMap = new Map<TaIndicators, IndicatorDefinition>();
  idSecuritycurrency: number | null = null;

  constructor() {
    this.defMap.set(TaIndicators.SMA, new IndicatorDefinition(PRICE_AXIS));
    this.defMap.set(TaIndicators.EMA, new IndicatorDefinition(PRICE_AXIS));
    this.defMap.set(TaIndicators.BOLLINGER, new IndicatorDefinition(PRICE_AXIS));
    this.defMap.set(TaIndicators.RSI, new IndicatorDefinition(RSI_AXIS));
    this.defMap.set(TaIndicators.MACD, new IndicatorDefinition(MACD_AXIS));
  }

  /**
   * The axes of the shown oscillator indicators (like RSI and MACD), each of which requires a separate panel below the
   * main chart, from top to bottom.
   */
  getShownOscillatorAxes(): SubPanelAxis[] {
    return [...this.defMap.values()]
      .filter((iDef) => iDef.shown)
      .map((iDef) => iDef.yAxis)
      .filter((yAxis): yAxis is SubPanelAxis => yAxis !== PRICE_AXIS);
  }
}

/**
 * A indicator may have one or more traces
 */
export class IndicatorDefinition {
  shown = false;
  menuItem?: MenuItem;
  taTraceIndicatorDataList: TaTraceIndicatorData[] = [];
  /**
   * The request of the indicator values still on its way. Switching the indicator off or requesting it anew cancels
   * it, so a late answer cannot add traces to the chart that no menu state accounts for.
   */
  pendingLoad?: Subscription;

  /**
   * Creates an indicator definition.
   *
   * @param yAxis - The axis of its traces: the price axis for an overlay indicator (like SMA/EMA) displayed on the
   *                price chart, or the axis of its own panel below the price chart for an oscillator (like RSI).
   */
  constructor(public readonly yAxis: typeof PRICE_AXIS | SubPanelAxis) {}

  get isOscillator(): boolean {
    return this.yAxis !== PRICE_AXIS;
  }
}

export enum TaIndicators {
  SMA,
  EMA,
  RSI,
  BOLLINGER,
  MACD
}

export class TaEditReturn {
  constructor(
    public taIndicators: string,
    public taDynamicDataModel: any
  ) {}
}

export class TaEditParam extends TaEditReturn {
  constructor(
    taIndicators: string,
    taDynamicDataModel: any,
    public fieldConfig: FieldConfig[]
  ) {
    super(taIndicators, taDynamicDataModel);
  }
}

export interface TaIndicatorData {
  date: Date;
  value: number;
}

export interface TaTraceIndicatorData {
  taIndicator: TaIndicators;
  traceName: string;
  /** The parameters to show in brackets behind the name, absent for a trace without parameters of its own. */
  parameters: string | null;
  taIndicatorData: TaIndicatorData[];
  traceIndex?: number;
}

export interface TaFormDefinition {
  taFormList: FieldDescriptorInputAndShow[];
  defaultDataModel: any;
}
