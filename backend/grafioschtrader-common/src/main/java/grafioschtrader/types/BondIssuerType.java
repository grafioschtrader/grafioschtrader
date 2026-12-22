package grafioschtrader.types;

/** Issuer category derived from the sector assigned to a bond. */
public enum BondIssuerType {
  SOVEREIGN, GOVERNMENT_RELATED, CORPORATE, UNKNOWN;

  /**
   * @param sector issuer sector, possibly absent
   * @return the issuer type, including corporate debt reported without a business sector
   */
  public static BondIssuerType of(EconomicSector sector) {
    return switch (sector) {
    case SOVEREIGN -> SOVEREIGN;
    case GOVERNMENT_RELATED -> GOVERNMENT_RELATED;
    case null -> UNKNOWN;
    case NON_EQUITY, UNCLASSIFIED -> UNKNOWN;
    default -> CORPORATE;
    };
  }
}
