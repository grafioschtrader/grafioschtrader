import type { SectorAllocation, SectorAllocationRow } from '../../entities/view/sector.allocation';
import { sectorRowLabelKey } from './sector.allocation.display';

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
  LEVERAGE_RESIDUAL: '#c9a227',
  OUTSIDE_CLASSIFICATION: '#6c757d',
  CASH: '#57a773'
};

/** Neutral colours of the asset class nodes, used in order of appearance. */
const ASSETCLASS_COLORS = ['#cfd8e3', '#d9cfe3', '#cfe3d6', '#e3dccf', '#e3cfd3', '#cfe0e3', '#dfe3cf', '#d6d6d6'];

/** Colour of the root node. */
const ROOT_COLOR = '#e9ecef';

/**
 * Tells whether the allocation can be drawn as treemap or sunburst. Both need non-negative leaves under a positive
 * total, because a tile cannot have a negative area. A negative leaf (leverage residual, a negative fund weight,
 * an overdrawn cash account) or offsetting rows with a total of zero leave only the signed bars.
 *
 * @param allocation - The allocation as the server delivered it
 * @returns True when the hierarchical views may be chosen
 */
export function sectorAllocationHierarchyAllowed(allocation: Pick<SectorAllocation, 'rows' | 'denominator'>): boolean {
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
  allocation: Pick<SectorAllocation, 'rows' | 'denominator'>,
  view: SectorAllocationView
): SectorAllocationChartKind {
  const rows = allocation.rows;
  if (rows.length === 0 || rows.every((row) => row.amount === 0)) {
    return null;
  }
  if (view === SectorAllocationView.SECTOR_CHART_BAR || !sectorAllocationHierarchyAllowed(allocation)) {
    return 'bar';
  }
  return view === SectorAllocationView.SECTOR_CHART_SUNBURST ? 'sunburst' : 'treemap';
}

/**
 * Colour of a leaf: by its sector, its macro group or else its kind of row.
 *
 * @param row - A leaf of the allocation
 * @returns The fixed colour of that sector, macro group or kind of row
 */
export function sectorRowColor(row: SectorAllocationRow): string {
  const key = row.sector ?? row.macroGroup ?? row.rowType;
  return SECTOR_COLORS[key] ?? SECTOR_COLORS['UNCLASSIFIED'];
}

/**
 * NLS key of an asset class node.
 *
 * @param assetclassType - Reporting asset class, null for an instrument without a category
 * @returns The key to translate
 */
export function assetclassLabelKey(assetclassType: string | null): string {
  return assetclassType ?? 'UNCLASSIFIED';
}

/**
 * Builds the figure of the allocation in the given kind. The hierarchy is report → asset class → sector or macro
 * group, including the reconciliation leaves. Ids are made from enum names, labels are translated. The values are the
 * unrounded denominator, class totals and leaf amounts, so Plotly's check of the totals holds; leaves of amount 0 and
 * classes with a total of 0 are left out because Plotly divides by the parent value. The server's percentages travel
 * in `customdata`, so a zoom into a class keeps the shares of the report.
 *
 * @param allocation - The allocation as the server delivered it
 * @param kind - The kind returned by {@link sectorAllocationChartKind}; null yields an empty figure
 * @param title - Title of the report, also the label of the root node
 * @param format - Translation and number formatting
 * @param lineColor - Background of the active theme, drawn as the border between tiles
 * @returns Data and layout for Plotly
 */
export function sectorAllocationFigure(
  allocation: SectorAllocation,
  kind: SectorAllocationChartKind,
  title: string,
  format: SectorChartFormat,
  lineColor: string
): SectorAllocationFigure {
  const layout: Record<string, unknown> = { title: { text: title, font: { size: 15 } } };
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
  allocation: SectorAllocation,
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
          const label = format.translate(sectorRowLabelKey(row));
          ids.push(row.rowId);
          parents.push(classId);
          labels.push(label);
          values.push(row.amount);
          colors.push(sectorRowColor(row));
          customdata.push(
            nodeCustomData(`${title} / ${classLabel} / ${label}`, row.amount, row.percentage, row, format)
          );
        });
    });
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

/** Bars about zero, one per leaf, labelled with class and sector; undefined percentages are left out of the hover. */
function barTrace(allocation: SectorAllocation, format: SectorChartFormat): Record<string, unknown> {
  const labels = allocation.rows.map(
    (row) => `${format.translate(assetclassLabelKey(row.assetclassType))} / ${format.translate(sectorRowLabelKey(row))}`
  );
  return {
    type: 'bar',
    orientation: 'h',
    x: allocation.rows.map((row) => row.amount),
    y: labels,
    marker: { color: allocation.rows.map(sectorRowColor) },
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
  row: SectorAllocationRow | null,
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
