package grafioschtrader.types;

/** Market classification of an issuer country, in report order. An unclassified country has no mapping. */
public enum MarketClass {
  DEVELOPED((byte) 1), EMERGING((byte) 2), FRONTIER((byte) 3);

  private final byte value;

  MarketClass(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  public static MarketClass getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown MarketClass value: " + value);
  }
}
