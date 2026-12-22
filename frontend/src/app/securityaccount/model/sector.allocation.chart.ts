import type {
  BondIssuerType,
  BondStructureRow,
  CommodityStructure,
  CommodityStructureRow,
  CountryAllocationRow,
  MarketClass,
  LookThrough,
  LookThroughClassAmount,
  LookThroughCompanyRow,
  LookThroughCompanyTotal
} from '../../entities/view/look.through';
import type {
  Allocation,
  AllocationRow,
  SectorAllocationRow,
  SectorAssetclassTotal
} from '../../entities/view/sector.allocation';
import { commodityTypeLabelKey } from '../../shared/types/commodity.type';
import { lookThroughRowTypeLabel } from './look.through.display';
import { assetclassLabelKey, sectorRowLabelKey } from './sector.allocation.display';

/** A company, OTHER_COMPANIES or closing row leaf in the BY_ASSETCLASS company chart. */
export interface CompanyChartRow extends AllocationRow {
  /** Company or single-position display name, null for translated keys such as OTHER_COMPANIES or pooled closings. */
  labelName: string | null;
  /** Economic sector of a company leaf, null for OTHER_COMPANIES and closing rows. */
  sector: string | null;
}

/** The asset-class-first reports share one hierarchy and differ only in their leaves. */
type ChartLeaf = SectorAllocationRow | CountryAllocationRow | BondStructureRow | CompanyChartRow;
export interface AllocationChartData extends Pick<
  Allocation<ChartLeaf>,
  'currency' | 'denominator' | 'assetclassTotals' | 'rows' | 'positiveTotal' | 'negativeTotal' | 'leverageResidual'
> {
  /** The company rows of each class are reduced to the 15 largest and one OTHER_COMPANIES leaf when drawn. */
  groupCompanies?: boolean;
}

/** One company (or OTHER_COMPANIES) node in the BY_COMPANY hierarchy: company -> asset class. */
export interface CompanyTotalChartNode {
  rowId: string;
  rowType: string;
  labelName: string | null;
  sector: string | null;
  amount: number;
  percentage: number | null;
  /** Sum of the positive class amounts, the node on the positive side. */
  positiveAmount: number;
  /** Signed sum of the negative class amounts, the node on the negative side. */
  negativeAmount: number;
  classAmounts: LookThroughClassAmount[];
}

/** Chart input for the Total-per-company grouping: company -> asset class, plus pooled closing rows. */
export interface CompanyTotalChartData {
  kind: 'companyTotals';
  currency: string;
  denominator: number;
  /** Every company with a class amount; the 15 largest and OTHER_COMPANIES are chosen when drawn. */
  companies: CompanyTotalChartNode[];
  closingRows: CompanyChartRow[];
  /** Asset classes in report order, for the class amounts of OTHER_COMPANIES. */
  classOrder: (string | null)[];
  positiveTotal: number;
  negativeTotal: number;
  leverageResidual: number;
}

/** Chart input for the Commodities look-through tab: CommodityGroup -> CommodityType (or flat groups) + closings. */
export interface CommodityStructureChartData extends Pick<
  CommodityStructure,
  | 'currency'
  | 'groupOnly'
  | 'rows'
  | 'groupTotals'
  | 'denominator'
  | 'positiveTotal'
  | 'negativeTotal'
  | 'leverageResidual'
> {
  kind: 'commodities';
}

/** Either an asset-class-first allocation, companies totalled across classes, or a commodity breakdown. */
export type ChartData = AllocationChartData | CompanyTotalChartData | CommodityStructureChartData;

/** The views the user can choose; the keys are also their translation keys. */
export enum SectorAllocationView {
  SECTOR_CHART_TREEMAP = 'SECTOR_CHART_TREEMAP',
  SECTOR_CHART_SUNBURST = 'SECTOR_CHART_SUNBURST',
  SECTOR_CHART_BAR = 'SECTOR_CHART_BAR'
}

/**
 * The side of the allocation that treemap and sunburst draw. A leaf is the net amount of its long and short
 * contributions; the positive side holds the leaves above zero, the negative side those below.
 */
export enum SectorChartSide {
  POSITIVE = 'POSITIVE',
  NEGATIVE = 'NEGATIVE'
}

/** The trace that represents an allocation: a hierarchical view, signed bars, or null when there is nothing to draw. */
export type SectorAllocationChartKind = 'treemap' | 'sunburst' | 'bar' | null;

/** Formatting and translation the figure needs; passed in, so the mapping stays a pure function. */
export interface SectorChartFormat {
  /** Translates an NLS key. */
  translate: (key: string) => string;
  /** Resolves an ISO code to the same country name as in the table. */
  countryName?: (code: string) => string;
  /** Formats an amount followed by the reporting currency. */
  amount: (value: number) => string;
  /** Formats percentage points, without the percent sign. */
  percentage: (value: number) => string;
}

/** A Plotly figure built from the allocation. */
export interface SectorAllocationFigure {
  data: Record<string, unknown>[];
  layout: Record<string, unknown>;
}

/** Id of the root node of the hierarchical views. */
const ROOT_ID = 'REPORT';
/** Maximum number of individual companies per class (or overall) before grouping the rest into OTHER_COMPANIES. */
const TOP_COMPANIES = 15;
/** Reconciles account value and exposure; drawn as a bar, named in a note below treemap and sunburst. */
const LEVERAGE_RESIDUAL = 'LEVERAGE_RESIDUAL';
/** Row types of a company leaf in the BY_ASSETCLASS company chart. */
const COMPANY_ROW_TYPES = new Set(['COMPANY', 'LISTING', 'BOND_ISSUER']);

/**
 * Colour of each sector, macro group and kind of row. A sector keeps its colour in every asset class, so the
 * Technology tile of the equities and of the bonds look alike.
 */
