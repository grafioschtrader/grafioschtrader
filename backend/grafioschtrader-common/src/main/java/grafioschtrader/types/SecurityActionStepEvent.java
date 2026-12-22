package grafioschtrader.types;

/**
 * Event of a proposed security action. {@code ISIN_CHANGE}, {@code MERGER} and {@code SPIN_OFF} correspond to the
 * {@link SecurityActionType} of the same name; the others explain a redirect but are no security action of GT.
 */
public enum SecurityActionStepEvent {
  ISIN_CHANGE, SPLIT, REVERSE_SPLIT, MERGER, SPIN_OFF, NAME_CHANGE;

  /** @return true for a split that keeps the ISIN */
  public boolean isSplit() {
    return this == SPLIT || this == REVERSE_SPLIT;
  }
}
