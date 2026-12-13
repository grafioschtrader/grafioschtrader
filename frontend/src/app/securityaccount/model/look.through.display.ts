import type {
  CountryAllocation,
  LookThrough,
  LookThroughIssue,
  LookThroughOverlap,
  LookThroughOverlapCell,
  LookThroughSource
} from '../../entities/view/look.through';
import type { InstrumentLogoRefDto } from '../../shared/securitycurrency/instrument-logo.model';

/**
 * One summed row of the look-through: a company, a share class without company key, or a closing row. All rows of a
 * look-through together sum to its denominator.
 */
export interface LookThroughDisplayRow {
  /** Unique within one look-through. */
  rowKey: string;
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
  sources: LookThroughSource[];
  /** The share classes of a grouped company; empty for a closing row. */
  issues: LookThroughIssue[];
}

/** One summed row of the country allocation: a country or a closing row. All rows sum to the denominator. */
export interface CountryDisplayRow {
  /** Unique within one allocation. */
  rowKey: string;
  /** Null for a country, the kind of the row for a closing row. */
  rowType: string | null;
  countryCode: string | null;
  /** Name of the country in the language of the user; null for a closing row, which shows its row type. */
  name: string | null;
  sourceCount: number | null;
  locationOfRiskAmount: number | null;
  amount: number;
  percentage: number | null;
  sources: LookThroughSource[];
}

/** A source of a row flattened for its drill-down table, with its weight in percent. */
export interface LookThroughSourceDisplayRow {
  rowKey: number;
  name: string;
  accountValueSecurityMC: number;
  leverageFactor: number;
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
 * Companies in the order of the server, ranked companies first and the net short block after them, followed by the
 * closing rows.
 *
 * @param lookThrough - Response of the server
 * @param logoUrl - Resolves the logo reference of a company to a URL, null while none is available
 * @returns One display row per company and closing row
 */
export function lookThroughRows(
  lookThrough: LookThrough,
  logoUrl: (ref: InstrumentLogoRefDto | null) => string | null
): LookThroughDisplayRow[] {
  const companies = lookThrough.companies.map((company, index): LookThroughDisplayRow => ({
    rowKey: `C${index}`,
    rowType: company.rowType,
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
    sources: company.sources,
    issues: company.issues.length > 1 ? company.issues : []
  }));
  const closing = lookThrough.closingRows.map((row, index): LookThroughDisplayRow => ({
    rowKey: `R${index}`,
    rowType: row.rowType,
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
    sources: row.sources,
    issues: []
  }));
  return [...companies, ...closing];
}

/**
 * Countries in the order of the server, largest amount first, followed by the closing rows.
 *
 * @param allocation - Response of the server
 * @param countryName - Name of a country code in the language of the user
 * @returns One display row per country and closing row
 */
export function countryAllocationRows(
  allocation: CountryAllocation,
  countryName: (code: string) => string
): CountryDisplayRow[] {
  const countries = allocation.countries.map((country): CountryDisplayRow => ({
    rowKey: country.countryCode,
    rowType: null,
    countryCode: country.countryCode,
    name: countryName(country.countryCode),
    sourceCount: country.sources.length,
    locationOfRiskAmount: country.locationOfRiskAmount === 0 ? null : country.locationOfRiskAmount,
    amount: country.amount,
    percentage: country.percentage,
    sources: country.sources
  }));
  const closing = allocation.closingRows.map((row, index): CountryDisplayRow => ({
    rowKey: `R${index}`,
    rowType: row.rowType,
    countryCode: null,
    name: null,
    sourceCount: row.sources.length,
    locationOfRiskAmount: null,
    amount: row.amount,
    percentage: row.percentage,
    sources: row.sources
  }));
  return [...countries, ...closing];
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
    name: source.name,
    accountValueSecurityMC: source.accountValueSecurityMC,
    leverageFactor: source.leverageFactor,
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