const SECTOR_COLORS: Record<string, string> = {
  ENERGY: '#b5651d',
  MATERIALS: '#8c6d31',
  INDUSTRIALS: '#5b7aa6',
  CONSUMER_CYCLICAL: '#e07b39',
  CONSUMER_DEFENSIVE: '#4f9d69',
  HEALTH_CARE: '#d1495b',
  FINANCIALS: '#2a78d6',
  TECHNOLOGY: '#7b4fc9',
  COMMUNICATION: '#c74fa8',
  UTILITIES: '#2aa1a8',
  REAL_ESTATE: '#a3803c',
  CYCLICAL: '#e07b39',
  DEFENSIVE: '#4f9d69',
  SENSITIVE: '#7b4fc9',
  SOVEREIGN: '#3d5a80',
  GOVERNMENT_RELATED: '#527d96',
  CORPORATE: '#7185ad',
  CORPORATE_UNSPECIFIED: '#7185ad',
  UNKNOWN: '#adb5bd',
  NON_BOND: '#8d99ae',
  NON_EQUITY: '#8d99ae',
  UNCLASSIFIED: '#adb5bd',
  UNKNOWN_COUNTRY: '#adb5bd',
  OTHER_COMPANIES: '#9aa5b1',
  FUND_REMAINDER: '#adb5bd',
  PRIVATE_POSITION: '#8f9bb3',
  NOT_IDENTIFIED: '#b8c0cc',
  LEVERAGE_RESIDUAL: '#c9a227',
  OUTSIDE_CLASSIFICATION: '#6c757d',
  CASH: '#57a773'
};

const MARKET_COLORS: Record<MarketClass | 'MARKET_CLASS_NONE', string> = {
  DEVELOPED: '#487fa8',
  EMERGING: '#359181',
  FRONTIER: '#c5813b',
  MARKET_CLASS_NONE: '#919aa7'
};

/** Consistent palette per commodity group and closing row type. */
const COMMODITY_GROUP_COLORS: Record<string, string> = {
  PRECIOUS_METALS: '#c9a227',
  ENERGY: '#b5651d',
  INDUSTRIAL_METALS: '#5b7aa6',
  AGRICULTURE: '#4f9d69',
  LIVESTOCK: '#a3803c',
  NON_COMMODITY: '#8d99ae',
  UNCLASSIFIED: '#adb5bd',
  LEVERAGE_RESIDUAL: '#c9a227',
  OUTSIDE_CLASSIFICATION: '#6c757d'
};

/** Neutral colours of the asset class nodes in asset-class-first treemaps, used in order of appearance. */
const ASSETCLASS_COLORS = ['#cfd8e3', '#d9cfe3', '#cfe3d6', '#e3dccf', '#e3cfd3', '#cfe0e3', '#dfe3cf', '#d6d6d6'];

/** Distinct colours per reporting asset class for company -> asset class tiles and stacked bars. */
const CLASS_STACK_COLORS: Record<string, string> = {
  EQUITIES: '#2a78d6',
  FIXED_INCOME: '#4f9d69',
  CONVERTIBLE_BOND: '#e07b39',
  MULTI_ASSET: '#7b4fc9',
  COMMODITIES: '#b5651d',
  REAL_ESTATE: '#a3803c',
  MONEY_MARKET: '#2aa1a8',
  CREDIT_DERIVATIVE: '#c74fa8',
  CURRENCY_PAIR: '#6c757d',
  CURRENCY_CASH: '#57a773',
  CURRENCY_FOREIGN: '#8d99ae'
};

/** Colour of the root node. */
const ROOT_COLOR = '#e9ecef';

function isCompanyTotals(data: Pick<ChartData, 'denominator'> & { kind?: string }): data is CompanyTotalChartData {
  return data.kind === 'companyTotals';
}

function isCommodityStructure(
  data: Pick<ChartData, 'denominator'> & { kind?: string }
): data is CommodityStructureChartData {
  return data.kind === 'commodities';
}

/** Adapts a CommodityStructure response to the shared chart union. */
export function commodityStructureChartData(structure: CommodityStructure): CommodityStructureChartData {
  return {
    kind: 'commodities',
    currency: structure.currency,
    groupOnly: structure.groupOnly,
    rows: structure.rows,
    groupTotals: structure.groupTotals,
    denominator: structure.denominator,
    positiveTotal: structure.positiveTotal,
    negativeTotal: structure.negativeTotal,
    leverageResidual: structure.leverageResidual
  };
}

function classStackColor(assetclassType: string | null): string {
  return (assetclassType && CLASS_STACK_COLORS[assetclassType]) || SECTOR_COLORS['UNCLASSIFIED'];
}

/** Share of the denominator in percentage points, null when the denominator is not positive. */
function share(amount: number, denominator: number): number | null {
  return denominator > 0 ? (amount * 100) / denominator : null;
}

/** Whether a signed amount is drawn on the given side; an amount of zero is on neither. */
function onSide(amount: number, side: SectorChartSide): boolean {
  return side === SectorChartSide.POSITIVE ? amount > 0 : amount < 0;
}

/**
 * Selects the {@link TOP_COMPANIES} entries with the largest absolute amount, preserving their display order, and
 * returns the remaining entries separately.
 */
function splitTopCompanies<T extends { amount: number }>(items: T[]): { top: T[]; rest: T[] } {
  const nonZero = items.filter((item) => item.amount !== 0);
  if (nonZero.length <= TOP_COMPANIES) {
    return { top: nonZero, rest: [] };
  }
  const topIndices = new Set(
    nonZero
      .map((item, index) => ({ index, abs: Math.abs(item.amount) }))
      .sort((a, b) => b.abs - a.abs || a.index - b.index)
      .slice(0, TOP_COMPANIES)
      .map((entry) => entry.index)
  );
  const top: T[] = [];
  const rest: T[] = [];
  nonZero.forEach((item, index) => (topIndices.has(index) ? top.push(item) : rest.push(item)));
  return { top, rest };
}

