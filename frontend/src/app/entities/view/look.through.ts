import type { CommodityGroupName } from '../../shared/types/commodity.group';
import type { CommodityTypeName } from '../../shared/types/commodity.type';
import type { InstrumentLogoRefDto } from '../../shared/securitycurrency/instrument-logo.model';
import type { Allocation, AllocationRow, ChartSideAmounts, SectorProfile } from './sector.allocation';
import type { SectorReportInfo } from './sector.report.info';

/** A position that contributes to a company row or a closing row of the look-through. */
export interface LookThroughSource {
  idSecuritycurrency: number;
  name: string;
  accountValueSecurityMC: number;
  leverageFactor: number;
  /**
   * Signed exposure of the whole position. For a CFD this is the notional; cash and positions outside the
   * classification repeat the account value. Repeated on every slice, including the leverage residual.
   */
  exposure: number;
  /** Weight of the company in the fund as a fraction; null for a direct holding and for a closing row. */
  weight: number | null;
  amount: number;
}

/** Signed exposure of a company within one reporting asset class. */
export interface LookThroughClassAmount {
  assetclassType: string | null;
  amount: number;
  percentage: number | null;
}

/** One equity issue or bond issuer belonging to a company row. */
export interface LookThroughIssue {
  rowId: string;
  /** LISTING for an equity issue, BOND_ISSUER for a bond issuer. */
  rowType: string;
  idEquityIssue: number | null;
  idBondIssuer: number | null;
  isin: string | null;
  name: string | null;
  sector: string | null;
  countryCode: string | null;
  idSecuritycurrency: number | null;
  direct: number;
  throughFunds: number;
  amount: number;
  /** Non-null on BOND_ISSUER items, null on LISTING items. */
  localCurrencyAmount: number | null;
  hardCurrencyAmount: number | null;
  unknownCurrencyAmount: number | null;
}

/** A company, single listing or single bond issuer within one reporting asset class. */
export interface LookThroughCompanyRow {
  rowId: string;
  assetclassType: string | null;
  /** COMPANY for a group by company key, LISTING for a single equity issue, BOND_ISSUER for a single bond issuer. */
  rowType: string;
  /** Rank among the companies with a positive total in this class; null for the net short block. */
  rank: number | null;
  netShort: boolean;
  companyKey: string | null;
  idEquityIssue: number | null;
  idBondIssuer: number | null;
  isin: string | null;
  name: string | null;
  sector: string | null;
  /** The grouped issues or issuers carry different sectors. */
  mixedSectors: boolean;
  countryCode: string | null;
  idSecuritycurrency: number | null;
  logo: InstrumentLogoRefDto | null;
  direct: number;
  throughFunds: number;
  amount: number;
  /** Percentage points of the denominator; null when the denominator is not positive. */
  percentage: number | null;
  /** Percentage points of the asset class total; null when that total is not positive. */
  percentageOfAssetclass: number | null;
  sources: LookThroughSource[];
  issues: LookThroughIssue[];
  /** Amounts of the same company in the other reporting asset classes. */
  otherClasses: LookThroughClassAmount[];
}

/** Total exposure of one company across all reporting asset classes. */
export interface LookThroughCompanyTotal {
  rowId: string;
  rowType: string;
  rank: number | null;
  netShort: boolean;
  companyKey: string | null;
  idEquityIssue: number | null;
  idBondIssuer: number | null;
  isin: string | null;
  name: string | null;
  sector: string | null;
  mixedSectors: boolean;
  countryCode: string | null;
  idSecuritycurrency: number | null;
  logo: InstrumentLogoRefDto | null;
  direct: number;
  throughFunds: number;
  amount: number;
  percentage: number | null;
  /** Sum of the positive class amounts, the company node on the positive side of treemap and sunburst. */
  positiveAmount: number;
  /** Signed sum of the negative class amounts, the company node on the negative side. */
  negativeAmount: number;
  classAmounts: LookThroughClassAmount[];
  sources: LookThroughSource[];
  issues: LookThroughIssue[];
}

/** Signed total and per-class concentration of one reporting asset class. */
export interface LookThroughAssetclassTotal extends ChartSideAmounts {
  assetclassType: string | null;
  amount: number;
  percentage: number | null;
  concentration: LookThroughConcentration;
}

/** A held fund with the split of its value into identified companies, remainder, other assets and leverage offset. */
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

/** A row below the companies: private position, unidentified position, remainder, other assets, leverage, outside, cash. */
export interface LookThroughClosingRow {
  rowId: string;
  assetclassType: string | null;
  rowType: string;
  /** The position of a PRIVATE_POSITION or NOT_IDENTIFIED row; null for a pooled row. */
  idSecuritycurrency: number | null;
  name: string | null;
  amount: number;
  percentage: number | null;
  percentageOfAssetclass: number | null;
  sources: LookThroughSource[];
}

/** Summary of the largest company in a concentration block. */
export interface LookThroughLargestCompany {
  companyKey: string | null;
  isin: string | null;
  name: string | null;
  amount: number;
  percentage: number | null;
  sourceCount: number;
}

