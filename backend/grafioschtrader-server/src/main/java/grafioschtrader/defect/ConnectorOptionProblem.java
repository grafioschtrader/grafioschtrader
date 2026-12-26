package grafioschtrader.defect;

/** Why a connector that delivered prices or dividends is not eligible for a security. The names are text keys. */
public enum ConnectorOptionProblem {
  /** The last price or dividend is too old, the instrument would be reported as defective again at once. */
  CONNECTOR_OUTDATED,
  /**
   * The prices or dividends differ from the stored ones: another listing, currency or instrument, or an unadjusted
   * split.
   */
  CONNECTOR_DEVIATING
}