/**
 * Adapts a look-through response to the shared asset-class-first chart model: every company of a class and the
 * closing rows of the class. The 15 companies with the largest absolute amount and one OTHER_COMPANIES leaf for the
 * rest are chosen when drawn, per side for treemap and sunburst.
 */
export function lookThroughByAssetclassChartData(lookThrough: LookThrough): AllocationChartData {
  const rows: CompanyChartRow[] = [];
  const assetclassTotals: SectorAssetclassTotal[] = lookThrough.assetclassTotals.map((total) => ({
    assetclassType: total.assetclassType,
    amount: total.amount,
    percentage: total.percentage,
    positiveAmount: total.positiveAmount,
    negativeAmount: total.negativeAmount,
    leverageResidual: total.leverageResidual
  }));
  for (const total of lookThrough.assetclassTotals) {
    const cls = total.assetclassType;
    lookThrough.companies
      .filter((company) => company.assetclassType === cls && company.amount !== 0)
      .forEach((company: LookThroughCompanyRow) =>
        rows.push({
          rowId: company.rowId,
          assetclassType: cls,
          rowType: company.rowType,
          labelName: company.name ?? company.isin,
          sector: company.sector,
          amount: company.amount,
          percentage: company.percentage,
          percentageOfAssetclass: company.percentageOfAssetclass
        })
      );
    lookThrough.closingRows
      .filter((row) => row.assetclassType === cls && row.amount !== 0)
      .forEach((row) =>
        rows.push({
          rowId: row.rowId,
          assetclassType: cls,
          rowType: row.rowType,
          labelName: row.name,
          sector: null,
          amount: row.amount,
          percentage: row.percentage,
          percentageOfAssetclass: row.percentageOfAssetclass
        })
      );
  }
  return {
    currency: lookThrough.currency,
    denominator: lookThrough.denominator,
    assetclassTotals,
    rows,
    positiveTotal: lookThrough.positiveTotal,
    negativeTotal: lookThrough.negativeTotal,
    leverageResidual: lookThrough.leverageResidual,
    groupCompanies: true
  };
}

/**
 * Adapts a look-through response to the company-first chart model: every company with its class amounts and the
 * pooled closing rows. The 15 companies with the largest absolute amount and one OTHER_COMPANIES node for the rest are
 * chosen when drawn, per side for treemap and sunburst.
 */
export function lookThroughByCompanyChartData(lookThrough: LookThrough): CompanyTotalChartData {
  const companies: CompanyTotalChartNode[] = lookThrough.companyTotals
    .map((company: LookThroughCompanyTotal) => ({
      rowId: company.rowId,
      rowType: company.rowType,
      labelName: company.name ?? company.isin,
      sector: company.sector,
      amount: company.amount,
      percentage: company.percentage,
      positiveAmount: company.positiveAmount,
      negativeAmount: company.negativeAmount,
      classAmounts: company.classAmounts.filter((ca) => ca.amount !== 0)
    }))
    .filter((company) => company.classAmounts.length > 0);
  const closingRows: CompanyChartRow[] = lookThrough.totalClosingRows
    .filter((row) => row.amount !== 0)
    .map((row) => ({
      rowId: row.rowId,
      assetclassType: row.assetclassType,
      rowType: row.rowType,
      labelName: row.name,
      sector: null,
      amount: row.amount,
      percentage: row.percentage,
      percentageOfAssetclass: null
    }));
  return {
    kind: 'companyTotals',
    currency: lookThrough.currency,
    denominator: lookThrough.denominator,
    companies,
    closingRows,
    classOrder: lookThrough.assetclassTotals.map((t) => t.assetclassType),
    positiveTotal: lookThrough.companyTotalsPositive,
    negativeTotal: lookThrough.companyTotalsNegative,
    leverageResidual: lookThrough.leverageResidual
  };
}

/**
 * Tells whether the allocation has a leaf on the negative side, so that the switch between the two sides of treemap
 * and sunburst is offered. The leverage residual is on no side and does not count.
 *
 * @param allocation - The allocation as the server delivered it
 * @returns True when a leaf other than the leverage residual is below zero
 */
export function sectorAllocationHasNegativeSide(allocation: ChartData): boolean {
  return sideLeafCount(allocation, SectorChartSide.NEGATIVE) > 0;
}

/**
 * Tells whether the chosen side has a leaf to draw.
 *
 * @param allocation - The allocation as the server delivered it
 * @param side - The side shown in treemap and sunburst
 * @returns True when at least one leaf other than the leverage residual lies on this side
 */
export function sectorAllocationSideHasLeaves(allocation: ChartData, side: SectorChartSide): boolean {
  return sideLeafCount(allocation, side) > 0;
}

function sideLeafCount(allocation: ChartData, side: SectorChartSide): number {
  if (isCompanyTotals(allocation)) {
    return (
      allocation.companies.filter((c) => c.classAmounts.some((ca) => onSide(ca.amount, side))).length +
      allocation.closingRows.filter((r) => r.rowType !== LEVERAGE_RESIDUAL && onSide(r.amount, side)).length
    );
  }
  return allocation.rows.filter((row) => row.rowType !== LEVERAGE_RESIDUAL && onSide(row.amount, side)).length;
}

/**
 * Chooses the trace for the rows of an allocation. Treemap and sunburst are always available; they draw one side at a
 * time, chosen with {@link SectorChartSide}.
 *
 * @param allocation - The allocation as the server delivered it
 * @param view - The view the user chose
 * @returns The trace to draw, or null for no rows or only zero amounts
 */
