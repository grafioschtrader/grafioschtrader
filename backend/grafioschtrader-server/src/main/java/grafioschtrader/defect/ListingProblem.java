package grafioschtrader.defect;

/** What speaks against another stock exchange of a security, the most serious first. The names are text keys. */
public enum ListingProblem {

  /** The exchange is not recorded here, so nothing could be tested; it has to be created before it can be chosen. */
  LISTING_UNKNOWN_EXCHANGE,

  /** The prices there differ from the stored ones; such an exchange cannot be chosen. */
  LISTING_DEVIATING,

  /** Other instances load the security from yet another exchange. */
  LISTING_DIFFERENT_MICS,

  /** Neither the stored prices nor another connector confirm the prices there. */
  LISTING_UNCONFIRMED,

  /** Only the intraday connector is defective, and the closing prices come from an address of the present exchange. */
  LISTING_PRESENT_DELIVERS,

  /** A connector of the present exchange or an instance did not answer, so the present exchange may still work. */
  LISTING_SEARCH_INCOMPLETE
}
