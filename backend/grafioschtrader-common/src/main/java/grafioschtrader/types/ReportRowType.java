package grafioschtrader.types;

/** Kind of row in a sector or company report, including the amounts that reconcile it with the portfolio total. */
public enum ReportRowType {
  SECTOR, MACRO_GROUP, NON_EQUITY, UNCLASSIFIED, COMPANY, LISTING,
  /** A single bond issuer without a company key. */
  BOND_ISSUER, PRIVATE_POSITION, FUND_REMAINDER, LEVERAGE_RESIDUAL, OUTSIDE_CLASSIFICATION, CASH,
  /** A public direct equity that could not be linked to an equity issue, shown at its full exposure. */
  NOT_IDENTIFIED,
  /** Exposure to one issuer country or location of risk in a reporting asset class. */
  COUNTRY,
  /**
   * The part of the positions for which no source names a country: a fund without composition, its remainder and other
   * assets, and holdings or direct positions without country data. Never the fund's domicile.
   */
  UNKNOWN_COUNTRY,
  /** Debt issuers grouped by issuer type and market class in the Bonds tab. */
  BOND_GROUP,
  /** Equity holdings inside a bond reporting class, reconciling the Bonds tab with the class total. */
  NON_BOND,
  /** Exposure to one economic commodity group in group-only mode of the Commodities tab. */
  COMMODITY_GROUP,
  /** Exposure to one individual commodity or group remainder in detail mode of the Commodities tab. */
  COMMODITY_TYPE,
  /** Cash collateral or other non-commodity portion within a commodity instrument. */
  NON_COMMODITY
}