export function sectorAllocationChartKind(
  allocation: ChartData,
  view: SectorAllocationView
): SectorAllocationChartKind {
  const empty = isCompanyTotals(allocation)
    ? allocation.companies.every((c) => c.classAmounts.every((ca) => ca.amount === 0)) &&
      allocation.closingRows.every((r) => r.amount === 0)
    : allocation.rows.every((row) => row.amount === 0);
  if (empty) {
    return null;
  }
  if (view === SectorAllocationView.SECTOR_CHART_BAR) {
    return 'bar';
  }
  return view === SectorAllocationView.SECTOR_CHART_SUNBURST ? 'sunburst' : 'treemap';
}

/** A country keeps its hue across asset classes, portfolios and changes of rank. */
function leafColor(row: ChartLeaf): string {
  if ('countryCode' in row && row.countryCode) {
    const code = row.countryCode.charCodeAt(0) * 26 + row.countryCode.charCodeAt(1);
    return `hsl(${(code * 137) % 360}, 48%, 51%)`;
  }
  if ('issuerType' in row && row.rowType === 'BOND_GROUP') {
    return MARKET_COLORS[row.marketClass ?? 'MARKET_CLASS_NONE'];
  }
  if ('labelName' in row) {
    const key = row.sector ?? row.rowType;
    return SECTOR_COLORS[key] ?? SECTOR_COLORS['UNCLASSIFIED'];
  }
  const key = 'contributions' in row ? (row.sector ?? row.macroGroup ?? row.rowType) : row.rowType;
  return SECTOR_COLORS[key] ?? SECTOR_COLORS['UNCLASSIFIED'];
}

/** Localise the leaf independently of its stable id. */
function leafLabel(row: ChartLeaf, format: SectorChartFormat): string {
  if ('countryCode' in row && row.countryCode) {
    return format.countryName?.(row.countryCode) ?? row.countryCode;
  }
  if ('issuerType' in row) {
    return row.rowType === 'BOND_GROUP'
      ? format.translate(row.marketClass ?? 'MARKET_CLASS_NONE')
      : format.translate(lookThroughRowTypeLabel(row.rowType));
  }
  if ('labelName' in row) {
    if (COMPANY_ROW_TYPES.has(row.rowType)) {
      return row.labelName ?? format.translate(row.rowType);
    }
    const typeLabel = format.translate(lookThroughRowTypeLabel(row.rowType));
    return row.labelName ? `${typeLabel}: ${row.labelName}` : typeLabel;
  }
  return format.translate('contributions' in row ? sectorRowLabelKey(row) : row.rowType);
}

function companyTotalLabel(node: CompanyTotalChartNode, format: SectorChartFormat): string {
  return node.labelName ?? format.translate(node.rowType);
}

/**
 * Reduces the company rows of each class to the 15 largest by absolute amount and one OTHER_COMPANIES row for the rest,
 * followed by the other rows of the class. Without company grouping the rows are returned unchanged.
 */
function groupClassCompanies(allocation: AllocationChartData, rows: ChartLeaf[]): ChartLeaf[] {
  if (!allocation.groupCompanies) {
    return rows;
  }
  const grouped: ChartLeaf[] = [];
  for (const total of allocation.assetclassTotals) {
    const cls = total.assetclassType;
    const ofClass = rows.filter((row) => row.assetclassType === cls);
    const { top, rest } = splitTopCompanies(ofClass.filter((row) => COMPANY_ROW_TYPES.has(row.rowType)));
    grouped.push(...top);
    const restAmount = rest.reduce((sum, row) => sum + row.amount, 0);
    if (restAmount !== 0) {
      grouped.push({
        rowId: `${assetclassNodeId(cls)}/OTHER_COMPANIES`,
        assetclassType: cls,
        rowType: 'OTHER_COMPANIES',
        labelName: null,
        sector: null,
        amount: restAmount,
        percentage: share(restAmount, allocation.denominator),
        percentageOfAssetclass: total.amount > 0 ? (restAmount * 100) / total.amount : null
      });
    }
    grouped.push(...ofClass.filter((row) => !COMPANY_ROW_TYPES.has(row.rowType)));
  }
  return grouped;
}

/**
 * The 15 companies with the largest absolute amount and one OTHER_COMPANIES node that sums the class amounts of the
 * rest per class.
 */
function groupCompanyTotals(nodes: CompanyTotalChartNode[], data: CompanyTotalChartData): CompanyTotalChartNode[] {
  const { top, rest } = splitTopCompanies(nodes);
  if (rest.length === 0) {
    return top;
  }
  const byClass = new Map<string | null, number>();
  rest.forEach((company) =>
    company.classAmounts.forEach((ca) =>
      byClass.set(ca.assetclassType, (byClass.get(ca.assetclassType) ?? 0) + ca.amount)
    )
  );
  const restClasses: LookThroughClassAmount[] = [...byClass.entries()]
    .filter(([, amount]) => amount !== 0)
    .sort(([a], [b]) => data.classOrder.indexOf(a) - data.classOrder.indexOf(b))
    .map(([assetclassType, amount]) => ({ assetclassType, amount, percentage: share(amount, data.denominator) }));
  const restAmount = rest.reduce((sum, item) => sum + item.amount, 0);
  if (restAmount === 0 && restClasses.length === 0) {
    return top;
  }
  return [
    ...top,
    {
      rowId: 'TOTAL/OTHER_COMPANIES',
      rowType: 'OTHER_COMPANIES',
      labelName: null,
      sector: null,
      amount: restAmount,
      percentage: share(restAmount, data.denominator),
      positiveAmount: rest.reduce((sum, item) => sum + item.positiveAmount, 0),
      negativeAmount: rest.reduce((sum, item) => sum + item.negativeAmount, 0),
      classAmounts: restClasses
    }
  ];
}

