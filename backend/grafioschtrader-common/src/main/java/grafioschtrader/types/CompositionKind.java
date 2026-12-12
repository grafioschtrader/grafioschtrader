package grafioschtrader.types;

/** Basis of a published distribution, independent of how its sectors were assigned. */
public enum CompositionKind {
  HOLDINGS((byte) 1), AGGREGATED((byte) 2), MANUAL((byte) 3), CATEGORY((byte) 4), ISSUE((byte) 5);

  private final byte value;

  CompositionKind(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  public static CompositionKind getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown CompositionKind value: " + value);
  }
}
