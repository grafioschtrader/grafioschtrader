package grafioschtrader.types;

/**
 * Cause of an instrument defect. The cause is never stored: a stored defect derives it from its field and old value, a
 * computed defect from the check that finds it. The constant names are the NLS keys under which the frontend shows the
 * cause.
 */
public enum DefectCause {
  /** A migration removed the connector of this field; the stored row keeps the old connector id. */
  CONNECTOR_REMOVED,
  /** Job 43 found an ex-date of a dividend paying security that has no dividend connector. */
  DIVIDEND_CONNECTOR_MISSING,
  /** The product link of a fund no longer leads to its holdings at the issuer. */
  PRODUCT_LINK_BROKEN,
  /** The retry counter of the connector reached the configured limit, so the connector is no longer requested. */
  RETRY_EXHAUSTED,
  /**
   * An instrument that is quoted on the market has no connector for its historical or its intraday prices, or it has a
   * distribution frequency but no connector for its dividends. It gets no such data, and no other check notices it,
   * because all of them start from a connector.
   */
  CONNECTOR_MISSING,
  /** The connector id is not an activated connector of this instance for the field and the kind of instrument. */
  CONNECTOR_UNAVAILABLE,
  /**
   * The history connector answers without an error but has delivered no price for longer than
   * {@code gt.defect.stale.days}, for example because the security was delisted.
   */
  PRICE_STALE
}
