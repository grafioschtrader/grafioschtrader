import { describe, expect, it } from 'vitest';
import type { LookThrough, LookThroughCompanyRow, LookThroughCompanyTotal } from '../../entities/view/look.through';
import type { SectorAllocation, SectorAllocationRow } from '../../entities/view/sector.allocation';
import {
  SectorAllocationView,
  SectorChartFormat,
  SectorChartSide,
  lookThroughByAssetclassChartData,
  lookThroughByCompanyChartData,
  sectorAllocationChartKind,
  sectorAllocationFigure,
  sectorAllocationHasNegativeSide
} from './sector.allocation.chart';

const FORMAT: SectorChartFormat = {
  translate: (key) => `t:${key}`,
  amount: (value) => `${value} CHF`,
  percentage: (value) => value.toFixed(2)
};

function row(
  assetclassType: string,
  rowType: string,
  sector: string | null,
  amount: number,
  percentage: number | null,
  percentageOfAssetclass: number | null
): SectorAllocationRow {
  const key = rowType === 'SECTOR' ? `/${sector}` : '';
  return {
    rowId: `${assetclassType}/${rowType}${key}`,
    assetclassType,
    rowType,
    sector,
    macroGroup: null,
    amount,
    percentage,
    percentageOfAssetclass,
    contributions: []
  };
}

function sides(
  assetclassType: string,
  amount: number,
  percentage: number | null,
  positiveAmount: number,
  negativeAmount: number,
  leverageResidual = 0
) {
  return { assetclassType, amount, percentage, positiveAmount, negativeAmount, leverageResidual };
}

/**
 * A CHF 1000 portfolio with a hedged position: technology 600, an inverse ETF that leaves equities unclassified at
 * -200 with a leverage offset of 400, cash 300 and a currency CFD at a loss of 100.
 */
function signedExample(): SectorAllocation {
  return {
    currency: 'CHF',
    denominator: 1000,
    rows: [
      row('EQUITIES', 'SECTOR', 'TECHNOLOGY', 600, 60, 75),
      row('EQUITIES', 'UNCLASSIFIED', 'UNCLASSIFIED', -200, -20, -25),
      row('EQUITIES', 'LEVERAGE_RESIDUAL', null, 400, 40, 50),
      row('CURRENCY_PAIR', 'OUTSIDE_CLASSIFICATION', null, -100, -10, 100),
      row('CURRENCY_CASH', 'CASH', null, 300, 30, 100)
    ],
    assetclassTotals: [
      sides('EQUITIES', 800, 80, 600, -200, 400),
      sides('CURRENCY_PAIR', -100, -10, 0, -100),
      sides('CURRENCY_CASH', 300, 30, 300, 0)
    ],
    positiveTotal: 900,
    negativeTotal: -300,
    leverageResidual: 400,
    coverage: { economic: 60, canonical: 60, categoryEstimate: 0, sovereign: 0, nonEquity: 0, unclassified: -20 },
    asOfFrom: null,
    asOfTo: null
  } as unknown as SectorAllocation;
}

/** The example of the specification: share 400, direct bond 100 and bond fund 500 of a CHF 1000 portfolio. */
function example(): SectorAllocation {
  return {
    currency: 'CHF',
    denominator: 1000,
    rows: [
      row('EQUITIES', 'SECTOR', 'TECHNOLOGY', 400, 40, 100),
      row('FIXED_INCOME', 'SECTOR', 'TECHNOLOGY', 200, 20, 100 / 3),
      row('FIXED_INCOME', 'SECTOR', 'SOVEREIGN', 300, 30, 50),
      row('FIXED_INCOME', 'UNCLASSIFIED', 'UNCLASSIFIED', 100, 10, 100 / 6),
      row('MULTI_ASSET', 'NON_EQUITY', 'NON_EQUITY', 0, 0, null)
    ],
    assetclassTotals: [
      sides('EQUITIES', 400, 40, 400, 0),
      sides('FIXED_INCOME', 600, 60, 600, 0),
      sides('MULTI_ASSET', 0, 0, 0, 0)
    ],
    positiveTotal: 1000,
    negativeTotal: 0,
    leverageResidual: 0,
    coverage: { economic: 60, canonical: 66.67, categoryEstimate: 0, sovereign: 30, nonEquity: 0, unclassified: 10 },
    asOfFrom: null,
    asOfTo: null
  } as unknown as SectorAllocation;
}

