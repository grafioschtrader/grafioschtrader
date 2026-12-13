import type { InstrumentLogoRefDto } from '../../shared/securitycurrency/instrument-logo.model';
import type { SectorProfile } from './sector.allocation';
import type { SectorReportInfo } from './sector.report.info';

/** A position that contributes to a company row or a closing row of the look-through. */
export interface LookThroughSource {
  idSecuritycurrency: number;
  name: string;
  accountValueSecurityMC: number;
  leverageFactor: number;
  /** Weight of the company in the fund as a fraction; null for a direct holding and for a closing row. */
  weight: number | null;
  amount: number;
}

/** One share class of a company, the equity issue with its own sector. */
export interface LookThroughIssue {
  idEquityIssue: number;
  isin: string | null;
  name: string | null;
  sector: string | null;
  countryCode: string | null;
  idSecuritycurrency: number | null;
  direct: number;
  throughFunds: number;
  amount: number;
}

/** A company, or a single share class without company key, with its direct and indirect amounts. */
export interface LookThroughCompanyRow {
  /** COMPANY for a group by company key, LISTING for a share class without key. */
  rowType: string;
  /** Rank among the companies with a positive total; null for a company of the net short block. */
  rank: number | null;
  netShort: boolean;
  companyKey: string | null;
  idEquityIssue: number | null;
  isin: string | null;
  name: string | null;
  sector: string | null;
  /** The share classes of the company carry different sectors. */
  mixedSectors: boolean;
  countryCode: string | null;
  idSecuritycurrency: number | null;
  logo: InstrumentLogoRefDto | null;
  direct: number;
  throughFunds: number;
  amount: number;
  /** Percentage points of the denominator; null when the denominator is not positive. */
  percentage: number | null;
  sources: LookThroughSource[];
  issues: LookThroughIssue[];
}

/** A held fund with the split of its value into identified companies, remainder, non-equity and leverage offset. */
export interface LookThroughFund {
  idSecuritycurrency: number;
  name: string;
  accountValueSecurityMC: number;
  leverageFactor: number;
  exposure: number;
  identified: number;
  remainder: number;
  nonEquity: number;
  leverageResidual: number;
  identifiedWeight: number | null;
  nonEquityWeight: number | null;
  holdingCount: number;
  profile: SectorProfile | null;
}

/** A row below the companies: fund remainder, non-equity, leverage offset, positions outside the classification, cash. */
export interface LookThroughClosingRow {
  rowType: string;
  /** The position of a PRIVATE_POSITION or NOT_IDENTIFIED row; null for a pooled row. */
  idSecuritycurrency: number | null;
  name: string | null;
  amount: number;
  percentage: number | null;
  sources: LookThroughSource[];
}

/** Concentration figures on the same denominator as the rows. */
export interface LookThroughConcentration {
  companyCount: number;
  topTenAmount: number;
  topTenPercentage: number | null;
  largestCompany: LookThroughCompanyRow | null;
  largestSector: string | null;
  largestSectorAmount: number;
  largestSectorPercentage: number | null;
  sectorCoverage: number | null;
  companyCoverage: number | null;
}

/** Look-through of the tenant or of one portfolio to the companies behind the held securities and funds. */
export interface LookThrough extends SectorReportInfo {
  currency: string;
  denominator: number;
  includeCash: boolean;
  companies: LookThroughCompanyRow[];
  funds: LookThroughFund[];
  closingRows: LookThroughClosingRow[];
  concentration: LookThroughConcentration;
  /** No held fund has single holdings: the companies show direct equities only. */
  singleHoldingsMissing: boolean;
}

/** A held fund of the overlap matrix. */
export interface LookThroughOverlapFund {
  idSecuritycurrency: number;
  name: string;
  /** Sum of the weights of its identified holdings, in percentage points. */
  identifiedPercentage: number;
  holdingCount: number;
  shortPosition: boolean;
}

/** A company both funds of a pair hold. */
export interface LookThroughCommonCompany {
  companyKey: string | null;
  idEquityIssue: number | null;
  isin: string | null;
  name: string | null;
  percentageA: number;
  percentageB: number;
}

/** Overlap of two funds, all values in percentage points. */
export interface LookThroughOverlapCell {
  idSecuritycurrencyA: number;
  idSecuritycurrencyB: number;
  /** COMPARABLE or NOT_COMPARABLE. */
  status: string;
  companyOverlap: number | null;
  issueOverlap: number | null;
  /** Smaller identified share of the two funds, the bound the overlap cannot exceed. */
  bound: number | null;
  commonCompanies: LookThroughCommonCompany[];
}

/** Pairwise overlap of the held funds with single holdings; one cell per pair. */
export interface LookThroughOverlap {
  funds: LookThroughOverlapFund[];
  cells: LookThroughOverlapCell[];
  /** Held funds with a profile but without single holdings, which no pair contains. */
  withoutHoldings: LookThroughOverlapFund[];
}

/** Exposure to one country. */
export interface CountryAllocationRow {
  /** ISO 3166 alpha-2 code. */
  countryCode: string;
  amount: number;
  percentage: number | null;
  /** Part of the amount whose country is only a fund's location of risk, because no source names the issuer's. */
  locationOfRiskAmount: number;
  sources: LookThroughSource[];
}

/**
 * Countries of the equity issues behind the positions and the issuer countries of direct bonds; a fund never counts
 * in its domicile. The country rows and the closing rows together sum to the denominator.
 */
export interface CountryAllocation extends SectorReportInfo {
  currency: string;
  denominator: number;
  includeCash: boolean;
  countries: CountryAllocationRow[];
  closingRows: LookThroughClosingRow[];
  /** Amount attributed to a country, in percentage points of the denominator. */
  countryCoverage: number | null;
  /** Amount whose country is only a location of risk, in percentage points of the denominator. */
  locationOfRiskPercentage: number | null;
}
