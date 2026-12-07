package grafioschtrader.types;

/**
 * Why a transaction or a holding of a security lies outside the active range of that security, i.e. outside the period
 * between {@code security.active_from_date} and {@code security.active_to_date} for which price data exists.
 *
 * <p>
 * Serialised by name. The frontend does not mirror it; it only translates the constant name, so every constant needs an
 * NLS key of the same name.
 * </p>
 */
public enum ActiveRangeDeviationKind {
  /** A transaction booked before the first day of the active range. */
  BEFORE_START,
  /** A transaction booked after the last day of the active range. */
  AFTER_END,
  /** A position still open although the active range has already ended. */
  OPEN_AFTER_END
}