describe('sectorAllocationChartKind', () => {
  it('draws the chosen view, also treemap and sunburst for negative leaves and offsetting rows', () => {
    expect(sectorAllocationChartKind(example(), SectorAllocationView.SECTOR_CHART_TREEMAP)).toBe('treemap');
    expect(sectorAllocationChartKind(signedExample(), SectorAllocationView.SECTOR_CHART_SUNBURST)).toBe('sunburst');
    expect(sectorAllocationChartKind(signedExample(), SectorAllocationView.SECTOR_CHART_BAR)).toBe('bar');
  });

  it('draws nothing without rows or with only zero amounts', () => {
    expect(
      sectorAllocationChartKind({ ...example(), rows: [], denominator: 0 }, SectorAllocationView.SECTOR_CHART_TREEMAP)
    ).toBeNull();
    const zero = { ...example(), rows: [row('EQUITIES', 'SECTOR', 'ENERGY', 0, null, null)], denominator: 0 };
    expect(sectorAllocationChartKind(zero, SectorAllocationView.SECTOR_CHART_TREEMAP)).toBeNull();
  });
});

describe('sectorAllocationHasNegativeSide', () => {
  it('offers the side switch only when a leaf other than the leverage offset is negative', () => {
    expect(sectorAllocationHasNegativeSide(example())).toBe(false);
    expect(sectorAllocationHasNegativeSide(signedExample())).toBe(true);
    const residualOnly = {
      ...example(),
      rows: [...example().rows, row('EQUITIES', 'LEVERAGE_RESIDUAL', null, -50, -5, null)]
    };
    expect(sectorAllocationHasNegativeSide(residualOnly)).toBe(false);
  });
});

