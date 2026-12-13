package grafioschtrader.types;

/** Kind of row in a sector or company report, including the amounts that reconcile it with the portfolio total. */
public enum ReportRowType {
  SECTOR, MACRO_GROUP, NON_EQUITY, UNCLASSIFIED, COMPANY, LISTING, PRIVATE_POSITION, FUND_REMAINDER, LEVERAGE_RESIDUAL,
  OUTSIDE_CLASSIFICATION, CASH,
  /** A public direct equity that could not be linked to an equity issue, shown at its full exposure. */
  NOT_IDENTIFIED
}