/** Each company reduced to its class amounts on one side, with the amount of that side. */
function companySideNodes(data: CompanyTotalChartData, side: SectorChartSide): CompanyTotalChartNode[] {
  return data.companies
    .map((company) => {
      const amount = side === SectorChartSide.POSITIVE ? company.positiveAmount : company.negativeAmount;
      return {
        ...company,
        amount,
        percentage: share(amount, data.denominator),
        classAmounts: company.classAmounts.filter((ca) => onSide(ca.amount, side))
      };
    })
    .filter((company) => company.classAmounts.length > 0);
}

/**
 * Builds the Plotly figure for any of the three views (treemap, sunburst or signed bars), supporting both
 * asset-class-first hierarchies (sectors, countries, companies by asset class) and the company -> asset class
 * hierarchy of the Total-per-company grouping. Treemap and sunburst draw the leaves of one side with their absolute
 * amount as area and the signed amount as text; the leverage residual is named in a note below the plot. The bars
 * show every leaf of both signs.
 *
 * @param allocation - The allocation or company-total data
 * @param kind - The kind returned by {@link sectorAllocationChartKind}; null, or a side without leaves for treemap and
 *   sunburst, yields an empty figure
 * @param title - Title of the report, the first part of every hover path
 * @param format - Translation and number formatting
 * @param lineColor - Background of the active theme, drawn as the border between tiles
 * @param side - The side drawn by treemap and sunburst; ignored by the bars
 * @returns Data and layout for Plotly
 */
export function sectorAllocationFigure(
  allocation: ChartData,
  kind: SectorAllocationChartKind,
  title: string,
  format: SectorChartFormat,
  lineColor: string,
  side: SectorChartSide = SectorChartSide.POSITIVE
): SectorAllocationFigure {
  const layout: Record<string, unknown> = { title: { text: title, font: { size: 15 } } };
  if (kind === 'treemap' || kind === 'sunburst') {
    if (!sectorAllocationSideHasLeaves(allocation, side)) {
      return { data: [], layout };
    }
    const trace = isCompanyTotals(allocation)
      ? companyTotalHierarchyTrace(allocation, kind, title, format, lineColor, side)
      : isCommodityStructure(allocation)
        ? commodityHierarchyTrace(allocation, kind, title, format, lineColor, side)
        : hierarchyTrace(allocation, kind, title, format, lineColor, side);
    const note = residualNote(allocation.leverageResidual, format);
    return {
      data: [trace],
      layout: {
        ...layout,
        margin: { t: 50, l: 10, r: 10, b: note ? 50 : 10 },
        ...(note ? { annotations: [note] } : {})
      }
    };
  }
  if (kind !== 'bar') {
    return { data: [], layout };
  }
  if (isCompanyTotals(allocation)) {
    const { traces, yLabels } = companyTotalBarTraces(allocation, format);
    return {
      data: traces,
      layout: {
        ...layout,
        barmode: 'relative',
        margin: { t: 50, r: 10, b: 40 },
        xaxis: { zeroline: true },
        yaxis: { automargin: true, autorange: 'reversed', categoryorder: 'array', categoryarray: yLabels }
      }
    };
  }
  if (isCommodityStructure(allocation)) {
    return { data: [commodityBarTrace(allocation, format)], layout: { ...layout, ...barLayout() } };
  }
  return { data: [barTrace(allocation, format)], layout: { ...layout, ...barLayout() } };
}

/** The leverage residual below treemap and sunburst, so that the sides still reconcile with the net total. */
function residualNote(leverageResidual: number, format: SectorChartFormat): Record<string, unknown> | null {
  if (leverageResidual === 0) {
    return null;
  }
  return {
    text:
      `${format.translate('TREEMAP_NOT_SHOWN')}: ${format.translate(LEVERAGE_RESIDUAL)} ` +
      format.amount(leverageResidual),
    showarrow: false,
    xref: 'paper',
    yref: 'paper',
    x: 0,
    y: 0,
    xanchor: 'left',
    yanchor: 'top',
    yshift: -10,
    align: 'left'
  };
}

/** Root of a side: its name and signed amount followed by the net total, e.g. "Positive side 132 000 · Net 100 000". */
function rootLabel(side: SectorChartSide, sideTotal: number, denominator: number, format: SectorChartFormat): string {
  const sideKey = side === SectorChartSide.POSITIVE ? 'SECTOR_CHART_POSITIVE_SIDE' : 'SECTOR_CHART_NEGATIVE_SIDE';
  return (
    `${format.translate(sideKey)} ${format.amount(sideTotal)} · ` +
    `${format.translate('SECTOR_CHART_NET')} ${format.amount(denominator)}`
  );
}

/** Collects the nodes of a hierarchical trace; every parent has the value 0 and Plotly sums its children. */
class HierarchyNodes {
  readonly ids: string[] = [];
  readonly parents: string[] = [];
  readonly labels: string[] = [];
  readonly values: number[] = [];
  readonly colors: string[] = [];
  readonly customdata: string[][] = [];

  add(id: string, parent: string, label: string, value: number, color: string, customdata: string[]): void {
    this.ids.push(id);
    this.parents.push(parent);
    this.labels.push(label);
    this.values.push(value);
    this.colors.push(color);
    this.customdata.push(customdata);
  }
}

