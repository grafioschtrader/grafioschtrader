package grafioschtrader.types;

/**
 * Meaning of a country that a source states for an equity issue. A company profile names the country of the issuer; an
 * issuer's holdings file names the country whose risk the fund manager assigns to the position, which can differ, for
 * example for a company incorporated in Ireland and listed in New York.
 */
public enum CountryKind {
  /** Country of the issuer as a company profile states it. */
  ISSUER((byte) 1),
  /** Location of risk from a fund's holdings file, used only while no source names the issuer's country. */
  LOCATION_OF_RISK((byte) 2);

  private final byte value;

  CountryKind(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  public static CountryKind getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown CountryKind value: " + value);
  }
}
