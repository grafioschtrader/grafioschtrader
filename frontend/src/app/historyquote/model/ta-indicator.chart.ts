/** Price axis of the chart, used by the indicators drawn over the prices. */
export const PRICE_AXIS = 'y';
/** Axes of the panels below the price chart; `y2` belongs to the holdings. */
export const RSI_AXIS = 'y3';
export const VOLUME_AXIS = 'y4';
export const MACD_AXIS = 'y5';

export type SubPanelAxis = typeof RSI_AXIS | typeof VOLUME_AXIS | typeof MACD_AXIS;

/** Vertical division of the chart between the prices and the panels below them, as parts of the plot height. */
export interface SubPanelLayout {
  priceDomain: [number, number];
  panelDomains: Map<SubPanelAxis, [number, number]>;
  /** Height of the range slider, which Plotly places below the lowest panel. */
  rangesliderThickness: number;
}

/** Height of an indicator panel, of the volume panel and of the gap above each, by the number of panels shown. */
const PANEL_SIZES = [
  { indicator: 0.3, volume: 0.25, gap: 0.05, rangesliderThickness: 0.05 },
  { indicator: 0.25, volume: 0.17, gap: 0.04, rangesliderThickness: 0.03 },
  { indicator: 0.19, volume: 0.13, gap: 0.04, rangesliderThickness: 0.03 }
] as const;

/**
 * Divides the height of the chart between the prices and the panels below them.
 *
 * @param panels the axes of the shown panels from top to bottom
 * @returns the division, or null without any panel, when the prices take the whole height
 */
export function layoutSubPanels(panels: readonly SubPanelAxis[]): SubPanelLayout | null {
  if (panels.length === 0) {
    return null;
  }
  const size = PANEL_SIZES[Math.min(panels.length, PANEL_SIZES.length) - 1];
  const panelDomains = new Map<SubPanelAxis, [number, number]>();
  let bottom = 0;
  [...panels].reverse().forEach((axis) => {
    const top = bottom + (axis === VOLUME_AXIS ? size.volume : size.indicator);
    panelDomains.set(axis, [bottom, top]);
    bottom = top + size.gap;
  });
  return { priceDomain: [bottom, 1], panelDomains, rangesliderThickness: size.rangesliderThickness };
}

/** Appearance of an indicator trace that is more than a plain line. */
export interface TaTraceStyle {
  /** Translation key of the name; a trace without one shows the name sent by the backend, for example `SMA`. */
  labelKey?: string;
  /** Plotly properties that replace those of the plain line. */
  trace: Record<string, unknown>;
}

const BOLLINGER_COLOR = 'rgb(127, 127, 127)';
const BOLLINGER_GROUP = { legendgroup: 'BOLLINGER' };
const HISTOGRAM_RISING = 'rgba(0, 128, 0, 0.6)';
const HISTOGRAM_FALLING = 'rgba(255, 0, 0, 0.6)';

/**
 * Chooses the appearance of an indicator trace by the name the backend gives it. The three lines of the Bollinger Bands
 * share one legend entry, which shows and hides them together; the upper band fills the area down to the lower band,
 * which the backend delivers directly before it.
 *
 * @param traceName the name of the trace, see `TaTraceIndicatorData` in the backend
 * @param values the values to be drawn, which decide the colors of the histogram bars
 * @returns the differences to a plain line
 */
export function taTraceStyle(traceName: string, values: readonly (number | null)[]): TaTraceStyle {
  switch (traceName) {
    case 'BOLLINGER_LOWER':
      return {
        labelKey: 'BOLLINGER_LOWER',
        trace: { ...BOLLINGER_GROUP, showlegend: false, line: { width: 1, color: BOLLINGER_COLOR } }
      };
    case 'BOLLINGER_UPPER':
      return {
        labelKey: 'BOLLINGER_UPPER',
        trace: {
          ...BOLLINGER_GROUP,
          showlegend: false,
          line: { width: 1, color: BOLLINGER_COLOR },
          fill: 'tonexty',
          fillcolor: 'rgba(127, 127, 127, 0.12)'
        }
      };
    case 'BOLLINGER_MIDDLE':
      return {
        labelKey: 'BOLLINGER',
        trace: { ...BOLLINGER_GROUP, line: { width: 1, color: BOLLINGER_COLOR, dash: 'dash' } }
      };
    case 'MACD':
      return { trace: { line: { width: 1, color: 'rgb(31, 119, 180)' } } };
    case 'MACD_SIGNAL':
      return { labelKey: 'MACD_SIGNAL', trace: { line: { width: 1, color: 'rgb(255, 127, 14)' } } };
    case 'MACD_HISTOGRAM':
      return {
        labelKey: 'MACD_HISTOGRAM',
        trace: {
          type: 'bar',
          mode: undefined,
          line: undefined,
          marker: { color: values.map((value) => (value != null && value < 0 ? HISTOGRAM_FALLING : HISTOGRAM_RISING)) }
        }
      };
    default:
      return { trace: {} };
  }
}