function hierarchyTrace(
  allocation: AllocationChartData,
  kind: 'treemap' | 'sunburst',
  title: string,
  format: SectorChartFormat,
  lineColor: string,
  side: SectorChartSide
): Record<string, unknown> {
  const positive = side === SectorChartSide.POSITIVE;
  const sideTotal = positive ? allocation.positiveTotal : allocation.negativeTotal;
  const leaves = groupClassCompanies(
    allocation,
    allocation.rows.filter((row) => row.rowType !== LEVERAGE_RESIDUAL && onSide(row.amount, side))
  );
  const nodes = new HierarchyNodes();
  nodes.add(
    ROOT_ID,
    '',
    rootLabel(side, sideTotal, allocation.denominator, format),
    0,
    ROOT_COLOR,
    nodeCustomData(title, sideTotal, share(sideTotal, allocation.denominator), null, format)
  );
  let classIndex = 0;
  for (const total of allocation.assetclassTotals) {
    const classLeaves = leaves.filter((row) => row.assetclassType === total.assetclassType);
    if (classLeaves.length === 0) {
      continue;
    }
    const classId = assetclassNodeId(total.assetclassType);
    const classLabel = format.translate(assetclassLabelKey(total.assetclassType));
    const classAmount = positive ? total.positiveAmount : total.negativeAmount;
    nodes.add(
      classId,
      ROOT_ID,
      classLabel,
      0,
      ASSETCLASS_COLORS[classIndex++ % ASSETCLASS_COLORS.length],
      nodeCustomData(`${title} / ${classLabel}`, classAmount, share(classAmount, allocation.denominator), null, format)
    );
    // Sum only leaves drawn on this side. Closing rows stay directly under the asset class.
    const markets = new Map<MarketClass | 'MARKET_CLASS_NONE', number>();
    const issuerTypes = new Map<BondIssuerType, number>();
    for (const row of classLeaves) {
      if (row.rowType === 'COUNTRY' && 'countryCode' in row) {
        const key = row.marketClass ?? 'MARKET_CLASS_NONE';
        markets.set(key, (markets.get(key) ?? 0) + row.amount);
      } else if (row.rowType === 'BOND_GROUP' && 'issuerType' in row && row.issuerType != null) {
        issuerTypes.set(row.issuerType, (issuerTypes.get(row.issuerType) ?? 0) + row.amount);
      }
    }
    const classPath = title + ' / ' + classLabel;
    classLeaves.forEach((row) => {
      const label = leafLabel(row, format);
      let parent = classId;
      let path = classPath;
      if (row.rowType === 'COUNTRY' && 'countryCode' in row) {
        const key = row.marketClass ?? 'MARKET_CLASS_NONE';
        const marketLabel = format.translate(key);
        parent = classId + '/MARKET_CLASS/' + key;
        path += ' / ' + marketLabel;
        const amount = markets.get(key);
        if (amount != null) {
          nodes.add(
            parent,
            classId,
            marketLabel,
            0,
            MARKET_COLORS[key],
            nodeCustomData(path, amount, share(amount, allocation.denominator), null, format)
          );
          markets.delete(key);
        }
      } else if (row.rowType === 'BOND_GROUP' && 'issuerType' in row && row.issuerType != null) {
        const issuerKey = row.issuerType;
        const issuerLabel = format.translate(issuerKey);
        parent = classId + '/BOND_ISSUER_TYPE/' + issuerKey;
        path += ' / ' + issuerLabel;
        const amount = issuerTypes.get(issuerKey);
        if (amount != null) {
          nodes.add(
            parent,
            classId,
            issuerLabel,
            0,
            SECTOR_COLORS[issuerKey] ?? SECTOR_COLORS['UNKNOWN'],
            nodeCustomData(path, amount, share(amount, allocation.denominator), null, format)
          );
          issuerTypes.delete(issuerKey);
        }
      }
      nodes.add(
        row.rowId,
        parent,
        label,
        Math.abs(row.amount),
        leafColor(row),
        nodeCustomData(path + ' / ' + label, row.amount, row.percentage, row, format)
      );
    });
  }
  return hierarchySpec(kind, nodes, lineColor);
}

/** Builds the Report -> Company -> Asset class hierarchy of one side for treemap and sunburst. */
function companyTotalHierarchyTrace(
  data: CompanyTotalChartData,
  kind: 'treemap' | 'sunburst',
  title: string,
  format: SectorChartFormat,
  lineColor: string,
  side: SectorChartSide
): Record<string, unknown> {
  const sideTotal = side === SectorChartSide.POSITIVE ? data.positiveTotal : data.negativeTotal;
  const nodes = new HierarchyNodes();
  nodes.add(
    ROOT_ID,
    '',
    rootLabel(side, sideTotal, data.denominator, format),
    0,
    ROOT_COLOR,
    nodeCustomData(title, sideTotal, share(sideTotal, data.denominator), null, format)
  );
  groupCompanyTotals(companySideNodes(data, side), data).forEach((company) => {
    const companyLabel = companyTotalLabel(company, format);
    nodes.add(
      company.rowId,
      ROOT_ID,
      companyLabel,
      0,
      SECTOR_COLORS[company.sector ?? company.rowType] ?? SECTOR_COLORS['UNCLASSIFIED'],
      nodeCustomData(`${title} / ${companyLabel}`, company.amount, company.percentage, null, format)
    );
    company.classAmounts.forEach((ca) => {
      const classLabel = format.translate(assetclassLabelKey(ca.assetclassType));
      nodes.add(
        `${company.rowId}/${assetclassNodeId(ca.assetclassType)}`,
        company.rowId,
        classLabel,
        Math.abs(ca.amount),
        classStackColor(ca.assetclassType),
        nodeCustomData(`${title} / ${companyLabel} / ${classLabel}`, ca.amount, ca.percentage, null, format)
      );
    });
  });
  data.closingRows
    .filter((row) => row.rowType !== LEVERAGE_RESIDUAL && onSide(row.amount, side))
    .forEach((row) => {
      const label = leafLabel(row, format);
      nodes.add(
        row.rowId,
        ROOT_ID,
        label,
        Math.abs(row.amount),
        leafColor(row),
        nodeCustomData(`${title} / ${label}`, row.amount, row.percentage, null, format)
      );
    });
  return hierarchySpec(kind, nodes, lineColor);
}

