package grafioschtrader.types;

/** How a fund tracks its underlying index. */
public enum Replication {
  UNKNOWN((byte) 0), PHYSICAL((byte) 1), SYNTHETIC((byte) 2);

  private final byte value;

  Replication(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  public static Replication getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown Replication value: " + value);
  }
}
