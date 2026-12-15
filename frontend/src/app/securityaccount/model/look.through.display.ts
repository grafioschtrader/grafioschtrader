import type {
  CountryAllocation,
  CountryAllocationRow,
  LookThrough,
  LookThroughClassAmount,
  LookThroughClosingRow,
  LookThroughIssue,
  LookThroughOverlap,
  LookThroughOverlapCell,
  LookThroughSource
} from '../../entities/view/look.through';
import type { InstrumentLogoRefDto } from '../../shared/securitycurrency/instrument-logo.model';
import { assetclassLabelKey } from './sector.allocation.display';

/** Grouping switch of the Companies tab; enum keys are also their translation keys. */
export enum LookThroughGrouping {
  BY_ASSETCLASS = 'BY_ASSETCLASS',
  BY_COMPANY = 'BY_COMPANY'
}

/** Translates NON_EQUITY to OTHER_ASSETS in the company view, keeping every other row type key unchanged. */
export function lookThroughRowTypeLabel(rowType: string): string {
  return rowType === 'NON_EQUITY' ? 'OTHER_ASSETS' : rowType;
}

/**
 * One summed row of the look-through: a company, single listing, bond issuer or closing row. All rows of a grouping
 * together sum to the denominator.
 */
export interface LookThroughDisplayRow {
  /** Unique within one grouping. */
  rowKey: string;
  /** Reporting asset class key in BY_ASSETCLASS mode, null in BY_COMPANY mode. */
  assetclassLabel: string | null;
  /** Translated row-type key (OTHER_ASSETS for NON_EQUITY). */
  rowType: string;
  rank: number | null;
  netShort: boolean;
  /** Name of the company or of the position of a closing row; the ISIN when the company has no name. */
  name: string | null;
  isin: string | null;
  sector: string | null;
  mixedSectors: boolean;
  countryCode: string | null;
  logoUrl: string | null;
  /** Number of positions the company is held through; null for a closing row. */
  sourceCount: number | null;
  direct: number | null;
  throughFunds: number | null;
  amount: number;
  percentage: number | null;
  percentageOfAssetclass: number | null;
  sources: LookThroughSource[];
  /** Grouped equity issues and bond issuers; empty when only one item or for a closing row. */
  issues: LookThroughIssue[];
  /** Other asset classes (in BY_ASSETCLASS) or all class amounts (in BY_COMPANY) for the detail view. */
  classAmounts: LookThroughClassAmount[];
}

/** One summed row of the country allocation: a country or a closing row. All rows sum to the denominator. */
export interface CountryDisplayRow extends CountryAllocationRow {
  assetclassLabel: string;
  /** Localised country or closing row label. */
  name: string;
  sourceCount: number;
}

/** A source of a row flattened for its drill-down table, with its weight in percent. */
export interface LookThroughSourceDisplayRow {
  rowKey: number;
  /** Held security; a cash balance has a negative id. */
  idSecuritycurrency: number;
  name: string;
  accountValueSecurityMC: number;
  leverageFactor: number;
  /** Signed exposure of the whole position in the reporting currency. */
  exposure: number;
  weightPercentage: number | null;
  amount: number;
}

/** A row of the overlap matrix: one fund and its overlap with every other fund, keyed by the other fund's id. */
export interface LookThroughOverlapMatrixRow {
  idSecuritycurrency: number;
  name: string;
  [idOther: `f${number}`]: number | null;
}

/** A pair of funds of the overlap matrix with the names of both funds. */
export interface LookThroughOverlapPairRow extends LookThroughOverlapCell {
  rowKey: string;
  nameA: string;
  nameB: string;
}

/**
 * Builds the flat display rows for either grouping of the Companies tab. In BY_ASSETCLASS mode each asset class lists
 * its companies followed by its closing rows; in BY_COMPANY mode all company totals come first, followed by the pooled
 * closing rows.
 *
 * @param lookThrough - Response of the server
 * @param grouping - Selected grouping mode
 * @param logoUrl - Resolves the logo reference of a company to a URL, null while none is available
 * @returns One display row per company and closing row
 */
export function lookThroughRows(
  lookThrough: LookThrough,
  grouping: LookThroughGrouping,
  logoUrl: (ref: InstrumentLogoRefDto | null) => string | null
): LookThroughDisplayRow[] {
  if (grouping === LookThroughGrouping.BY_COMPANY) {
    const companies = lookThrough.companyTotals.map((company): LookThroughDisplayRow => ({
      rowKey: company.rowId,
      assetclassLabel: null,
      rowType: lookThroughRowTypeLabel(company.rowType),
      rank: company.rank,
      netShort: company.netShort,
      name: company.name ?? company.isin,
      isin: company.isin,
      sector: company.sector,
      mixedSectors: company.mixedSectors,
      countryCode: company.countryCode,
      logoUrl: logoUrl(company.logo),
      sourceCount: company.sources.length,
      direct: company.direct,
      throughFunds: company.throughFunds,
      amount: company.amount,
      percentage: company.percentage,
      percentageOfAssetclass: null,
      sources: company.sources,
      issues: company.issues.length > 1 ? company.issues : [],
      classAmounts: company.classAmounts
    }));
    const closing = lookThrough.totalClosingRows.map((row) => closingDisplayRow(row, null));
    return [...companies, ...closing];
  }

  const rows: LookThroughDisplayRow[] = [];
  for (const total of lookThrough.assetclassTotals) {
    const cls = total.assetclassType;
    const classLabel = assetclassLabelKey(cls);
    lookThrough.companies
      .filter((company) => company.assetclassType === cls)
      .forEach((company) =>
        rows.push({
          rowKey: company.rowId,
          assetclassLabel: classLabel,
          rowType: lookThroughRowTypeLabel(company.rowType),
          rank: company.rank,
          netShort: company.netShort,
          name: company.name ?? company.isin,
          isin: company.isin,
          sector: company.sector,
          mixedSectors: company.mixedSectors,
          countryCode: company.countryCode,
          logoUrl: logoUrl(company.logo),
          sourceCount: company.sources.length,
          direct: company.direct,
          throughFunds: company.throughFunds,
          amount: company.amount,
          percentage: company.percentage,
          percentageOfAssetclass: company.percentageOfAssetclass,
          sources: company.sources,
          issues: company.issues.length > 1 ? company.issues : [],
          classAmounts: company.otherClasses
        })
      );
    lookThrough.closingRows
      .filter((row) => row.assetclassType === cls)
      .forEach((row) => rows.push(closingDisplayRow(row, classLabel)));
  }
  return rows;
}