/** Concentration figures on the denominator of the grouping or class. */
export interface LookThroughConcentration {
  companyCount: number;
  topTenAmount: number;
  topTenPercentage: number | null;
  largestCompany: LookThroughLargestCompany | null;
  largestSector: string | null;
  largestSectorAmount: number;
  largestSectorPercentage: number | null;
  sectorCoverage: number | null;
  companyCoverage: number | null;
}

/** Corporate and unclassified bond issuers without a company key, which stay separate from shares. */
export interface LookThroughUnreviewedIssuers {
  count: number;
  amount: number;
}

/** Look-through of the tenant or of one portfolio to the equity issues and bond issuers behind held positions. */
export interface LookThrough extends SectorReportInfo {
  currency: string;
  denominator: number;
  /** Grouping by asset class: positive company and closing rows without the leverage residual. */
  positiveTotal: number;
  /** Grouping by asset class: signed sum of the negative company and closing rows without the leverage residual. */
  negativeTotal: number;
  /** Grouping per company: positive class amounts and total closing rows without the leverage residual. */
  companyTotalsPositive: number;
  /** Grouping per company: signed sum of the negative class amounts and total closing rows. */
  companyTotalsNegative: number;
  /** Signed sum of the leverage residual rows, the same in both groupings. */
  leverageResidual: number;
  includeCash: boolean;
  companies: LookThroughCompanyRow[];
  assetclassTotals: LookThroughAssetclassTotal[];
  companyTotals: LookThroughCompanyTotal[];
  funds: LookThroughFund[];
  closingRows: LookThroughClosingRow[];
  totalClosingRows: LookThroughClosingRow[];
  concentration: LookThroughConcentration;
  unreviewedIssuers: LookThroughUnreviewedIssuers;
  /** No held fund has single holdings: the companies show direct equities and bonds only. */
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
  /** Product hyperlink of every held security that has one, keyed by the id of the security. */
  productLinks: Record<number, string>;
}

export type MarketClass = 'DEVELOPED' | 'EMERGING' | 'FRONTIER';

export type BondIssuerType = 'SOVEREIGN' | 'GOVERNMENT_RELATED' | 'CORPORATE' | 'UNKNOWN';

/** Exposure to one country or a closing row of the class. */
export interface CountryAllocationRow extends AllocationRow {
  marketClass: MarketClass | null;
  /** ISO 3166 alpha-2 code for a country, null on a closing row. */
  countryCode: string | null;
  /** Part of the amount whose country is only a fund's location of risk, because no source names the issuer's. */
  locationOfRiskAmount: number;
  sources: LookThroughSource[];
}

/** Direct and indirect equity and bond exposures by reporting asset class and issuer country. */
export interface CountryAllocation extends Allocation<CountryAllocationRow> {
  includeCash: boolean;
  /** Distinct countries, even when they occur in more than one class. */
  countryCount: number;
  /** Percentage of gross exposure with a known country. */
  countryCoverage: number | null;
  /** Percentage of gross exposure with only a location of risk. */
  locationOfRiskPercentage: number | null;
}

/** Exposure to one bond issuer-type/market-class group or a closing row of a bond class. */
export interface BondStructureRow extends AllocationRow {
  issuerType: BondIssuerType | null;
  marketClass: MarketClass | null;
  sources: LookThroughSource[];
  /** Non-null on BOND_GROUP rows (summing to amount), null on all closing rows. */
  localCurrencyAmount: number | null;
  hardCurrencyAmount: number | null;
  unknownCurrencyAmount: number | null;
}

/** Debt exposures grouped by reporting asset class, bond issuer type and market class of the issuer country. */
export interface BondStructure extends Allocation<BondStructureRow> {
  /** Percentage of gross BOND_GROUP exposure with a known issuer type. */
  issuerTypeCoverage: number | null;
  /** Percentage of gross BOND_GROUP exposure with a known market class. */
  marketClassCoverage: number | null;
}

/** One commodity group row, individual commodity row or closing row of the commodity look-through. */
export interface CommodityStructureRow {
  rowId: string;
  rowType: string;
  commodityGroup: CommodityGroupName | null;
  commodityType: CommodityTypeName | null;
  amount: number;
  percentage: number | null;
  percentageOfGroup: number | null;
  sources: LookThroughSource[];
}

/** Signed total and chart side sums of one economic commodity group. */
export interface CommodityGroupTotal {
  commodityGroup: CommodityGroupName;
  amount: number;
  percentage: number | null;
  positiveAmount: number;
  negativeAmount: number;
}

/** Two-level commodity breakdown of open COMMODITIES positions in the reporting currency. */
export interface CommodityStructure extends SectorReportInfo {
  currency: string;
  groupOnly: boolean;
  rows: CommodityStructureRow[];
  groupTotals: CommodityGroupTotal[];
  denominator: number;
  positiveTotal: number;
  negativeTotal: number;
  leverageResidual: number;
  groupCoverage: number | null;
  typeCoverage: number | null;
  nonCommodityShare: number | null;
}
