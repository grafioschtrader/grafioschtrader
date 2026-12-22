package grafioschtrader.types;

/** State of the case that an instrument lacks a security action. */
public enum SecurityActionHintState {

  /** Nothing is known beyond the hint. */
  OPEN((byte) 0),

  /** The next missing step is complete and can be taken over. */
  READY((byte) 1),

  /** Terms are missing, contradictory or do not explain the reported ISIN. */
  NEEDS_INPUT((byte) 2),

  /** Nothing is missing for this instrument. */
  RECORDED((byte) 3),

  /** Rejected by an administrator. */
  DISMISSED((byte) 4),

  /** The instrument has another ISIN now. */
  OBSOLETE((byte) 5);

  private final byte value;

  SecurityActionHintState(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  /** @return true while an administrator still has something to decide */
  public boolean isUnsettled() {
    return this == OPEN || this == READY || this == NEEDS_INPUT;
  }

  public static SecurityActionHintState getByValue(byte value) {
    for (SecurityActionHintState entry : values()) {
      if (entry.value == value) {
        return entry;
      }
    }
    throw new IllegalArgumentException("Unknown SecurityActionHintState: " + value);
  }
}
