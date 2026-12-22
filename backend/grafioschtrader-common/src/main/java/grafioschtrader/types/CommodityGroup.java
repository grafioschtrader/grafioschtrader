package grafioschtrader.types;

/**
 * First-level commodity category or residual weight of a commodity position. Declaration order is the sort order of the
 * commodity structure report.
 */
public enum CommodityGroup {
  /** Precious metals such as gold, silver, platinum and palladium. */
  PRECIOUS_METALS((byte) 1),

  /** Energy commodities such as crude oil, natural gas and refined fuels. */
  ENERGY((byte) 2),

  /** Industrial base metals such as copper, aluminum, zinc, nickel, lead and tin. */
  INDUSTRIAL_METALS((byte) 3),

  /** Agricultural commodities including grains, oilseeds and softs. */
  AGRICULTURE((byte) 4),

  /** Livestock commodities such as cattle and lean hogs. */
  LIVESTOCK((byte) 5),

  /** Non-commodity share within a commodity instrument, such as cash collateral or margin offset in futures funds. */
  NON_COMMODITY((byte) 90),

  /** Commodity share without a known commodity group. */
  UNCLASSIFIED((byte) 99);

  private final byte value;

  CommodityGroup(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  /** Whether this constant is one of the five economic commodity groups rather than a residual category. */
  public boolean isEconomic() {
    return this != NON_COMMODITY && this != UNCLASSIFIED;
  }

  public static CommodityGroup getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown CommodityGroup value: " + value);
  }
}
