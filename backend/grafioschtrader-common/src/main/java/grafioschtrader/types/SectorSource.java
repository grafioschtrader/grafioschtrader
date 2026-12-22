package grafioschtrader.types;

/** Origin of a sector observation, a fund composition or an issuer reference. */
public enum SectorSource {
  MANUAL((byte) 0), DERIVED((byte) 1), FINDB((byte) 2), YAHOO((byte) 3), ISHARES((byte) 4), XTRACKERS((byte) 5),
  SPDR((byte) 6), EULERPOOL((byte) 7), HOLDINGS_FILE((byte) 8), PROXY((byte) 9), INVESCO((byte) 10), VANECK((byte) 11),
  AMUNDI((byte) 12), LANDG((byte) 13), SIX((byte) 14), JUST_ETF((byte) 15), EXTRA_ETF((byte) 16),
  /** Everything obtained from a GTNet peer, whatever the source was there. Never passed on to another peer. */
  GTNET((byte) 17);

  private final byte value;

  SectorSource(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  /**
   * Whether the source is the issuer of the fund, reached through the product link or an issuer reference. Only such a
   * source can tell that the product link no longer leads to the fund.
   */
  public boolean isIssuer() {
    return switch (this) {
    case ISHARES, XTRACKERS, SPDR, INVESCO, VANECK, AMUNDI, LANDG -> true;
    default -> false;
    };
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
