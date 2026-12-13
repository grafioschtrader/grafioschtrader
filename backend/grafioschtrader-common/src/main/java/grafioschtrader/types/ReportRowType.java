package grafioschtrader.types;

/** Kind of row in a sector or company report, including the amounts that reconcile it with the portfolio total. */
public enum ReportRowType {
  SECTOR, MACRO_GROUP, NON_EQUITY, UNCLASSIFIED, COMPANY, LISTING, PRIVATE_POSITION, FUND_REMAINDER, LEVERAGE_RESIDUAL,
  OUTSIDE_CLASSIFICATION, CASH,
  /** A public direct equity that could not be linked to an equity issue, shown at its full exposure. */
  NOT_IDENTIFIED,
  /**
   * The part of the positions for which no source names a country: a fund without composition, its remainder and
   * non-equity part, and holdings or direct positions without country data. Never the fund's domicile.
   */
  UNKNOWN_COUNTRY
}
