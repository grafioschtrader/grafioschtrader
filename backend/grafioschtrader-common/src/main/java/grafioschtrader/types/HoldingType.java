package grafioschtrader.types;

/** Classification of a constituent before its weight is assigned to a sector. */
public enum HoldingType {
  EQUITY,
  /** Includes cash held inside a fund and other non-equity constituents. */
  NON_EQUITY, FUND
}
