package grafioschtrader.types;

/**
 * Where the price of the sale and purchase pair of an ISIN change comes from. The pair moves the position from the old
 * to the new security at the same amount, so the price decides only how the gain is split between the two securities,
 * not the value of the position. The sources are tried in the order of the constants.
 */
public enum IsinChangePriceSource {
  /** Closing price of the old security on the action date. */
  CLOSE_ON_ACTION_DATE,
  /**
   * Exchange value of one old unit derived from the price of the cash settlement of fractions and the conversion ratio.
   * A fund merger is carried out at exactly this net asset value, while the old fund is often no longer traded on the
   * action date.
   */
  FRACTION_EXCHANGE_VALUE,
  /** Last closing price before the action date of an old security whose price history ends before that date. */
  LAST_CLOSE_BEFORE
}
