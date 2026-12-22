import { describe, expect, it } from 'vitest';
import {
  hasNonPositiveClose,
  holdingSteps,
  interpolatedClose,
  positionEventKind,
  positionEventTraces,
  totalReturnFactorAt
} from './security.chart.series';

describe('hasNonPositiveClose', () => {
  const x = ['2026-01-05', '2026-01-06', '2026-01-07'];
  const positive = { x, y: [0.01, null, 1] };

  it('allows gaps and ignores prices beyond the common comparison period', () => {
    expect(hasNonPositiveClose([positive, { x, y: [2, 1, 0] }], '2026-01-06')).toBe(false);
  });

  it.each([0, -0.01])('rejects a comparison close of %s on the last common date', (close) => {
    expect(hasNonPositiveClose([positive, { x, y: [2, close, 1] }], '2026-01-06')).toBe(true);
  });
});

const trade = (time: string, type: string, holdings: number) => ({
  transaction: { transactionTime: time, transactionType: type },
  holdingsSplitAdjusted: holdings
});

describe('holdingSteps', () => {
  const positions = [
    trade('2023-02-14T10:00:00', 'ACCUMULATE', 100),
    trade('2024-04-26T00:00:00', 'DIVIDEND', 100),
    trade('2024-09-03T00:00:00', 'ACCUMULATE', 180),
    trade('2025-11-12T00:00:00', 'REDUCE', 150)
  ];

  it('starts with the units held before the period and steps at each purchase and sale', () => {
    expect(holdingSteps(positions, '2024-01-01', '2026-10-30')).toEqual({
      x: ['2024-01-01', '2024-09-03', '2024-09-03', '2025-11-12', '2025-11-12', '2026-10-30'],
      y: [100, 100, 180, 180, 150, 150]
    });
  });

  it('draws a flat line through a period without trades while units are held', () => {
    expect(holdingSteps(positions, '2026-01-01', '2026-10-30')).toEqual({
      x: ['2026-01-01', '2026-10-30'],
      y: [150, 150]
    });
  });

  it('has no steps once everything was sold before the period', () => {
    expect(
      holdingSteps(
        [trade('2023-02-14', 'ACCUMULATE', 10), trade('2023-05-01', 'REDUCE', 0)],
        '2024-01-01',
        '2026-10-30'
      )
    ).toEqual({
      x: [],
      y: []
    });
  });
});

describe('interpolatedClose', () => {
  it('averages the nearest closes around a day without a price and falls back to the one that exists', () => {
    expect(interpolatedClose([10, null, 14], 1)).toBe(12);
    expect(interpolatedClose([10, null, null], 2)).toBe(10);
    expect(interpolatedClose([null, null], 0)).toBeNull();
  });
});

describe('totalReturnFactorAt', () => {
  it('takes the factor of the first ex-date after the day', () => {
    const factors = [
      { exDate: '2024-04-26', factor: 0.95 },
      { exDate: '2025-04-25', factor: 0.98 }
    ];
    expect(totalReturnFactorAt(factors, '2024-01-10')).toBe(0.95);
    expect(totalReturnFactorAt(factors, '2024-04-26')).toBe(0.98);
    expect(totalReturnFactorAt(factors, '2025-06-01')).toBe(1);
  });
});

describe('positionEventTraces', () => {
  const labels = {
    names: { PURCHASE: 'Buy', SALE: 'Sell', TRANSFER: 'Transfer', INCOME: 'Income', FINANCE_COST: 'Finance cost' },
    letters: { PURCHASE: 'B', SALE: 'S', TRANSFER: 'T', INCOME: 'I', FINANCE_COST: 'F' },
    describe: (e: { units: number | null; amountSC: number }) => `${e.units ?? ''}:${e.amountSC}`
  };
  const event = (date: string, transactionType: string, amountSC: number, transfer = false) => ({
    date,
    transactionType,
    units: 10,
    amountSC,
    transfer
  });

  it('maps transfer legs, income and finance costs to their own kinds', () => {
    expect(positionEventKind(event('2025-01-01', 'ACCUMULATE', 1))).toBe('PURCHASE');
    expect(positionEventKind(event('2025-01-01', 'REDUCE', 1))).toBe('SALE');
    expect(positionEventKind(event('2025-01-01', 'REDUCE', 1, true))).toBe('TRANSFER');
    expect(positionEventKind(event('2025-01-01', 'DIVIDEND', 1))).toBe('INCOME');
    expect(positionEventKind(event('2025-01-01', 'FINANCE_COST', 1))).toBe('FINANCE_COST');
  });

  it('groups the events of one kind per day and keeps every event in the hover', () => {
    const traces = positionEventTraces(
      [
        event('2025-02-01', 'DIVIDEND', 5),
        event('2025-01-02', 'ACCUMULATE', 100),
        event('2025-01-02', 'ACCUMULATE', 200),
        event('2025-01-05', 'REDUCE', 150)
      ],
      labels
    );
    expect(traces.map((t) => t.name)).toEqual(['Buy', 'Sell', 'Income']);
    expect(traces[0].x).toEqual(['2025-01-02']);
    expect(traces[0].text).toEqual(['B']);
    expect(traces[0].hovertext).toEqual(['2025-01-02 Buy<br>10:100<br>10:200']);
    expect(traces[1].x).toEqual(['2025-01-05']);
    expect(traces[2].x).toEqual(['2025-02-01']);
  });
});
