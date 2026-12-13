package grafioschtrader.types;

/** Origin of a sector observation, a fund composition or an issuer reference. */
public enum SectorSource {
  MANUAL((byte) 0), DERIVED((byte) 1), FINDB((byte) 2), YAHOO((byte) 3), ISHARES((byte) 4), XTRACKERS((byte) 5),
  SPDR((byte) 6), EULERPOOL((byte) 7), HOLDINGS_FILE((byte) 8), PROXY((byte) 9), INVESCO((byte) 10), VANECK((byte) 11),
  AMUNDI((byte) 12), LANDG((byte) 13);

  private final byte value;

  SectorSource(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  public static SectorSource getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown SectorSource value: " + value);
  }
}