describe('sectorAllocationFigure', () => {
  it('builds report, asset class and leaf nodes from enum keys and leaves out zero leaves and classes', () => {
    const trace = sectorAllocationFigure(example(), 'treemap', 'Report', FORMAT, '#ffffff').data[0];
    expect(trace['ids']).toEqual([
      'REPORT',
      'EQUITIES',
      'EQUITIES/SECTOR/TECHNOLOGY',
      'FIXED_INCOME',
      'FIXED_INCOME/SECTOR/TECHNOLOGY',
      'FIXED_INCOME/SECTOR/SOVEREIGN',
      'FIXED_INCOME/UNCLASSIFIED'
    ]);
    expect(trace['parents']).toEqual([
      '',
      'REPORT',
      'EQUITIES',
      'REPORT',
      'FIXED_INCOME',
      'FIXED_INCOME',
      'FIXED_INCOME'
    ]);
    expect(trace['values']).toEqual([0, 0, 400, 0, 200, 300, 100]);
    expect(trace['labels']).toEqual([
      't:SECTOR_CHART_POSITIVE_SIDE 1000 CHF · t:SECTOR_CHART_NET 1000 CHF',
      't:EQUITIES',
      't:TECHNOLOGY',
      't:FIXED_INCOME',
      't:TECHNOLOGY',
      't:SOVEREIGN',
      't:UNCLASSIFIED'
    ]);
    expect(trace['branchvalues']).toBe('remainder');
  });

  it('draws the positive side without negative leaves and names the leverage offset in a note', () => {
    const figure = sectorAllocationFigure(signedExample(), 'treemap', 'Report', FORMAT, '#ffffff');
    const trace = figure.data[0];
    expect(trace['ids']).toEqual([
      'REPORT',
      'EQUITIES',
      'EQUITIES/SECTOR/TECHNOLOGY',
      'CURRENCY_CASH',
      'CURRENCY_CASH/CASH'
    ]);
    expect(trace['values']).toEqual([0, 0, 600, 0, 300]);
    const customdata = trace['customdata'] as string[][];
    expect(customdata[0][1]).toBe('900 CHF');
    expect(customdata[1][1]).toBe('600 CHF');
    const annotations = figure.layout['annotations'] as { text: string }[];
    expect(annotations[0].text).toBe('t:TREEMAP_NOT_SHOWN: t:LEVERAGE_RESIDUAL 400 CHF');
  });

  it('draws the negative side with absolute areas and signed labels', () => {
    const figure = sectorAllocationFigure(
      signedExample(),
      'sunburst',
      'Report',
      FORMAT,
      '#ffffff',
      SectorChartSide.NEGATIVE
    );
    const trace = figure.data[0];
    const ids = trace['ids'] as string[];
    expect(ids).toEqual([
      'REPORT',
      'EQUITIES',
      'EQUITIES/UNCLASSIFIED',
      'CURRENCY_PAIR',
      'CURRENCY_PAIR/OUTSIDE_CLASSIFICATION'
    ]);
    expect(trace['values']).toEqual([0, 0, 200, 0, 100]);
    expect((trace['labels'] as string[])[0]).toBe(
      't:SECTOR_CHART_NEGATIVE_SIDE -300 CHF · t:SECTOR_CHART_NET 1000 CHF'
    );
    const customdata = trace['customdata'] as string[][];
    expect(customdata[ids.indexOf('EQUITIES')][1]).toBe('-200 CHF');
    expect(customdata[ids.indexOf('EQUITIES/UNCLASSIFIED')][1]).toBe('-200 CHF');
    expect(customdata[ids.indexOf('EQUITIES/UNCLASSIFIED')][2]).toBe('-20.00 %');
  });

  it('returns no figure for a side without leaves but keeps every leaf of both signs in the bars', () => {
    expect(
      sectorAllocationFigure(example(), 'treemap', 'Report', FORMAT, '#ffffff', SectorChartSide.NEGATIVE).data
    ).toEqual([]);
    const bars = sectorAllocationFigure(signedExample(), 'bar', 'Report', FORMAT, '#ffffff').data[0];
    expect(bars['x']).toEqual([600, -200, 400, -100, 300]);
  });

  it('colours a sector alike in every asset class and draws borders in the surface colour', () => {
    const trace = sectorAllocationFigure(example(), 'sunburst', 'Report', FORMAT, '#123456').data[0];
    const marker = trace['marker'] as { colors: string[]; line: { color: string } };
    const ids = trace['ids'] as string[];
    const equityTechnology = marker.colors[ids.indexOf('EQUITIES/SECTOR/TECHNOLOGY')];
    expect(marker.colors[ids.indexOf('FIXED_INCOME/SECTOR/TECHNOLOGY')]).toBe(equityTechnology);
    expect(marker.colors[ids.indexOf('FIXED_INCOME/SECTOR/SOVEREIGN')]).not.toBe(equityTechnology);
    expect(marker.colors[ids.indexOf('EQUITIES')]).not.toBe(equityTechnology);
    expect(marker.line.color).toBe('#123456');
    expect(trace['type']).toBe('sunburst');
  });

  it('carries the server percentages and the translated path in customdata', () => {
    const trace = sectorAllocationFigure(example(), 'treemap', 'Report', FORMAT, '#ffffff').data[0];
    const ids = trace['ids'] as string[];
    const customdata = trace['customdata'] as string[][];
    const bondTechnology = customdata[ids.indexOf('FIXED_INCOME/SECTOR/TECHNOLOGY')];
    expect(bondTechnology[0]).toBe('Report / t:FIXED_INCOME / t:TECHNOLOGY');
    expect(bondTechnology[1]).toBe('200 CHF');
    expect(bondTechnology[2]).toBe('20.00 %');
    expect(bondTechnology[3]).toBe('t:SHARE_OF_TOTAL_PERCENTAGE: 20.00 %');
    expect(bondTechnology[4]).toBe('<br>t:SHARE_OF_ASSETCLASS_PERCENTAGE: 33.33 %');
    expect(customdata[ids.indexOf('FIXED_INCOME')][4]).toBe('');
    expect(trace['texttemplate']).toContain('%{customdata[2]}');
  });

  it('labels every bar with class and sector and omits undefined percentages', () => {
    const offsetting = {
      ...example(),
      denominator: 0,
      rows: [
        row('EQUITIES', 'SECTOR', 'TECHNOLOGY', 100, null, 100),
        row('CURRENCY_CASH', 'CASH', null, -100, null, null)
      ]
    };
    const trace = sectorAllocationFigure(offsetting, 'bar', 'Report', FORMAT, '#ffffff').data[0];
    expect(trace['y']).toEqual(['t:EQUITIES / t:TECHNOLOGY', 't:CURRENCY_CASH / t:CASH']);
    expect(trace['x']).toEqual([100, -100]);
    const customdata = trace['customdata'] as string[][];
    expect(customdata[1].slice(2)).toEqual(['', '', '']);
    expect(customdata[0][4]).toBe('<br>t:SHARE_OF_ASSETCLASS_PERCENTAGE: 100.00 %');
  });

  it('returns an empty figure when there is nothing to draw', () => {
    expect(sectorAllocationFigure(example(), null, 'Report', FORMAT, '#ffffff').data).toEqual([]);
  });
});

