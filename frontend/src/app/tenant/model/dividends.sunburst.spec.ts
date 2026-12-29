import { describe, expect, it } from 'vitest';
import type { IncomeAssetclass } from '../../entities/view/securitydividends/security.dividends.chart';
import { dividendsSunburst } from './dividends.sunburst';

const display = {
  showAmount: false,
  currency: 'CHF',
  numberFormat: ',.2f',
  surface: '#ffffff',
  language: 'en',
  assetclasses: Array.from({ length: 9 }, (_, index) => ({
    idAssetClass: index + 1,
    categoryType: 'EQUITIES',
    subCategoryNLS: { map: { en: 'Region ' + index } },
    specialInvestmentInstrument: 'DIRECT_INVESTMENT'
  })),
  translate: (key: string) => key
};

function row(year: number, id: number, amounts: number[]): IncomeAssetclass {
  return {
    year,
    idAssetClass: id,
    netMC: Math.round(amounts.reduce((a, b) => a + b, 0) * 100) / 100,
    taxMC: 0,
    securities: amounts.map((netMC, index) => ({ idSecuritycurrency: id * 10 + index, name: 'Fund', netMC }))
  };
}

describe('annual distribution sunburst', () => {
  it('keeps every class and distinct instrument in the selected year and sums before display rounding', () => {
    const rows = [
      row(2024, 1, [900]),
      row(2025, 1, [10.002, 20.002]),
      ...Array.from({ length: 8 }, (_, i) => row(2025, i + 2, [5]))
    ];
    const { trace, excludedNegative } = dividendsSunburst(rows, 2025, display);
    expect(excludedNegative).toBe(false);
    expect(trace?.parents.filter((parent) => parent === 'category/EQUITIES')).toHaveLength(9);
    expect(new Set(trace?.ids).size).toBe(21);
    expect(trace?.values[0]).toBeCloseTo(70.004, 8);
    expect(trace?.values[1]).toBeCloseTo(70.004, 8);
    expect(trace?.values[2]).toBeCloseTo(30.004, 8);
    expect(trace?.parents.slice(3, 5)).toEqual(['class/1', 'class/1']);
    expect(trace?.values.slice(3, 5)).toEqual([20.002, 10.002]);
  });

  it('flags negative annual positions without counting reversals as positive income', () => {
    const rows = [row(2025, 1, [0, -15, 40]), row(2026, 2, [-10])];
    const { trace, excludedNegative } = dividendsSunburst(rows, 2025, display);
    expect(excludedNegative).toBe(true);
    expect(trace?.values).toEqual([40, 40, 40, 40]);
    expect(dividendsSunburst(rows, 2026, display).trace).toBeNull();
    expect(dividendsSunburst(rows, null, display)).toEqual({ trace: null, excludedNegative: false });
  });

  it('groups by category key and distinguishes identical class captions across categories', () => {
    const translations: Record<string, string> = {
      EQUITIES: 'Aktien',
      FIXED_INCOME: 'Anleihen',
      DIRECT_INVESTMENT: 'Direktanlage'
    };
    const ch = { map: { de: 'Schweiz', en: 'Switzerland' } };
    const { trace } = dividendsSunburst([row(2025, 1, [300]), row(2025, 2, [180]), row(2025, 3, [120])], 2025, {
      ...display,
      language: 'de',
      translate: (key) => translations[key] ?? key,
      assetclasses: [
        {
          idAssetClass: 1,
          categoryType: 'EQUITIES',
          subCategoryNLS: ch,
          specialInvestmentInstrument: 'DIRECT_INVESTMENT'
        },
        {
          idAssetClass: 2,
          categoryType: 'FIXED_INCOME',
          subCategoryNLS: ch,
          specialInvestmentInstrument: 'DIRECT_INVESTMENT'
        },
        { idAssetClass: 3, categoryType: 0, subCategoryNLS: { map: {} }, specialInvestmentInstrument: 1 }
      ]
    });
    if (!trace) throw new Error('Expected a sunburst');
    const index = (id: string) => trace.ids.indexOf(id);
    expect(trace.values[index('category/EQUITIES')]).toBe(420);
    expect(trace.values[index('category/FIXED_INCOME')]).toBe(180);
    expect(trace.parents[index('class/1')]).toBe('category/EQUITIES');
    expect(trace.parents[index('class/2')]).toBe('category/FIXED_INCOME');
    expect(trace.text[index('class/1')]).toBe('Schweiz / Direktanlage');
    expect(trace.text[index('class/2')]).toBe('Schweiz / Direktanlage');
    expect(trace.text[index('class/3')]).toBe('ETF');
    expect(trace.labels[index('class/1')]).toBe('Aktien / Schweiz / Direktanlage');
  });
});
