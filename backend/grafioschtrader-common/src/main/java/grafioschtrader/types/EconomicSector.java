package grafioschtrader.types;

/**
 * Business sector, debt issuer category or residual weight of a portfolio.
 */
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

  /** Direct obligations of a state, including those held through a fund. */
  SOVEREIGN((byte) 80),

  /** Agencies, state-owned or guaranteed issuers, local authorities and supranational institutions. */
  GOVERNMENT_RELATED((byte) 81),

  /** Corporate debt reported without a specific business sector. */
  CORPORATE_UNSPECIFIED((byte) 82),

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

  /** Whether this category describes debt exclusively and is therefore invalid for an equity. */
  public boolean isDebtOnly() {
    return this == SOVEREIGN || this == GOVERNMENT_RELATED || this == CORPORATE_UNSPECIFIED;
  }

  /** Returns the macro group of a business sector, or null for debt categories and residual weights. */
  public SectorMacroGroup macroGroup() {
    return switch (this) {
    case MATERIALS, CONSUMER_CYCLICAL, FINANCIALS, REAL_ESTATE -> SectorMacroGroup.CYCLICAL;
    case CONSUMER_DEFENSIVE, HEALTH_CARE, UTILITIES -> SectorMacroGroup.DEFENSIVE;
    case ENERGY, INDUSTRIALS, TECHNOLOGY, COMMUNICATION -> SectorMacroGroup.SENSITIVE;
    case SOVEREIGN, GOVERNMENT_RELATED, CORPORATE_UNSPECIFIED, NON_EQUITY, UNCLASSIFIED -> null;
    };
  }
}