function companyRow(
  assetclassType: string,
  index: number,
  amount: number,
  denominator: number,
  classTotal: number
): LookThroughCompanyRow {
  return {
    rowId: `${assetclassType}/K:C${index}`,
    assetclassType,
    rowType: 'COMPANY',
    rank: index,
    netShort: amount < 0,
    companyKey: `C${index}`,
    idEquityIssue: index,
    idBondIssuer: null,
    isin: null,
    name: `Company ${index}`,
    sector: 'HEALTH_CARE',
    mixedSectors: false,
    countryCode: 'CH',
    idSecuritycurrency: null,
    logo: null,
    direct: amount,
    throughFunds: 0,
    amount,
    percentage: (amount * 100) / denominator,
    percentageOfAssetclass: (amount * 100) / classTotal,
    sources: [],
    issues: [],
    otherClasses: []
  };
}

function companyTotal(
  index: number,
  classAmounts: { assetclassType: string; amount: number }[],
  denominator: number
): LookThroughCompanyTotal {
  const amount = classAmounts.reduce((sum, entry) => sum + entry.amount, 0);
  return {
    rowId: `TOTAL/K:C${index}`,
    rowType: 'COMPANY',
    rank: index,
    netShort: amount < 0,
    companyKey: `C${index}`,
    idEquityIssue: index,
    idBondIssuer: null,
    isin: null,
    name: `Company ${index}`,
    sector: 'HEALTH_CARE',
    mixedSectors: false,
    countryCode: 'CH',
    idSecuritycurrency: null,
    logo: null,
    direct: amount,
    throughFunds: 0,
    amount,
    percentage: (amount * 100) / denominator,
    positiveAmount: classAmounts.filter((entry) => entry.amount > 0).reduce((sum, entry) => sum + entry.amount, 0),
    negativeAmount: classAmounts.filter((entry) => entry.amount < 0).reduce((sum, entry) => sum + entry.amount, 0),
    classAmounts: classAmounts.map((entry) => ({
      assetclassType: entry.assetclassType,
      amount: entry.amount,
      percentage: (entry.amount * 100) / denominator
    })),
    sources: [],
    issues: []
  };
}

