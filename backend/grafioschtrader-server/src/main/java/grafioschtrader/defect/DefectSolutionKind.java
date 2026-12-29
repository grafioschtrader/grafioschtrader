package grafioschtrader.defect;

/** How a defective security can be repaired, in the order in which GT prefers them. */
public enum DefectSolutionKind {

  /** A security action whose terms are complete is missing. */
  SECURITY_ACTION,

  /** The security is no longer traded and can end. */
  END,

  /** The security is traded on another stock exchange, for which a connector was found. */
  LISTING,

  /** A connector was found whose data agree with the stored ones or with another connector. */
  CONNECTOR,

  /** No source delivers prices any more, so the security can be marked as without price data. */
  NO_PRICE_DATA,

  /** There is a hint to a missing security action whose terms are unknown or have to be checked. */
  HINT;
}
