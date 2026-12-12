package grafioschtrader.types;

/** Dominant sector of a position. Declaration order is the sort order of the grouped position report. */
public enum SectorGroup {
  ENERGY, MATERIALS, INDUSTRIALS, CONSUMER_CYCLICAL, CONSUMER_DEFENSIVE, HEALTH_CARE, FINANCIALS, TECHNOLOGY,
  COMMUNICATION, UTILITIES, REAL_ESTATE, DIVERSIFIED,
  /** Includes cash held inside a fund and other non-equity constituents. */
  NON_EQUITY,
  /** No sector could be assigned to this part of the position. */
  UNCLASSIFIED
}
