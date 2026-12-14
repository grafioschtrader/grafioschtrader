import type {
  CountryAllocationRow,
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
type ChartLeaf = SectorAllocationRow | CountryAllocationRow | CompanyChartRow;
export interface AllocationChartData extends Pick<
  Allocation<ChartLeaf>,
  'currency' | 'denominator' | 'assetclassTotals' | 'rows'
> {
  /** Optional explicit override when an aggregated OTHER_COMPANIES leaf could otherwise hide a negative component. */
  hierarchyAllowed?: boolean;
}

/** One company (or OTHER_COMPANIES) node in the BY_COMPANY hierarchy: company -> asset class. */
export interface CompanyTotalChartNode {
  rowId: string;
  rowType: string;
  labelName: string | null;
  sector: string | null;
  amount: number;
  percentage: number | null;
  classAmounts: LookThroughClassAmount[];
}

/** Chart input for the Total-per-company grouping: company -> asset class, plus pooled closing rows. */
export interface CompanyTotalChartData {
  kind: 'companyTotals';
  currency: string;
  denominator: number;
  companies: CompanyTotalChartNode[];
  closingRows: CompanyChartRow[];
  hierarchyAllowed: boolean;
}

/** Either an asset-class-first allocation (sectors, countries, companies by class) or companies totalled across classes. */
export type ChartData = AllocationChartData | CompanyTotalChartData;

/** The views the user can choose; the keys are also their translation keys. */
export enum SectorAllocationView {
  SECTOR_CHART_TREEMAP = 'SECTOR_CHART_TREEMAP',
  SECTOR_CHART_SUNBURST = 'SECTOR_CHART_SUNBURST',
  SECTOR_CHART_BAR = 'SECTOR_CHART_BAR'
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

function classStackColor(assetclassType: string | null): string {
  return (assetclassType && CLASS_STACK_COLORS[assetclassType]) || SECTOR_COLORS['UNCLASSIFIED'];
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
 * Adapts a look-through response to the shared asset-class-first chart model: per class the 15 companies with the
 * largest absolute amount, one OTHER_COMPANIES leaf for the rest, and the closing rows of the class.
 */
export function lookThroughByAssetclassChartData(lookThrough: LookThrough): AllocationChartData {
  const rows: CompanyChartRow[] = [];
  const assetclassTotals: SectorAssetclassTotal[] = lookThrough.assetclassTotals.map((total) => ({
    assetclassType: total.assetclassType,
    amount: total.amount,
    percentage: total.percentage
  }));
  for (const total of lookThrough.assetclassTotals) {
    const cls = total.assetclassType;
    const classCompanies = lookThrough.companies.filter((c) => c.assetclassType === cls);
    const { top, rest } = splitTopCompanies<LookThroughCompanyRow>(classCompanies);
    top.forEach((company) =>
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
    if (rest.length > 0) {
      const restAmount = rest.reduce((sum, item) => sum + item.amount, 0);
      if (restAmount !== 0) {
        rows.push({
          rowId: `${assetclassNodeId(cls)}/OTHER_COMPANIES`,
          assetclassType: cls,
          rowType: 'OTHER_COMPANIES',
          labelName: null,
          sector: null,
          amount: restAmount,
          percentage: lookThrough.denominator > 0 ? (restAmount * 100) / lookThrough.denominator : null,
          percentageOfAssetclass: total.amount > 0 ? (restAmount * 100) / total.amount : null
        });
      }
    }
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
  const hierarchyAllowed =
    lookThrough.denominator > 0 &&
    lookThrough.companies.every((c) => c.amount >= 0) &&
    lookThrough.closingRows.every((r) => r.amount >= 0);
  return {
    currency: lookThrough.currency,
    denominator: lookThrough.denominator,
    assetclassTotals,
    rows,
    hierarchyAllowed
  };
}

/**
 * Adapts a look-through response to the company-first chart model: the 15 companies with the largest absolute amount
 * across all asset classes, one OTHER_COMPANIES node with summed class amounts for the rest, and the pooled closing
 * rows.
 */
export function lookThroughByCompanyChartData(lookThrough: LookThrough): CompanyTotalChartData {
  const { top, rest } = splitTopCompanies<LookThroughCompanyTotal>(lookThrough.companyTotals);
  const companies: CompanyTotalChartNode[] = top.map((company) => ({
    rowId: company.rowId,
    rowType: company.rowType,
    labelName: company.name ?? company.isin,
    sector: company.sector,
    amount: company.amount,
    percentage: company.percentage,
    classAmounts: company.classAmounts.filter((ca) => ca.amount !== 0)
  }));
  if (rest.length > 0) {
    const restAmount = rest.reduce((sum, item) => sum + item.amount, 0);
    const byClass = new Map<string | null, number>();
    rest.forEach((company) =>
      company.classAmounts.forEach((ca) =>
        byClass.set(ca.assetclassType, (byClass.get(ca.assetclassType) ?? 0) + ca.amount)
      )
    );
    const classOrder = lookThrough.assetclassTotals.map((t) => t.assetclassType);
    const restClasses: LookThroughClassAmount[] = [...byClass.entries()]
      .filter(([, amount]) => amount !== 0)
      .sort(([a], [b]) => classOrder.indexOf(a) - classOrder.indexOf(b))
      .map(([assetclassType, amount]) => ({
        assetclassType,
        amount,
        percentage: lookThrough.denominator > 0 ? (amount * 100) / lookThrough.denominator : null
      }));
    if (restAmount !== 0 || restClasses.length > 0) {
      companies.push({
        rowId: 'TOTAL/OTHER_COMPANIES',
        rowType: 'OTHER_COMPANIES',
        labelName: null,
        sector: null,
        amount: restAmount,
        percentage: lookThrough.denominator > 0 ? (restAmount * 100) / lookThrough.denominator : null,
        classAmounts: restClasses
      });
    }
  }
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
  const hierarchyAllowed =
    lookThrough.denominator > 0 &&
    lookThrough.companyTotals.every((c) => c.amount >= 0 && c.classAmounts.every((ca) => ca.amount >= 0)) &&
    lookThrough.totalClosingRows.every((r) => r.amount >= 0);
  return {
    kind: 'companyTotals',
    currency: lookThrough.currency,
    denominator: lookThrough.denominator,
    companies,
    closingRows,
    hierarchyAllowed
  };
}

/**
 * Tells whether the allocation can be drawn as treemap or sunburst. Both need non-negative leaves under a positive
 * total, because a tile cannot have a negative area. A negative leaf (leverage residual, a negative fund weight,
 * an overdrawn cash account) or offsetting rows with a total of zero leave only the signed bars.
 *
 * @param allocation - The allocation as the server delivered it
 * @returns True when the hierarchical views may be chosen
 */
export function sectorAllocationHierarchyAllowed(
  allocation: Pick<AllocationChartData, 'rows' | 'denominator' | 'hierarchyAllowed'> | CompanyTotalChartData
): boolean {
  if (isCompanyTotals(allocation)) {
    return allocation.hierarchyAllowed;
  }
  if (allocation.hierarchyAllowed !== undefined) {
    return allocation.hierarchyAllowed;
  }
  return allocation.denominator > 0 && allocation.rows.every((row) => row.amount >= 0);
}

/**
 * Chooses the trace for the rows of an allocation: the chosen view, or signed bars when the allocation cannot be drawn
 * hierarchically.
 *
 * @param allocation - The allocation as the server delivered it
 * @param view - The view the user chose
 * @returns The trace to draw, or null for no rows or only zero amounts
 */
export function sectorAllocationChartKind(
  allocation: Pick<AllocationChartData, 'rows' | 'denominator' | 'hierarchyAllowed'> | CompanyTotalChartData,
  view: SectorAllocationView
): SectorAllocationChartKind {
  const empty = isCompanyTotals(allocation)
    ? allocation.companies.every((c) => c.amount === 0 && c.classAmounts.every((ca) => ca.amount === 0)) &&
      allocation.closingRows.every((r) => r.amount === 0)
    : allocation.rows.length === 0 || allocation.rows.every((row) => row.amount === 0);
  if (empty) {
    return null;
  }
  if (view === SectorAllocationView.SECTOR_CHART_BAR || !sectorAllocationHierarchyAllowed(allocation)) {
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
  if ('labelName' in row) {
    if (row.rowType === 'COMPANY' || row.rowType === 'LISTING' || row.rowType === 'BOND_ISSUER') {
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
 * Builds the Plotly figure for any of the three views (treemap, sunburst or signed bars), supporting both
 * asset-class-first hierarchies (sectors, countries, companies by asset class) and the company -> asset class
 * hierarchy of the Total-per-company grouping.
 *
 * @param allocation - The allocation or company-total data
 * @param kind - The kind returned by {@link sectorAllocationChartKind}; null yields an empty figure
 * @param title - Title of the report, also the label of the root node
 * @param format - Translation and number formatting
 * @param lineColor - Background of the active theme, drawn as the border between tiles
 * @returns Data and layout for Plotly
 */
export function sectorAllocationFigure(
  allocation: ChartData,
  kind: SectorAllocationChartKind,
  title: string,
  format: SectorChartFormat,
  lineColor: string
): SectorAllocationFigure {
  const layout: Record<string, unknown> = { title: { text: title, font: { size: 15 } } };
  if (isCompanyTotals(allocation)) {
    if (kind === 'bar') {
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
    if (kind === 'treemap' || kind === 'sunburst') {
      return {
        data: [companyTotalHierarchyTrace(allocation, kind, title, format, lineColor)],
        layout: { ...layout, margin: { t: 50, l: 10, r: 10, b: 10 } }
      };
    }
    return { data: [], layout };
  }
  if (kind === 'bar') {
    return { data: [barTrace(allocation, format)], layout: { ...layout, ...barLayout() } };
  }
  if (kind === 'treemap' || kind === 'sunburst') {
    return {
      data: [hierarchyTrace(allocation, kind, title, format, lineColor)],
      layout: { ...layout, margin: { t: 50, l: 10, r: 10, b: 10 } }
    };
  }
  return { data: [], layout };
}

function hierarchyTrace(
  allocation: AllocationChartData,
  kind: 'treemap' | 'sunburst',
  title: string,
  format: SectorChartFormat,
  lineColor: string
): Record<string, unknown> {
  const ids: string[] = [ROOT_ID];
  const parents: string[] = [''];
  const labels: string[] = [title];
  const values: number[] = [allocation.denominator];
  const colors: string[] = [ROOT_COLOR];
  const customdata: string[][] = [nodeCustomData(title, allocation.denominator, 100, null, format)];
  allocation.assetclassTotals
    .filter((total) => total.amount !== 0)
    .forEach((total, index) => {
      const classId = assetclassNodeId(total.assetclassType);
      const classLabel = format.translate(assetclassLabelKey(total.assetclassType));
      ids.push(classId);
      parents.push(ROOT_ID);
      labels.push(classLabel);
      values.push(total.amount);
      colors.push(ASSETCLASS_COLORS[index % ASSETCLASS_COLORS.length]);
      customdata.push(nodeCustomData(`${title} / ${classLabel}`, total.amount, total.percentage, null, format));
      allocation.rows
        .filter((row) => row.assetclassType === total.assetclassType && row.amount !== 0)
        .forEach((row) => {
          const label = leafLabel(row, format);
          ids.push(row.rowId);
          parents.push(classId);
          labels.push(label);
          values.push(row.amount);
          colors.push(leafColor(row));
          customdata.push(
            nodeCustomData(`${title} / ${classLabel} / ${label}`, row.amount, row.percentage, row, format)
          );
        });
    });
  return hierarchySpec(kind, ids, parents, labels, values, colors, customdata, lineColor);
}

/** Builds the Report -> Company -> Asset class hierarchy for treemap and sunburst. */
function companyTotalHierarchyTrace(
  data: CompanyTotalChartData,
  kind: 'treemap' | 'sunburst',
  title: string,
  format: SectorChartFormat,
  lineColor: string
): Record<string, unknown> {
  const ids: string[] = [ROOT_ID];
  const parents: string[] = [''];
  const labels: string[] = [title];
  const values: number[] = [data.denominator];
  const colors: string[] = [ROOT_COLOR];
  const customdata: string[][] = [nodeCustomData(title, data.denominator, 100, null, format)];
  data.companies
    .filter((company) => company.amount !== 0)
    .forEach((company) => {
      const companyLabel = companyTotalLabel(company, format);
      ids.push(company.rowId);
      parents.push(ROOT_ID);
      labels.push(companyLabel);
      values.push(company.amount);
      colors.push(SECTOR_COLORS[company.sector ?? company.rowType] ?? SECTOR_COLORS['UNCLASSIFIED']);
      customdata.push(nodeCustomData(`${title} / ${companyLabel}`, company.amount, company.percentage, null, format));
      company.classAmounts
        .filter((ca) => ca.amount !== 0)
        .forEach((ca) => {
          const classLabel = format.translate(assetclassLabelKey(ca.assetclassType));
          ids.push(`${company.rowId}/${assetclassNodeId(ca.assetclassType)}`);
          parents.push(company.rowId);
          labels.push(classLabel);
          values.push(ca.amount);
          colors.push(classStackColor(ca.assetclassType));
          customdata.push(
            nodeCustomData(`${title} / ${companyLabel} / ${classLabel}`, ca.amount, ca.percentage, null, format)
          );
        });
    });
  data.closingRows
    .filter((row) => row.amount !== 0)
    .forEach((row) => {
      const label = leafLabel(row, format);
      ids.push(row.rowId);
      parents.push(ROOT_ID);
      labels.push(label);
      values.push(row.amount);
      colors.push(leafColor(row));
      customdata.push(nodeCustomData(`${title} / ${label}`, row.amount, row.percentage, null, format));
    });
  return hierarchySpec(kind, ids, parents, labels, values, colors, customdata, lineColor);
}

function hierarchySpec(
  kind: 'treemap' | 'sunburst',
  ids: string[],
  parents: string[],
  labels: string[],
  values: number[],
  colors: string[],
  customdata: string[][],
  lineColor: string
): Record<string, unknown> {
  return {
    type: kind,
    ids,
    parents,
    labels,
    values,
    branchvalues: 'total',
    sort: false,
    marker: { colors, line: { color: lineColor, width: 2 } },
    customdata,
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
  const companyLabels = data.companies.map((c) => uniqueLabel(companyTotalLabel(c, format)));
  const closingLabels = data.closingRows.map((r) => uniqueLabel(leafLabel(r, format)));
  const yLabels = [...companyLabels, ...closingLabels];

  const classes: (string | null)[] = [];
  data.companies.forEach((c) =>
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
    data.companies.forEach((company, index) => {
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
  const labels = allocation.rows.map(
    (row) => `${format.translate(assetclassLabelKey(row.assetclassType))} / ${leafLabel(row, format)}`
  );
  return {
    type: 'bar',
    orientation: 'h',
    x: allocation.rows.map((row) => row.amount),
    y: labels,
    marker: { color: allocation.rows.map(leafColor) },
    customdata: allocation.rows.map((row, index) =>
      nodeCustomData(labels[index], row.amount, row.percentage, row, format)
    ),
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

function assetclassNodeId(assetclassType: string | null): string {
  return assetclassType ?? 'NONE';
}
