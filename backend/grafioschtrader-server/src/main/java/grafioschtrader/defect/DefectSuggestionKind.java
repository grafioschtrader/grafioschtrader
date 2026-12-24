package grafioschtrader.defect;

/**
 * What a correction offered by other GTNet instances or by this installation repairs. The first two repair one
 * defective field, the last two replace or end the instrument as a whole.
 */
public enum DefectSuggestionKind {
  /** Another connector with its URL extension for a defective connector field. */
  CONNECTOR,
  /** Another product link for a broken one. */
  PRODUCT_LINK,
  /** An ISIN change, spin-off or merger another instance recorded and this instance lacks. */
  SECURITY_ACTION,
  /**
   * An earlier active until date: from an instance that ended the security without a security action, or from this
   * installation for a security whose recorded successor has replaced it.
   */
  ACTIVE_TO_DATE
}
