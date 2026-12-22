import { describe, expect, it } from 'vitest';
import {
  bondStructureRows,
  commodityStructureRows,
  compareBondGroups,
  compareCommodityGroups,
  compareCountryGroups,
  countryAllocationRows
} from './look.through.display';
import type {
  BondIssuerType,
  BondStructureRow,
  CommodityStructure,
  CountryAllocationRow,
  LookThrough,
  LookThroughCompanyRow,
  LookThroughCompanyTotal
} from '../../entities/view/look.through';
import type { SectorAllocation, SectorAllocationRow } from '../../entities/view/sector.allocation';
import {
  SectorAllocationView,
  SectorChartFormat,
  SectorChartSide,
  commodityStructureChartData,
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
    coverage: {
      economic: 60,
      canonical: 60,
      categoryEstimate: 0,
      sovereign: 0,
      governmentRelated: 0,
      corporateUnspecified: 0,
      nonEquity: 0,
      unclassified: -20
    },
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
    coverage: {
      economic: 60,
      canonical: 66.67,
      categoryEstimate: 0,
      sovereign: 30,
      governmentRelated: 0,
      corporateUnspecified: 0,
      nonEquity: 0,
      unclassified: 10
    },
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

function country(
  countryCode: string | null,
  marketClass: CountryAllocationRow['marketClass'],
  amount: number,
  assetclassType = 'EQUITIES'
): CountryAllocationRow {
  const rowType = countryCode ? 'COUNTRY' : 'UNKNOWN_COUNTRY';
  return {
    assetclassType,
    rowId: assetclassType + '/' + rowType + (countryCode ? '/' + countryCode : ''),
    rowType,
    countryCode,
    marketClass,
    amount,
    percentage: amount / 10,
    percentageOfAssetclass: amount / 5,
    locationOfRiskAmount: 0,
    sources: []
  };
}

describe('Country markets', () => {
  it('keeps signed subtotals with their countries after a column sort, with closing rows outside', () => {
    const rows = [
      country('US', 'DEVELOPED', 300),
      country('CH', 'DEVELOPED', -100),
      country('BR', 'EMERGING', 50),
      country('VN', 'FRONTIER', 100),
      country('KY', null, 30),
      country(null, null, 120),
      country('CH', 'DEVELOPED', 500, 'FIXED_INCOME')
    ];
    const data = {
      rows,
      assetclassTotals: [sides('EQUITIES', 500, 50, 600, -100), sides('FIXED_INCOME', 500, 50, 500, 0)]
    };
    const display = countryAllocationRows(
      data,
      (code) => code,
      (key) => key
    );
    expect(display[0]).toMatchObject({
      amount: 200,
      percentage: 20,
      percentageOfAssetclass: 40,
      sources: [],
      sourceCount: null
    });
    expect(display.at(-2)).toMatchObject({ amount: 500, marketClass: 'DEVELOPED' });
    display.sort((a, b) => a.name.localeCompare(b.name)).sort(compareCountryGroups);
    expect(display.map((r) => r.name)).toEqual([
      'DEVELOPED',
      'CH',
      'US',
      'EMERGING',
      'BR',
      'FRONTIER',
      'VN',
      'MARKET_CLASS_NONE',
      'KY',
      'UNKNOWN_COUNTRY',
      'DEVELOPED',
      'CH'
    ]);
    expect(display.filter((r) => r.rowType !== 'MARKET_CLASS').reduce((sum, row) => sum + row.amount, 0)).toBe(1000);
    expect(rows[0].amount).toBe(300);
    const noShares = countryAllocationRows(
      { ...data, rows: rows.map((r) => ({ ...r, percentage: null, percentageOfAssetclass: null })) },
      (code) => code,
      (key) => key
    );
    expect(noShares[0]).toMatchObject({ percentage: null, percentageOfAssetclass: null });
  });

  it.each(['treemap', 'sunburst'] as const)('groups only country leaves on each side of the %s', (kind) => {
    const data = {
      ...example(),
      rows: [
        country('US', 'DEVELOPED', 500),
        country('CH', 'DEVELOPED', 200),
        country('DE', 'DEVELOPED', -100),
        country('KY', null, 300),
        country(null, null, 100)
      ],
      assetclassTotals: [sides('EQUITIES', 1000, 100, 1100, -100)],
      positiveTotal: 1100,
      negativeTotal: -100
    };
    const trace = sectorAllocationFigure(data, kind, 'Countries', FORMAT, '#fff').data[0];
    const market = 'EQUITIES/MARKET_CLASS/DEVELOPED';
    const none = 'EQUITIES/MARKET_CLASS/MARKET_CLASS_NONE';
    expect(trace['parents']).toEqual(['', 'REPORT', 'EQUITIES', market, market, 'EQUITIES', none, 'EQUITIES']);
    expect(trace['values']).toEqual([0, 0, 0, 500, 200, 0, 300, 100]);
    expect((trace['customdata'] as string[][])[2][1]).toBe('700 CHF');
    const colors = (trace['marker'] as { colors: string[] }).colors;
    expect(colors[2]).not.toEqual(colors[5]);
    const negative = sectorAllocationFigure(data, kind, 'Countries', FORMAT, '#fff', SectorChartSide.NEGATIVE).data[0];
    expect(negative['ids']).toEqual(['REPORT', 'EQUITIES', market, 'EQUITIES/COUNTRY/DE']);
    expect((negative['customdata'] as string[][])[2][1]).toBe('-100 CHF');
  });
});

function bondGroup(
  issuerType: BondIssuerType | null,
  marketClass: BondStructureRow['marketClass'],
  amount: number,
  assetclassType = 'FIXED_INCOME',
  rowType = issuerType ? 'BOND_GROUP' : 'FUND_REMAINDER',
  local: number | null = issuerType ? amount : null,
  hard: number | null = issuerType ? 0 : null,
  unknown: number | null = issuerType ? 0 : null
): BondStructureRow {
  const rowId =
    rowType === 'BOND_GROUP'
      ? `${assetclassType}/BOND_GROUP/${issuerType}/${marketClass ?? 'MARKET_CLASS_NONE'}`
      : `${assetclassType}/${rowType}`;
  return {
    rowId,
    assetclassType,
    rowType,
    issuerType,
    marketClass,
    amount,
    percentage: amount / 10,
    percentageOfAssetclass: amount / 5,
    sources: [],
    localCurrencyAmount: local,
    hardCurrencyAmount: hard,
    unknownCurrencyAmount: unknown
  };
}

describe('Bond structure', () => {
  it('groups by asset class and issuer type with currency subtotals and preserves hierarchy after sorting', () => {
    const rows = [
      bondGroup('SOVEREIGN', 'DEVELOPED', 300, 'FIXED_INCOME', 'BOND_GROUP', 300, 0, 0),
      bondGroup('SOVEREIGN', 'EMERGING', 150, 'FIXED_INCOME', 'BOND_GROUP', 100, 50, 0),
      bondGroup('GOVERNMENT_RELATED', null, 100, 'FIXED_INCOME', 'BOND_GROUP', 0, 0, 100),
      bondGroup('CORPORATE', 'EMERGING', -50, 'FIXED_INCOME', 'BOND_GROUP', 0, -50, 0),
      bondGroup(null, null, 20, 'FIXED_INCOME', 'NON_BOND'),
      bondGroup(null, null, 30, 'FIXED_INCOME', 'NON_EQUITY'),
      bondGroup('CORPORATE', 'DEVELOPED', 450, 'CONVERTIBLE_BOND', 'BOND_GROUP', 400, 50, 0)
    ];
    const data = {
      rows,
      assetclassTotals: [sides('FIXED_INCOME', 550, 55, 600, -50), sides('CONVERTIBLE_BOND', 450, 45, 450, 0)]
    };
    const display = bondStructureRows(data, (key) => key);

    // SOVEREIGN header aggregates DEVELOPED (300) + EMERGING (150) including currency splits.
    expect(display[0]).toMatchObject({
      rowType: 'BOND_ISSUER_TYPE',
      name: 'SOVEREIGN',
      amount: 450,
      percentage: 45,
      percentageOfAssetclass: 90,
      localCurrencyAmount: 400,
      hardCurrencyAmount: 50,
      unknownCurrencyAmount: 0,
      sourceCount: null,
      sources: []
    });
    // Closing rows map NON_EQUITY -> OTHER_ASSETS and keep currency amounts null.
    const nonEquity = display.find((r) => r.rowType === 'NON_EQUITY');
    expect(nonEquity).toMatchObject({
      name: 'OTHER_ASSETS',
      localCurrencyAmount: null,
      hardCurrencyAmount: null,
      unknownCurrencyAmount: null
    });

    // Sorting by ascending amount keeps headers above children and preserves asset class & issuer type order.
    display.sort((a, b) => a.amount - b.amount).sort(compareBondGroups);
    expect(display.map((r) => r.name)).toEqual([
      'SOVEREIGN',
      'EMERGING',
      'DEVELOPED',
      'GOVERNMENT_RELATED',
      'MARKET_CLASS_NONE',
      'CORPORATE',
      'EMERGING',
      'NON_BOND',
      'OTHER_ASSETS',
      'CORPORATE',
      'DEVELOPED'
    ]);
    // Detail + closing rows sum to total without double-counting issuer-type headers.
    expect(display.filter((r) => r.rowType !== 'BOND_ISSUER_TYPE').reduce((sum, r) => sum + r.amount, 0)).toBe(1000);
  });

  it.each(['treemap', 'sunburst'] as const)('builds asset class -> issuer type -> market class %s', (kind) => {
    const data = {
      ...example(),
      rows: [
        bondGroup('SOVEREIGN', 'DEVELOPED', 500),
        bondGroup('SOVEREIGN', 'EMERGING', 200),
        bondGroup('CORPORATE', 'EMERGING', -100),
        bondGroup(null, null, 50, 'FIXED_INCOME', 'NON_BOND'),
        bondGroup(null, null, 150, 'FIXED_INCOME', 'LEVERAGE_RESIDUAL')
      ],
      assetclassTotals: [sides('FIXED_INCOME', 800, 100, 750, -100, 150)],
      denominator: 800,
      positiveTotal: 750,
      negativeTotal: -100,
      leverageResidual: 150
    };
    const figure = sectorAllocationFigure(data, kind, 'Bonds', FORMAT, '#fff');
    const trace = figure.data[0];
    const sov = 'FIXED_INCOME/BOND_ISSUER_TYPE/SOVEREIGN';
    expect(trace['ids']).toEqual([
      'REPORT',
      'FIXED_INCOME',
      sov,
      'FIXED_INCOME/BOND_GROUP/SOVEREIGN/DEVELOPED',
      'FIXED_INCOME/BOND_GROUP/SOVEREIGN/EMERGING',
      'FIXED_INCOME/NON_BOND'
    ]);
    expect(trace['parents']).toEqual(['', 'REPORT', 'FIXED_INCOME', sov, sov, 'FIXED_INCOME']);
    expect(trace['values']).toEqual([0, 0, 0, 500, 200, 50]);
    expect((trace['customdata'] as string[][])[2][1]).toBe('700 CHF');
    expect((figure.layout['annotations'] as { text: string }[])[0].text).toBe(
      't:TREEMAP_NOT_SHOWN: t:LEVERAGE_RESIDUAL 150 CHF'
    );

    const negative = sectorAllocationFigure(data, kind, 'Bonds', FORMAT, '#fff', SectorChartSide.NEGATIVE).data[0];
    expect(negative['ids']).toEqual([
      'REPORT',
      'FIXED_INCOME',
      'FIXED_INCOME/BOND_ISSUER_TYPE/CORPORATE',
      'FIXED_INCOME/BOND_GROUP/CORPORATE/EMERGING'
    ]);

    const bar = sectorAllocationFigure(data, 'bar', 'Bonds', FORMAT, '#fff').data[0];
    expect(bar['y']).toEqual([
      't:FIXED_INCOME / t:SOVEREIGN / t:DEVELOPED',
      't:FIXED_INCOME / t:SOVEREIGN / t:EMERGING',
      't:FIXED_INCOME / t:CORPORATE / t:EMERGING',
      't:FIXED_INCOME / t:NON_BOND',
      't:FIXED_INCOME / t:LEVERAGE_RESIDUAL'
    ]);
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

  it('builds commodity detail and groupOnly tables, two-level treemap/sunburst and descending bars', () => {
    const detail: CommodityStructure = {
      currency: 'CHF',
      groupOnly: false,
      rows: [
        {
          rowId: 'COMMODITIES/COMMODITY_TYPE/PRECIOUS_METALS/GOLD',
          rowType: 'COMMODITY_TYPE',
          commodityGroup: 'PRECIOUS_METALS',
          commodityType: 'GOLD',
          amount: 700,
          percentage: 70,
          percentageOfGroup: 87.5,
          sources: []
        },
        {
          rowId: 'COMMODITIES/COMMODITY_TYPE/PRECIOUS_METALS/OTHER',
          rowType: 'COMMODITY_TYPE',
          commodityGroup: 'PRECIOUS_METALS',
          commodityType: 'OTHER',
          amount: 100,
          percentage: 10,
          percentageOfGroup: 12.5,
          sources: []
        },
        {
          rowId: 'COMMODITIES/COMMODITY_TYPE/ENERGY/BRENT_CRUDE',
          rowType: 'COMMODITY_TYPE',
          commodityGroup: 'ENERGY',
          commodityType: 'BRENT_CRUDE',
          amount: -200,
          percentage: -20,
          percentageOfGroup: null,
          sources: []
        },
        {
          rowId: 'COMMODITIES/NON_COMMODITY',
          rowType: 'NON_COMMODITY',
          commodityGroup: null,
          commodityType: null,
          amount: 100,
          percentage: 10,
          percentageOfGroup: null,
          sources: []
        },
        {
          rowId: 'COMMODITIES/LEVERAGE_RESIDUAL',
          rowType: 'LEVERAGE_RESIDUAL',
          commodityGroup: null,
          commodityType: null,
          amount: 300,
          percentage: 30,
          percentageOfGroup: null,
          sources: []
        }
      ],
      groupTotals: [
        {
          commodityGroup: 'PRECIOUS_METALS',
          amount: 800,
          percentage: 80,
          positiveAmount: 800,
          negativeAmount: 0
        },
        {
          commodityGroup: 'ENERGY',
          amount: -200,
          percentage: -20,
          positiveAmount: 0,
          negativeAmount: -200
        }
      ],
      denominator: 1000,
      positiveTotal: 900,
      negativeTotal: -200,
      leverageResidual: 300,
      groupCoverage: 90,
      typeCoverage: 80,
      nonCommodityShare: 10,
      asOfFrom: null,
      asOfTo: null,
      undatedOrStale: { count: 0, amount: 0 },
      unconfirmed: { count: 0, amount: 0 },
      needsConfirmation: { count: 0, amount: 0 },
      recomputePending: { count: 0, amount: 0 },
      priceMissing: { count: 0, names: [] },
      historyNote: null,
      productLinks: {}
    };

    const display = commodityStructureRows(detail, (key) => `t:${key}`);
    expect(display.map((r) => [r.rowId, r.groupLabel, r.name, r.isGroupHeader])).toEqual([
      ['COMMODITIES/GROUP_HEADER/PRECIOUS_METALS', 't:PRECIOUS_METALS', '', true],
      ['COMMODITIES/COMMODITY_TYPE/PRECIOUS_METALS/GOLD', '', 't:GOLD', false],
      ['COMMODITIES/COMMODITY_TYPE/PRECIOUS_METALS/OTHER', '', 't:COMMODITY_OTHER_PRECIOUS_METALS', false],
      ['COMMODITIES/GROUP_HEADER/ENERGY', 't:ENERGY', '', true],
      ['COMMODITIES/COMMODITY_TYPE/ENERGY/BRENT_CRUDE', '', 't:BRENT_CRUDE', false],
      ['COMMODITIES/NON_COMMODITY', 't:NON_COMMODITY', '', false],
      ['COMMODITIES/LEVERAGE_RESIDUAL', 't:LEVERAGE_RESIDUAL', '', false]
    ]);
    const sorted = [...display].reverse().sort(compareCommodityGroups);
    expect(sorted[0].rowId).toBe('COMMODITIES/GROUP_HEADER/PRECIOUS_METALS');
    expect(sorted[2].rowId).toBe('COMMODITIES/COMMODITY_TYPE/PRECIOUS_METALS/OTHER');

    const chart = commodityStructureChartData(detail);
    expect(sectorAllocationHasNegativeSide(chart)).toBe(true);
    expect(sectorAllocationChartKind(chart, SectorAllocationView.SECTOR_CHART_TREEMAP)).toBe('treemap');

    const positiveFig = sectorAllocationFigure(chart, 'treemap', 't:COMMODITIES', FORMAT, '#ffffff');
    const positiveTrace = positiveFig.data[0];
    expect(positiveTrace['ids']).toEqual([
      'REPORT',
      'COMMODITY_GROUP/PRECIOUS_METALS',
      'COMMODITIES/COMMODITY_TYPE/PRECIOUS_METALS/GOLD',
      'COMMODITIES/COMMODITY_TYPE/PRECIOUS_METALS/OTHER',
      'COMMODITIES/NON_COMMODITY'
    ]);
    expect(positiveTrace['parents']).toEqual([
      '',
      'REPORT',
      'COMMODITY_GROUP/PRECIOUS_METALS',
      'COMMODITY_GROUP/PRECIOUS_METALS',
      'REPORT'
    ]);
    expect(positiveTrace['values']).toEqual([0, 0, 700, 100, 100]);
    expect(positiveFig.layout['annotations']).toBeDefined();

    const negativeTrace = sectorAllocationFigure(
      chart,
      'sunburst',
      't:COMMODITIES',
      FORMAT,
      '#ffffff',
      SectorChartSide.NEGATIVE
    ).data[0];
    expect(negativeTrace['ids']).toEqual([
      'REPORT',
      'COMMODITY_GROUP/ENERGY',
      'COMMODITIES/COMMODITY_TYPE/ENERGY/BRENT_CRUDE'
    ]);
    expect(negativeTrace['values']).toEqual([0, 0, 200]);

    const barTrace = sectorAllocationFigure(chart, 'bar', 't:COMMODITIES', FORMAT, '#ffffff').data[0];
    expect(barTrace['x']).toEqual([700, 300, 100, 100, -200]);

    // groupOnly mode produces a single level directly under REPORT.
    const grouped: CommodityStructure = {
      ...detail,
      groupOnly: true,
      rows: [
        {
          rowId: 'COMMODITIES/COMMODITY_GROUP/PRECIOUS_METALS',
          rowType: 'COMMODITY_GROUP',
          commodityGroup: 'PRECIOUS_METALS',
          commodityType: null,
          amount: 800,
          percentage: 80,
          percentageOfGroup: null,
          sources: []
        },
        {
          rowId: 'COMMODITIES/NON_COMMODITY',
          rowType: 'NON_COMMODITY',
          commodityGroup: null,
          commodityType: null,
          amount: 200,
          percentage: 20,
          percentageOfGroup: null,
          sources: []
        }
      ],
      positiveTotal: 1000,
      negativeTotal: 0,
      leverageResidual: 0
    };
    const groupedTrace = sectorAllocationFigure(
      commodityStructureChartData(grouped),
      'treemap',
      't:COMMODITIES',
      FORMAT,
      '#ffffff'
    ).data[0];
    expect(groupedTrace['ids']).toEqual([
      'REPORT',
      'COMMODITIES/COMMODITY_GROUP/PRECIOUS_METALS',
      'COMMODITIES/NON_COMMODITY'
    ]);
    expect(groupedTrace['parents']).toEqual(['', 'REPORT', 'REPORT']);
  });
});
