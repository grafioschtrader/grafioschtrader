package grafioschtrader.types;

/**
 * Why a held instrument has no price on a trading day. The period performance report cannot value a day on which a held
 * instrument has no price, whatever the reason; the reason tells who can resolve it.
 *
 * <p>
 * The value is computed by the query of missing prices, which checks the conditions in the order of the constants.
 * Serialised by name; the frontend mirrors the constants and translates the constant name, so every constant except
 * {@link #LOADABLE} needs an NLS key of the same name.
 * </p>
 */
public enum MissingPriceReason {
  /** The price can still come from a data provider. Always the reason for a currency pair. */
  LOADABLE((byte) 0),
  /**
   * The instrument is held before {@code active_from_date} or after {@code active_to_date}; no provider delivers a
   * price for that day. The tenant books the redemption or sale or corrects the transaction date, or the administrator
   * widens the active range.
   */
  OUTSIDE_ACTIVE_RANGE((byte) 1),
  /** The instrument belongs to an exchange without market value and no period price covers the day. */
  NO_PERIOD_PRICE((byte) 2),
  /** The day lies after the last calendar update of the exchange; the administrator updates the calendar. */
  CALENDAR_NOT_UPDATED((byte) 3);

  private final byte value;

  MissingPriceReason(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  /**
   * The reason of a stored or computed value.
   *
   * @param value the value of a constant
   * @return the constant, or null for an unknown value
   */
  public static MissingPriceReason getMissingPriceReasonByValue(byte value) {
    for (MissingPriceReason reason : values()) {
      if (reason.value == value) {
        return reason;
      }
    }
    return null;
  }
}
