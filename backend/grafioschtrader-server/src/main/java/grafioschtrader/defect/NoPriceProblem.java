package grafioschtrader.defect;

/**
 * What speaks against marking a security as without price data, the most serious first. The names are text keys.
 */
public enum NoPriceProblem {

  /** Prices were delivered after the stated day, here, at another instance or by a connector. */
  NO_PRICE_LATER_PRICES,

  /** The instances state different days, or the last price here is much older. */
  NO_PRICE_DIFFERENT_DATES,

  /** A connector or an instance did not answer, so there may still be a source. */
  NO_PRICE_SEARCH_INCOMPLETE
}
