package grafioschtrader.types;

/** Economic sector of an equity or one of the two residual weights of a portfolio. */
public enum EconomicSector {
  ENERGY((byte) 1),

  MATERIALS((byte) 2),

  INDUSTRIALS((byte) 3),

  CONSUMER_CYCLICAL((byte) 4),

  CONSUMER_DEFENSIVE((byte) 5),

  HEALTH_CARE((byte) 6),

  FINANCIALS((byte) 7),

  TECHNOLOGY((byte) 8),

  COMMUNICATION((byte) 9),

  UTILITIES((byte) 10),

  REAL_ESTATE((byte) 11),

  /** Includes cash held inside a fund and other non-equity constituents. */
  NON_EQUITY((byte) 90),

  /** No sector could be assigned to this part of the position. */
  UNCLASSIFIED((byte) 99);

  private final byte value;

  EconomicSector(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  public static EconomicSector getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown EconomicSector value: " + value);
  }

  /** Returns the macro group of an equity sector, or null for either residual weight. */
  public SectorMacroGroup macroGroup() {
    return switch (this) {
    case MATERIALS, CONSUMER_CYCLICAL, FINANCIALS, REAL_ESTATE -> SectorMacroGroup.CYCLICAL;
    case CONSUMER_DEFENSIVE, HEALTH_CARE, UTILITIES -> SectorMacroGroup.DEFENSIVE;
    case ENERGY, INDUSTRIALS, TECHNOLOGY, COMMUNICATION -> SectorMacroGroup.SENSITIVE;
    case NON_EQUITY, UNCLASSIFIED -> null;
    };
  }
}
