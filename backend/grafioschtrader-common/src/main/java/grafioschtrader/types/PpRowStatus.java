package grafioschtrader.types;

/** Outcome of one source operation, including errors caused by an earlier failed leg. */
public enum PpRowStatus {
  OK, ERROR, CONSEQUENTIAL, EXCLUDED
}
