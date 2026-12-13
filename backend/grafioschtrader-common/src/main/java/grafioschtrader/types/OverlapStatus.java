package grafioschtrader.types;

/** Whether the compositions of two funds can be compared company by company. */
public enum OverlapStatus {
  /** Both funds publish identified long holdings. */
  COMPARABLE,
  /** At least one fund holds a short position, which this comparison does not offset. */
  NOT_COMPARABLE,
  /** At least one fund publishes no identified holding, so the overlap is unknown rather than zero. */
  NO_COMPARABLE_DATA
}
