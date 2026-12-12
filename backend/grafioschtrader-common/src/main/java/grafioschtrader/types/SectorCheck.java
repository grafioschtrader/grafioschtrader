package grafioschtrader.types;

/** Agreement of independent sources about the sector of one equity issue. */
public enum SectorCheck {
  UNCHECKED((byte) 0), AGREED((byte) 1), CONFLICT((byte) 2);

  private final byte value;

  SectorCheck(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  public static SectorCheck getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown SectorCheck value: " + value);
  }
}