function lookThroughExample(): LookThrough {
  const equities = Array.from({ length: 17 }, (_, i) => companyRow('EQUITIES', i + 1, 20 - i, 400, 264));
  const fixedIncome = [companyRow('FIXED_INCOME', 1, 100, 400, 136)];
  const totals = [
    companyTotal(
      1,
      [
        { assetclassType: 'EQUITIES', amount: 20 },
        { assetclassType: 'FIXED_INCOME', amount: 100 }
      ],
      400
    ),
    ...Array.from({ length: 16 }, (_, i) => companyTotal(i + 2, [{ assetclassType: 'EQUITIES', amount: 19 - i }], 400))
  ];
  return {
    currency: 'CHF',
    denominator: 400,
    positiveTotal: 400,
    negativeTotal: 0,
    companyTotalsPositive: 400,
    companyTotalsNegative: 0,
    leverageResidual: 0,
    includeCash: false,
    companies: [...equities, ...fixedIncome],
    assetclassTotals: [
      { ...sides('EQUITIES', 264, 66, 264, 0), concentration: {} as never },
      { ...sides('FIXED_INCOME', 136, 34, 136, 0), concentration: {} as never }
    ],
    companyTotals: totals,
    funds: [],
    closingRows: [
      {
        rowId: 'EQUITIES/FUND_REMAINDER',
        assetclassType: 'EQUITIES',
        rowType: 'FUND_REMAINDER',
        idSecuritycurrency: null,
        name: null,
        amount: 60,
        percentage: 15,
        percentageOfAssetclass: 6000 / 264,
        sources: []
      },
      {
        rowId: 'FIXED_INCOME/NON_EQUITY',
        assetclassType: 'FIXED_INCOME',
        rowType: 'NON_EQUITY',
        idSecuritycurrency: null,
        name: null,
        amount: 36,
        percentage: 9,
        percentageOfAssetclass: 3600 / 136,
        sources: []
      }
    ],
    totalClosingRows: [
      {
        rowId: 'TOTAL/FUND_REMAINDER',
        assetclassType: null,
        rowType: 'FUND_REMAINDER',
        idSecuritycurrency: null,
        name: null,
        amount: 60,
        percentage: 15,
        percentageOfAssetclass: null,
        sources: []
      },
      {
        rowId: 'TOTAL/NON_EQUITY',
        assetclassType: null,
        rowType: 'NON_EQUITY',
        idSecuritycurrency: null,
        name: null,
        amount: 36,
        percentage: 9,
        percentageOfAssetclass: null,
        sources: []
      }
    ],
    concentration: {} as never,
    unreviewedIssuers: { count: 0, amount: 0 },
    singleHoldingsMissing: false,
    asOfFrom: null,
    asOfTo: null
  } as unknown as LookThrough;
}

