import { describe, expect, it } from 'vitest';
import { layoutSubPanels, MACD_AXIS, RSI_AXIS, SubPanelAxis, VOLUME_AXIS } from './ta-indicator.chart';

describe('layoutSubPanels', () => {
  it('leaves the whole height to the prices without a panel', () => {
    expect(layoutSubPanels([])).toBeNull();
  });

  const combinations: SubPanelAxis[][] = [
    [VOLUME_AXIS],
    [RSI_AXIS],
    [MACD_AXIS],
    [VOLUME_AXIS, RSI_AXIS],
    [RSI_AXIS, MACD_AXIS],
    [VOLUME_AXIS, RSI_AXIS, MACD_AXIS]
  ];
  it.each(combinations.map((panels) => ({ panels })))(
    'stacks $panels below the prices without overlap',
    ({ panels }) => {
      const layout = layoutSubPanels(panels)!;
      const fromTop = [layout.priceDomain, ...panels.map((axis) => layout.panelDomains.get(axis)!)];
      expect(fromTop[0][1]).toBe(1);
      expect(fromTop[fromTop.length - 1][0]).toBe(0);
      for (let i = 1; i < fromTop.length; i++) {
        expect(fromTop[i][1]).toBeLessThan(fromTop[i - 1][0]);
      }
      // The prices stay the largest part of the chart.
      const heights = fromTop.map(([bottom, top]) => top - bottom);
      expect(Math.max(...heights)).toBe(heights[0]);
    }
  );
});
