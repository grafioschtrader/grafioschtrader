package grafioschtrader.types;

/** What the research of a missing security action has found. */
public enum SecurityActionResearchOutcome {
  /** At least one step is proved by a source. */
  ACTIONS,
  /** The sources explain the hint without a security action. */
  NO_ACTION,
  /** The sources do not settle the question. */
  UNCLEAR
}