function closingDisplayRow(row: LookThroughClosingRow, assetclassLabel: string | null): LookThroughDisplayRow {
  return {
    rowKey: row.rowId,
    assetclassLabel,
    rowType: lookThroughRowTypeLabel(row.rowType),
    rank: null,
    netShort: false,
    name: row.name,
    isin: null,
    sector: null,
    mixedSectors: false,
    countryCode: null,
    logoUrl: null,
    sourceCount: null,
    direct: null,
    throughFunds: null,
    amount: row.amount,
    percentage: row.percentage,
    percentageOfAssetclass: row.percentageOfAssetclass,
    sources: row.sources,
    issues: [],
    classAmounts: []
  };
}

/**
 * Countries and closing rows in the order of the server, grouped by asset class.
 *
 * @param allocation - Response of the server
 * @param countryName - Name of a country code in the language of the user
 * @param translate - Translates the closing rows
 * @returns One display row per country and closing row
 */
export function countryAllocationRows(
  allocation: CountryAllocation,
  countryName: (code: string) => string,
  translate: (key: string) => string
): CountryDisplayRow[] {
  return allocation.rows.map((row) => ({
    ...row,
    assetclassLabel: assetclassLabelKey(row.assetclassType),
    name: row.countryCode ? countryName(row.countryCode) : translate(row.rowType),
    sourceCount: row.sources.length
  }));
}

/** Resolve ISO country codes consistently in tables and charts, including codes unknown to the browser. */
export function countryNamesFor(language: string): (code: string) => string {
  const names = new Intl.DisplayNames([language], { type: 'region' });
  return (code) => {
    try {
      return names.of(code) ?? code;
    } catch {
      return code;
    }
  };
}

/**
 * Flattens the sources of one row for its drill-down table. The weight is a fraction of the fund and is shown in
 * percent.
 *
 * @param sources - Sources of one row
 * @returns One display row per source
 */
export function lookThroughSourceRows(sources: LookThroughSource[]): LookThroughSourceDisplayRow[] {
  return sources.map((source, index) => ({
    rowKey: index,
    idSecuritycurrency: source.idSecuritycurrency,
    name: source.name,
    accountValueSecurityMC: source.accountValueSecurityMC,
    leverageFactor: source.leverageFactor,
    exposure: source.exposure,
    weightPercentage: source.weight == null ? null : source.weight * 100,
    amount: source.amount
  }));
}

/**
 * Builds the symmetric matrix of the company overlap. The diagonal holds the identified share of the fund itself; a
 * pair without a comparable overlap stays empty, which is not the same as no overlap.
 *
 * @param overlap - Response of the server
 * @returns One row per fund, with the overlap in percentage points under the key `f<id of the other fund>`
 */
export function lookThroughOverlapMatrix(overlap: LookThroughOverlap): LookThroughOverlapMatrixRow[] {
  const values = new Map<string, number | null>();
  overlap.cells.forEach((cell) => {
    const value = cell.status === 'COMPARABLE' ? cell.companyOverlap : null;
    values.set(`${cell.idSecuritycurrencyA}:${cell.idSecuritycurrencyB}`, value);
    values.set(`${cell.idSecuritycurrencyB}:${cell.idSecuritycurrencyA}`, value);
  });
  return overlap.funds.map((fund) => {
    const row: LookThroughOverlapMatrixRow = { idSecuritycurrency: fund.idSecuritycurrency, name: fund.name };
    overlap.funds.forEach((other) => {
      row[`f${other.idSecuritycurrency}`] =
        other.idSecuritycurrency === fund.idSecuritycurrency
          ? fund.identifiedPercentage
          : (values.get(`${fund.idSecuritycurrency}:${other.idSecuritycurrency}`) ?? null);
    });
    return row;
  });
}

/**
 * The pairs of the overlap matrix with the names of both funds, for the list below the matrix.
 *
 * @param overlap - Response of the server
 * @returns One row per pair in the order of the server
 */
export function lookThroughOverlapPairs(overlap: LookThroughOverlap): LookThroughOverlapPairRow[] {
  const names = new Map(overlap.funds.map((fund) => [fund.idSecuritycurrency, fund.name]));
  return overlap.cells.map((cell) => ({
    ...cell,
    rowKey: `${cell.idSecuritycurrencyA}:${cell.idSecuritycurrencyB}`,
    nameA: names.get(cell.idSecuritycurrencyA) ?? '',
    nameB: names.get(cell.idSecuritycurrencyB) ?? ''
  }));
}
