package grafioschtrader.types;

/** Coverage of a published sector distribution. Failed attempts leave the last distribution in place. */
public enum SectorQuality {
  VALID((byte) 1), PARTIAL((byte) 2);

  private final byte value;

  SectorQuality(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  public static SectorQuality getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown SectorQuality value: " + value);
  }
}
