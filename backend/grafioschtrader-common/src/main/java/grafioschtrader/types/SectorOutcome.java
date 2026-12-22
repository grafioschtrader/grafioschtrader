package grafioschtrader.types;

/** Result of the last attempt to classify an issue or to obtain a composition from one dataset. */
public enum SectorOutcome {
  VALID((byte) 1), PARTIAL((byte) 2), NOT_FOUND((byte) 3),
  /** The provider declined this instrument. */
  REFUSED((byte) 4),
  /** The answer does not contain enough information to derive whole-fund weights. */
  INSUFFICIENT((byte) 5), INVALID((byte) 6), STRUCTURE_CHANGED((byte) 7), TRANSIENT_FAILURE((byte) 8),
  SKIPPED((byte) 9), STALE((byte) 10),
  /** The instrument or its configuration changed during the request. */
  SUPERSEDED((byte) 11);

  private final byte value;

  SectorOutcome(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  /**
   * Whether the source has answered in substance, with a classification or with the statement that it does not know the
   * issue. Any other outcome says nothing about the data and must not remove what the source supplied before.
   */
  public boolean isAnswer() {
    return this == VALID || this == NOT_FOUND;
  }

  public static SectorOutcome getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown SectorOutcome value: " + value);
  }
}
