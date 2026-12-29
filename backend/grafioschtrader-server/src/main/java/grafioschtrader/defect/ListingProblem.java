package grafioschtrader.defect;

/** What speaks against another stock exchange of a security, the most serious first. The names are text keys. */
public enum ListingProblem {

  /** The prices there differ from the stored ones; such an exchange cannot be chosen. */
  LISTING_DEVIATING,

  /** Other instances load the security from yet another exchange. */
  LISTING_DIFFERENT_MICS,

  /** Neither the stored prices nor another connector confirm the prices there. */
  LISTING_UNCONFIRMED,

  /** A connector of the present exchange or an instance did not answer, so the present exchange may still work. */
  LISTING_SEARCH_INCOMPLETE
}