function hierarchySpec(
  kind: 'treemap' | 'sunburst',
  nodes: HierarchyNodes,
  lineColor: string
): Record<string, unknown> {
  return {
    type: kind,
    ids: nodes.ids,
    parents: nodes.parents,
    labels: nodes.labels,
    values: nodes.values,
    branchvalues: 'remainder',
    sort: false,
    marker: { colors: nodes.colors, line: { color: lineColor, width: 2 } },
    customdata: nodes.customdata,
    texttemplate: '%{label}<br>%{customdata[2]}',
    hovertemplate: '<b>%{customdata[0]}</b><br>%{customdata[1]}<br>%{customdata[3]}%{customdata[4]}<extra></extra>',
    ...(kind === 'treemap' ? { pathbar: { visible: true } } : {})
  };
}

/** Stacked horizontal bars per company (one trace per asset class) plus a trace for the closing rows. */
function companyTotalBarTraces(
  data: CompanyTotalChartData,
  format: SectorChartFormat
): { traces: Record<string, unknown>[]; yLabels: string[] } {
  const seen = new Map<string, number>();
  const uniqueLabel = (base: string): string => {
    const count = (seen.get(base) ?? 0) + 1;
    seen.set(base, count);
    return count === 1 ? base : `${base} (${count})`;
  };
  const companies = groupCompanyTotals(data.companies, data);
  const companyLabels = companies.map((c) => uniqueLabel(companyTotalLabel(c, format)));
  const closingLabels = data.closingRows.map((r) => uniqueLabel(leafLabel(r, format)));
  const yLabels = [...companyLabels, ...closingLabels];

  const classes: (string | null)[] = [];
  companies.forEach((c) =>
    c.classAmounts.forEach((ca) => {
      if (ca.amount !== 0 && !classes.includes(ca.assetclassType)) {
        classes.push(ca.assetclassType);
      }
    })
  );

  const traces: Record<string, unknown>[] = classes.map((cls) => {
    const classLabel = format.translate(assetclassLabelKey(cls));
    const y: string[] = [];
    const x: number[] = [];
    const customdata: string[][] = [];
    companies.forEach((company, index) => {
      const part = company.classAmounts.find((ca) => ca.assetclassType === cls && ca.amount !== 0);
      if (part) {
        y.push(companyLabels[index]);
        x.push(part.amount);
        customdata.push(
          nodeCustomData(`${companyLabels[index]} / ${classLabel}`, part.amount, part.percentage, null, format)
        );
      }
    });
    return {
      type: 'bar',
      orientation: 'h',
      name: classLabel,
      x,
      y,
      marker: { color: classStackColor(cls) },
      customdata,
      hovertemplate: '<b>%{customdata[0]}</b><br>%{customdata[1]}<br>%{customdata[3]}<extra></extra>'
    };
  });

  if (data.closingRows.length > 0) {
    traces.push({
      type: 'bar',
      orientation: 'h',
      showlegend: false,
      x: data.closingRows.map((row) => row.amount),
      y: closingLabels,
      marker: { color: data.closingRows.map(leafColor) },
      customdata: data.closingRows.map((row, index) =>
        nodeCustomData(closingLabels[index], row.amount, row.percentage, null, format)
      ),
      hovertemplate: '<b>%{customdata[0]}</b><br>%{customdata[1]}<br>%{customdata[3]}<extra></extra>'
    });
  }
  return { traces, yLabels };
}

/** Bars about zero, one per leaf, labelled with class and leaf name. */
function barTrace(allocation: AllocationChartData, format: SectorChartFormat): Record<string, unknown> {
  const rows = groupClassCompanies(allocation, allocation.rows);
  const labels = rows.map((row) => {
    const classLabel = format.translate(assetclassLabelKey(row.assetclassType));
    if ('issuerType' in row && row.rowType === 'BOND_GROUP' && row.issuerType != null) {
      return `${classLabel} / ${format.translate(row.issuerType)} / ${leafLabel(row, format)}`;
    }
    return `${classLabel} / ${leafLabel(row, format)}`;
  });
  return {
    type: 'bar',
    orientation: 'h',
    x: rows.map((row) => row.amount),
    y: labels,
    marker: { color: rows.map(leafColor) },
    customdata: rows.map((row, index) => nodeCustomData(labels[index], row.amount, row.percentage, row, format)),
    hovertemplate: '<b>%{customdata[0]}</b><br>%{customdata[1]}<br>%{customdata[3]}%{customdata[4]}<extra></extra>'
  };
}

function barLayout(): Record<string, unknown> {
  return {
    margin: { t: 50, r: 10, b: 40 },
    xaxis: { zeroline: true },
    yaxis: { automargin: true, autorange: 'reversed' }
  };
}

/**
 * The texts of one node: path, amount with currency, share of the report on the tile, and the hover lines of the share
 * of the report and of the class. An undefined share stays empty.
 */
function nodeCustomData(
  path: string,
  amount: number,
  percentage: number | null,
  row: AllocationRow | null,
  format: SectorChartFormat
): string[] {
  const share = percentage == null ? '' : `${format.percentage(percentage)} %`;
  const shareLine = percentage == null ? '' : `${format.translate('SHARE_OF_TOTAL_PERCENTAGE')}: ${share}`;
  const classLine =
    row?.percentageOfAssetclass == null
      ? ''
      : `<br>${format.translate('SHARE_OF_ASSETCLASS_PERCENTAGE')}: ` +
        `${format.percentage(row.percentageOfAssetclass)} %`;
  return [path, format.amount(amount), share, shareLine, classLine];
}

function commodityRowColor(row: CommodityStructureRow): string {
  const key = row.commodityGroup ?? row.rowType;
  return COMMODITY_GROUP_COLORS[key] ?? COMMODITY_GROUP_COLORS['UNCLASSIFIED'];
}

