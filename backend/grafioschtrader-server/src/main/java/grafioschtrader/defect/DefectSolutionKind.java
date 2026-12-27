package grafioschtrader.defect;

/** How a defective security can be repaired, in the order in which GT prefers them. */
public enum DefectSolutionKind {

  /** A security action whose terms are complete is missing. */
  SECURITY_ACTION,

  /** The security is no longer traded and can end. */
  END,

  /** A connector was found whose data agree with the stored ones or with another connector. */
  CONNECTOR,

  /** There is a hint to a missing security action whose terms are unknown or have to be checked. */
  HINT;
}
