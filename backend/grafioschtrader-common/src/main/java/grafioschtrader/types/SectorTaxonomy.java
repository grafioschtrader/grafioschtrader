package grafioschtrader.types;

/** Vocabulary used by the provider for a sector key before mapping it to an economic sector. */
public enum SectorTaxonomy {
  UNKNOWN((byte) 0), GICS_STYLE((byte) 1), MORNINGSTAR_STYLE((byte) 2), ICB_STYLE((byte) 3);

  private final byte value;

  SectorTaxonomy(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  public static SectorTaxonomy getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown SectorTaxonomy value: " + value);
  }
}
