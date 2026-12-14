import { describe, expect, it } from 'vitest';
import type { LookThrough, LookThroughCompanyRow, LookThroughCompanyTotal } from '../../entities/view/look.through';
import type { SectorAllocation, SectorAllocationRow } from '../../entities/view/sector.allocation';
import {
  SectorAllocationView,
  SectorChartFormat,
  lookThroughByAssetclassChartData,
  lookThroughByCompanyChartData,
  sectorAllocationChartKind,
  sectorAllocationFigure,
  sectorAllocationHierarchyAllowed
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
      { assetclassType: 'EQUITIES', amount: 400, percentage: 40 },
      { assetclassType: 'FIXED_INCOME', amount: 600, percentage: 60 },
      { assetclassType: 'MULTI_ASSET', amount: 0, percentage: 0 }
    ],
    coverage: { economic: 60, canonical: 66.67, categoryEstimate: 0, sovereign: 30, nonEquity: 0, unclassified: 10 },
    asOfFrom: null,
    asOfTo: null
  } as unknown as SectorAllocation;
}

describe('sectorAllocationChartKind', () => {
  it('draws the chosen hierarchical view for non-negative leaves under a positive total', () => {
    expect(sectorAllocationChartKind(example(), SectorAllocationView.SECTOR_CHART_TREEMAP)).toBe('treemap');
    expect(sectorAllocationChartKind(example(), SectorAllocationView.SECTOR_CHART_SUNBURST)).toBe('sunburst');
  });

  it('draws signed bars for a negative leaf and for offsetting rows with a total of zero', () => {
    const negative = { rows: [row('EQUITIES', 'LEVERAGE_RESIDUAL', null, -50, -5, null)], denominator: 1000 };
    expect(sectorAllocationChartKind(negative, SectorAllocationView.SECTOR_CHART_TREEMAP)).toBe('bar');
    const offsetting = {
      rows: [
        row('EQUITIES', 'SECTOR', 'TECHNOLOGY', 100, null, 100),
        row('CURRENCY_CASH', 'CASH', null, -100, null, null)
      ],
      denominator: 0
    };
    expect(sectorAllocationChartKind(offsetting, SectorAllocationView.SECTOR_CHART_SUNBURST)).toBe('bar');
  });

  it('draws nothing without rows or with only zero amounts', () => {
    expect(
      sectorAllocationChartKind({ rows: [], denominator: 0 }, SectorAllocationView.SECTOR_CHART_TREEMAP)
    ).toBeNull();
    const zero = { rows: [row('EQUITIES', 'SECTOR', 'ENERGY', 0, null, null)], denominator: 0 };
    expect(sectorAllocationChartKind(zero, SectorAllocationView.SECTOR_CHART_TREEMAP)).toBeNull();
  });
});

describe('sectorAllocationHierarchyAllowed', () => {
  it('offers treemap and sunburst only for non-negative leaves under a positive total', () => {
    expect(sectorAllocationHierarchyAllowed(example())).toBe(true);
    const negative = {
      rows: [...example().rows, row('EQUITIES', 'LEVERAGE_RESIDUAL', null, -50, -5, null)],
      denominator: 950
    };
    expect(sectorAllocationHierarchyAllowed(negative)).toBe(false);
    expect(sectorAllocationHierarchyAllowed({ rows: [], denominator: 0 })).toBe(false);
  });

  it('draws bars when the user chooses them, also for an allocation a treemap could show', () => {
    expect(sectorAllocationChartKind(example(), SectorAllocationView.SECTOR_CHART_BAR)).toBe('bar');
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
    expect(trace['values']).toEqual([1000, 400, 400, 600, 200, 300, 100]);
    expect(trace['labels']).toEqual([
      'Report',
      't:EQUITIES',
      't:TECHNOLOGY',
      't:FIXED_INCOME',
      't:TECHNOLOGY',
      't:SOVEREIGN',
      't:UNCLASSIFIED'
    ]);
    expect(trace['branchvalues']).toBe('total');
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
    includeCash: false,
    companies: [...equities, ...fixedIncome],
    assetclassTotals: [
      { assetclassType: 'EQUITIES', amount: 264, percentage: 66, concentration: {} as never },
      { assetclassType: 'FIXED_INCOME', amount: 136, percentage: 34, concentration: {} as never }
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
    const eqRows = data.rows.filter((r) => r.assetclassType === 'EQUITIES');
    // 15 top companies + 1 OTHER_COMPANIES + 1 FUND_REMAINDER = 17 rows
    expect(eqRows).toHaveLength(17);
    const other = eqRows.find((r) => r.rowType === 'OTHER_COMPANIES');
    expect(other?.amount).toBe(5 + 4);
    expect(eqRows.reduce((sum, r) => sum + r.amount, 0)).toBe(264);

    const trace = sectorAllocationFigure(data, 'treemap', 'Companies', FORMAT, '#ffffff').data[0];
    const ids = trace['ids'] as string[];
    const labels = trace['labels'] as string[];
    expect(ids).toContain('EQUITIES/OTHER_COMPANIES');
    expect(labels[ids.indexOf('EQUITIES/OTHER_COMPANIES')]).toBe('t:OTHER_COMPANIES');
    expect(labels[ids.indexOf('FIXED_INCOME/NON_EQUITY')]).toBe('t:OTHER_ASSETS');
  });

  it('builds a company -> asset class treemap and stacked bars for the company-total grouping', () => {
    const data = lookThroughByCompanyChartData(lookThroughExample());
    // 15 top companies + 1 OTHER_COMPANIES = 16
    expect(data.companies).toHaveLength(16);
    const other = data.companies.find((c) => c.rowType === 'OTHER_COMPANIES');
    expect(other?.amount).toBe(5 + 4);
    expect(other?.classAmounts).toEqual([{ assetclassType: 'EQUITIES', amount: 9, percentage: 2.25 }]);

    const treemap = sectorAllocationFigure(data, 'treemap', 'Companies', FORMAT, '#ffffff').data[0];
    const ids = treemap['ids'] as string[];
    const parents = treemap['parents'] as string[];
    const values = treemap['values'] as number[];
    expect(ids).toContain('TOTAL/K:C1');
    expect(ids).toContain('TOTAL/K:C1/EQUITIES');
    expect(ids).toContain('TOTAL/K:C1/FIXED_INCOME');
    expect(parents[ids.indexOf('TOTAL/K:C1/EQUITIES')]).toBe('TOTAL/K:C1');
    expect(values[ids.indexOf('TOTAL/K:C1')]).toBe(120);
    expect(values[ids.indexOf('TOTAL/K:C1/EQUITIES')]).toBe(20);
    expect(values[ids.indexOf('TOTAL/K:C1/FIXED_INCOME')]).toBe(100);

    const bars = sectorAllocationFigure(data, 'bar', 'Companies', FORMAT, '#ffffff');
    expect(bars.layout['barmode']).toBe('relative');
    // 2 asset class traces (EQUITIES, FIXED_INCOME) + 1 closing rows trace
    expect(bars.data).toHaveLength(3);
    expect(bars.data[0]['name']).toBe('t:EQUITIES');
    expect(bars.data[1]['name']).toBe('t:FIXED_INCOME');
  });
});
