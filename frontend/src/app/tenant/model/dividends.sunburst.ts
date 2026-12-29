import type { Assetclass } from '../../entities/assetclass';
import type { IncomeAssetclass, IncomeSecurity } from '../../entities/view/securitydividends/security.dividends.chart';
import { AssetclassType } from '../../shared/types/assetclass.type';
import { SpecialInvestmentInstruments } from '../../shared/types/special.investment.instruments';

type ChartAssetclass = Pick<
  Assetclass,
  'idAssetClass' | 'categoryType' | 'subCategoryNLS' | 'specialInvestmentInstrument'
>;

/** Only the middle ring needs a shorter caption than the complete asset class label used in tooltips. */
interface SunburstNode {
  id: string;
  parent: string;
  label: string;
  caption?: string;
  value: number;
  color: string;
  instrument?: boolean;
}

/** Labels and formats supplied by the chart host in the user's language and main currency. */
interface SunburstDisplay {
  showAmount: boolean;
  currency: string;
  numberFormat: string;
  surface: string;
  assetclasses: ChartAssetclass[];
  language: string;
  translate: (key: string) => string;
}

/** Category keys are independent of the language. The other two parts of the class name share the middle ring. */
function classDetails(assetclass: ChartAssetclass | undefined, display: SunburstDisplay) {
  const type = assetclass?.categoryType;
  const category = (typeof type === 'number' ? AssetclassType[type] : type) ?? 'UNCLASSIFIED';
  const investment = assetclass?.specialInvestmentInstrument;
  const instrument = typeof investment === 'number' ? SpecialInvestmentInstruments[investment] : investment;
  const subcategory = assetclass?.subCategoryNLS?.map?.[display.language];
  const caption = [subcategory, instrument && display.translate(instrument)].filter(Boolean).join(' / ');
  return { category, caption: caption || display.translate('UNCLASSIFIED') };
}

/** Keep the same colour family for a category across years and account selections. */
const categoryHues: Record<string, number> = {
  EQUITIES: 212,
  FIXED_INCOME: 166,
  MONEY_MARKET: 85,
  COMMODITIES: 35,
  REAL_ESTATE: 342,
  MULTI_ASSET: 268,
  CONVERTIBLE_BOND: 16,
  CREDIT_DERIVATIVE: 305,
  CURRENCY_PAIR: 190
};

/** Show the category in the full hover path, but avoid repeating it in the middle ring. */
function addClassBranch(
  nodes: SunburstNode[],
  group: SunburstNode,
  idAssetClass: number,
  caption: string,
  securities: IncomeSecurity[],
  color: (lightness: number) => string
): number {
  const id = 'class/' + idAssetClass;
  const value = securities.reduce((sum, s) => sum + s.netMC, 0);
  nodes.push({
    id,
    parent: group.id,
    label: group.label + ' / ' + caption,
    caption,
    value,
    color: color(48 + (idAssetClass % 3) * 5)
  });
  securities.forEach((s, i) =>
    nodes.push({
      id: 'security/' + s.idSecuritycurrency,
      parent: id,
      label: s.name,
      value: s.netMC,
      color: color(67 + (i % 3) * 7),
      instrument: true
    })
  );
  return value;
}

/** Sum unrounded leaves so a rounded parent can never be smaller than its children in Plotly total mode. */
function buildHierarchy(rows: IncomeAssetclass[], year: number | null, display: SunburstDisplay) {
  const root: SunburstNode = {
    id: 'total',
    parent: '',
    label: display.translate('TOTAL'),
    value: 0,
    color: display.surface
  };
  const nodes = [root];
  const categories = new Map<string, SunburstNode>();
  const classes = new Map(display.assetclasses.map((ac) => [ac.idAssetClass, ac]));
  let excludedNegative = false;
  for (const row of rows) {
    if (row.year !== year || !row.securities) continue;
    const securities = row.securities.filter((s) => s.netMC > 0).sort((a, b) => b.netMC - a.netMC);
    excludedNegative ||= row.securities.some((s) => s.netMC < 0);
    if (!securities.length) continue;
    const { category, caption } = classDetails(classes.get(row.idAssetClass), display);
    const color = (lightness: number) => `hsl(${categoryHues[category] ?? 0}, 58%, ${lightness}%)`;
    let group = categories.get(category);
    if (!group) {
      group = {
        id: 'category/' + category,
        parent: root.id,
        label: display.translate(category),
        value: 0,
        color: color(39)
      };
      categories.set(category, group);
      nodes.push(group);
    }
    const value = addClassBranch(nodes, group, row.idAssetClass, caption, securities, color);
    group.value += value;
    root.value += value;
  }
  return { nodes, excludedNegative };
}

/** Annual distributions by category, asset class and instrument. The root stays the denominator at every level. */
export function dividendsSunburst(rows: IncomeAssetclass[], year: number | null, display: SunburstDisplay) {
  const { nodes, excludedNegative } = buildHierarchy(rows, year, display);
  if (nodes.length === 1) return { trace: null, excludedNegative };
  const amount = `%{value:${display.numberFormat}}`;
  const share = '%{percentRoot:.2%}';
  const hover = `<b>%{label}</b><br>${amount} ${display.currency}<br>${display.translate('INCOME_SHARE_YEAR')}: ${share}`;
  const securityHover = hover + `<br>%{parent}<br>${display.translate('INCOME_SHARE_CLASS')}: %{percentParent:.2%}`;
  const trace = {
    type: 'sunburst',
    branchvalues: 'total',
    ids: nodes.map((n) => n.id),
    parents: nodes.map((n) => n.parent),
    labels: nodes.map((n) => n.label),
    text: nodes.map((n) => n.caption ?? n.label),
    values: nodes.map((n) => n.value),
    marker: { colors: nodes.map((n) => n.color), line: { color: display.surface, width: 2 } },
    leaf: { opacity: 1 },
    texttemplate: `%{text}<br>${display.showAmount ? amount : share}`,
    hovertemplate: nodes.map((n) => (n.instrument ? securityHover : hover) + '<extra></extra>')
  };
  return { trace, excludedNegative };
}