describe('lookThrough company charts', () => {
  it('keeps the 15 largest companies per class and groups the rest into OTHER_COMPANIES', () => {
    const data = lookThroughByAssetclassChartData(lookThroughExample());
    // 17 companies + 1 FUND_REMAINDER; the grouping is chosen when drawn
    expect(data.rows.filter((r) => r.assetclassType === 'EQUITIES')).toHaveLength(18);

    const trace = sectorAllocationFigure(data, 'treemap', 'Companies', FORMAT, '#ffffff').data[0];
    const ids = trace['ids'] as string[];
    const labels = trace['labels'] as string[];
    const values = trace['values'] as number[];
    // root, 2 classes, 15 + OTHER_COMPANIES + FUND_REMAINDER equities, 1 company + NON_EQUITY fixed income
    expect(ids).toHaveLength(1 + 2 + 17 + 2);
    expect(values[ids.indexOf('EQUITIES/OTHER_COMPANIES')]).toBe(5 + 4);
    expect(labels[ids.indexOf('EQUITIES/OTHER_COMPANIES')]).toBe('t:OTHER_COMPANIES');
    expect(labels[ids.indexOf('FIXED_INCOME/NON_EQUITY')]).toBe('t:OTHER_ASSETS');
  });

  it('chooses the 15 largest companies and OTHER_COMPANIES per side', () => {
    const lookThrough = lookThroughExample();
    // Two net short companies: on the positive side 15 long companies remain and no OTHER_COMPANIES is needed.
    lookThrough.companies[15] = companyRow('EQUITIES', 16, -30, 400, 264);
    lookThrough.companies[16] = companyRow('EQUITIES', 17, -2, 400, 264);
    const data = lookThroughByAssetclassChartData(lookThrough);
    const positive = sectorAllocationFigure(data, 'treemap', 'Companies', FORMAT, '#ffffff').data[0];
    expect(positive['ids']).not.toContain('EQUITIES/OTHER_COMPANIES');
    expect(positive['ids']).not.toContain('EQUITIES/K:C16');
    const negative = sectorAllocationFigure(data, 'treemap', 'Companies', FORMAT, '#ffffff', SectorChartSide.NEGATIVE)
      .data[0];
    expect(negative['ids']).toEqual(['REPORT', 'EQUITIES', 'EQUITIES/K:C16', 'EQUITIES/K:C17']);
    expect(negative['values']).toEqual([0, 0, 30, 2]);
  });

  it('builds a company -> asset class treemap and stacked bars for the company-total grouping', () => {
    const data = lookThroughByCompanyChartData(lookThroughExample());
    expect(data.companies).toHaveLength(17);

    const treemap = sectorAllocationFigure(data, 'treemap', 'Companies', FORMAT, '#ffffff').data[0];
    const ids = treemap['ids'] as string[];
    const parents = treemap['parents'] as string[];
    const values = treemap['values'] as number[];
    const customdata = treemap['customdata'] as string[][];
    expect(ids).toContain('TOTAL/K:C1/EQUITIES');
    expect(ids).toContain('TOTAL/K:C1/FIXED_INCOME');
    expect(parents[ids.indexOf('TOTAL/K:C1/EQUITIES')]).toBe('TOTAL/K:C1');
    expect(values[ids.indexOf('TOTAL/K:C1')]).toBe(0);
    expect(customdata[ids.indexOf('TOTAL/K:C1')][1]).toBe('120 CHF');
    expect(values[ids.indexOf('TOTAL/K:C1/EQUITIES')]).toBe(20);
    expect(values[ids.indexOf('TOTAL/K:C1/FIXED_INCOME')]).toBe(100);
    expect(values[ids.indexOf('TOTAL/OTHER_COMPANIES/EQUITIES')]).toBe(9);

    const bars = sectorAllocationFigure(data, 'bar', 'Companies', FORMAT, '#ffffff');
    expect(bars.layout['barmode']).toBe('relative');
    // 2 asset class traces (EQUITIES, FIXED_INCOME) + 1 closing rows trace
    expect(bars.data).toHaveLength(3);
    expect(bars.data[0]['name']).toBe('t:EQUITIES');
    expect(bars.data[1]['name']).toBe('t:FIXED_INCOME');
  });

  it('draws a company with a positive equity and a negative bond amount on both sides', () => {
    const lookThrough = lookThroughExample();
    lookThrough.companyTotals[0] = companyTotal(
      1,
      [
        { assetclassType: 'EQUITIES', amount: 100 },
        { assetclassType: 'FIXED_INCOME', amount: -20 }
      ],
      400
    );
    const data = lookThroughByCompanyChartData(lookThrough);
    const positive = sectorAllocationFigure(data, 'treemap', 'Companies', FORMAT, '#ffffff').data[0];
    const negative = sectorAllocationFigure(data, 'treemap', 'Companies', FORMAT, '#ffffff', SectorChartSide.NEGATIVE)
      .data[0];
    const positiveIds = positive['ids'] as string[];
    expect(positiveIds).toContain('TOTAL/K:C1/EQUITIES');
    expect(positiveIds).not.toContain('TOTAL/K:C1/FIXED_INCOME');
    expect((positive['customdata'] as string[][])[positiveIds.indexOf('TOTAL/K:C1')][1]).toBe('100 CHF');
    expect(negative['ids']).toEqual(['REPORT', 'TOTAL/K:C1', 'TOTAL/K:C1/FIXED_INCOME']);
    expect(negative['values']).toEqual([0, 0, 20]);
    expect((negative['customdata'] as string[][])[1][1]).toBe('-20 CHF');
  });
});
