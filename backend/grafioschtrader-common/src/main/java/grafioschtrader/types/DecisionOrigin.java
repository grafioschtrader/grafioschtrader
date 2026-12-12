package grafioschtrader.types;

/** Origin of a replication or proxy decision. A confirmed administrator decision takes precedence. */
public enum DecisionOrigin {
  DEFAULT((byte) 0), NAME_RULE((byte) 1), CONNECTOR((byte) 2), ADMIN((byte) 3), DERIVED_LINK((byte) 4);

  private final byte value;

  DecisionOrigin(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  public static DecisionOrigin getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown DecisionOrigin value: " + value);
  }
}