function commodityLeafLabel(row: CommodityStructureRow, format: SectorChartFormat): string {
  if (row.rowType === 'COMMODITY_TYPE' && row.commodityGroup != null) {
    return format.translate(commodityTypeLabelKey(row.commodityGroup, row.commodityType));
  }
  if (row.rowType === 'COMMODITY_GROUP' && row.commodityGroup != null) {
    return format.translate(row.commodityGroup);
  }
  return format.translate(row.rowType);
}

function commodityCustomData(
  path: string,
  amount: number,
  percentage: number | null,
  percentageOfGroup: number | null,
  format: SectorChartFormat
): string[] {
  const shareText = percentage == null ? '' : `${format.percentage(percentage)} %`;
  const shareLine = percentage == null ? '' : `${format.translate('SHARE_OF_TOTAL_PERCENTAGE')}: ${shareText}`;
  const groupLine =
    percentageOfGroup == null
      ? ''
      : `<br>${format.translate('SHARE_OF_GROUP_PERCENTAGE')}: ${format.percentage(percentageOfGroup)} %`;
  return [path, format.amount(amount), shareText, shareLine, groupLine];
}

/**
 * Builds the commodity hierarchy of one side for treemap and sunburst: Root -> CommodityGroup -> CommodityType in
 * detail mode (with groupTotals exclusively as parent nodes), or Root -> CommodityGroup in groupOnly mode, plus
 * closing leaves directly under Root.
 */
function commodityHierarchyTrace(
  data: CommodityStructureChartData,
  kind: 'treemap' | 'sunburst',
  title: string,
  format: SectorChartFormat,
  lineColor: string,
  side: SectorChartSide
): Record<string, unknown> {
  const positive = side === SectorChartSide.POSITIVE;
  const sideTotal = positive ? data.positiveTotal : data.negativeTotal;
  const leaves = data.rows.filter((row) => row.rowType !== LEVERAGE_RESIDUAL && onSide(row.amount, side));
  const nodes = new HierarchyNodes();
  nodes.add(
    ROOT_ID,
    '',
    rootLabel(side, sideTotal, data.denominator, format),
    0,
    ROOT_COLOR,
    commodityCustomData(title, sideTotal, share(sideTotal, data.denominator), null, format)
  );
  if (data.groupOnly) {
    leaves.forEach((row) => {
      const label = commodityLeafLabel(row, format);
      nodes.add(
        row.rowId,
        ROOT_ID,
        label,
        Math.abs(row.amount),
        commodityRowColor(row),
        commodityCustomData(`${title} / ${label}`, row.amount, row.percentage, null, format)
      );
    });
    return hierarchySpec(kind, nodes, lineColor);
  }

  for (const total of data.groupTotals) {
    const groupLeaves = leaves.filter(
      (row) => row.rowType === 'COMMODITY_TYPE' && row.commodityGroup === total.commodityGroup
    );
    if (groupLeaves.length === 0) {
      continue;
    }
    const groupId = `COMMODITY_GROUP/${total.commodityGroup}`;
    const groupLabel = format.translate(total.commodityGroup);
    const groupAmount = positive ? total.positiveAmount : total.negativeAmount;
    const groupColor = COMMODITY_GROUP_COLORS[total.commodityGroup] ?? COMMODITY_GROUP_COLORS['UNCLASSIFIED'];
    nodes.add(
      groupId,
      ROOT_ID,
      groupLabel,
      0,
      groupColor,
      commodityCustomData(`${title} / ${groupLabel}`, groupAmount, share(groupAmount, data.denominator), null, format)
    );
    groupLeaves.forEach((row) => {
      const label = commodityLeafLabel(row, format);
      nodes.add(
        row.rowId,
        groupId,
        label,
        Math.abs(row.amount),
        groupColor,
        commodityCustomData(
          `${title} / ${groupLabel} / ${label}`,
          row.amount,
          row.percentage,
          row.percentageOfGroup,
          format
        )
      );
    });
  }

  leaves
    .filter((row) => row.rowType !== 'COMMODITY_TYPE' && row.rowType !== 'COMMODITY_GROUP')
    .forEach((row) => {
      const label = commodityLeafLabel(row, format);
      nodes.add(
        row.rowId,
        ROOT_ID,
        label,
        Math.abs(row.amount),
        commodityRowColor(row),
        commodityCustomData(`${title} / ${label}`, row.amount, row.percentage, null, format)
      );
    });
  return hierarchySpec(kind, nodes, lineColor);
}

/** Horizontal bars for commodities, sorted descending by signed amount. */
function commodityBarTrace(data: CommodityStructureChartData, format: SectorChartFormat): Record<string, unknown> {
  const ordered = [...data.rows].sort((a, b) => b.amount - a.amount || a.rowId.localeCompare(b.rowId));
  const labels = ordered.map((row) => {
    const label = commodityLeafLabel(row, format);
    if (row.rowType === 'COMMODITY_TYPE' && row.commodityGroup != null) {
      return `${format.translate(row.commodityGroup)} / ${label}`;
    }
    return label;
  });
  return {
    type: 'bar',
    orientation: 'h',
    x: ordered.map((row) => row.amount),
    y: labels,
    marker: { color: ordered.map(commodityRowColor) },
    customdata: ordered.map((row, index) =>
      commodityCustomData(labels[index], row.amount, row.percentage, row.percentageOfGroup, format)
    ),
    hovertemplate: '<b>%{customdata[0]}</b><br>%{customdata[1]}<br>%{customdata[3]}%{customdata[4]}<extra></extra>'
  };
}

function assetclassNodeId(assetclassType: string | null): string {
  return assetclassType ?? 'NONE';
}
