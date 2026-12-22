package grafioschtrader.types;

/**
 * Individual commodity or group remainder within a {@link CommodityGroup}. Every concrete constant belongs to exactly
 * one economic group; {@link #OTHER} closes the remaining weight of any group and is the sole valid type for
 * {@link CommodityGroup#NON_COMMODITY} and {@link CommodityGroup#UNCLASSIFIED}.
 */
public enum CommodityType {
  GOLD((byte) 10),

  SILVER((byte) 11),

  PLATINUM((byte) 12),

  PALLADIUM((byte) 13),

  WTI_CRUDE((byte) 20),

  BRENT_CRUDE((byte) 21),

  /** Unspecified crude oil when a source names oil without distinguishing WTI and Brent. */
  CRUDE_OIL((byte) 22),

  NATURAL_GAS((byte) 23),

  HEATING_OIL((byte) 24),

  GAS_OIL((byte) 25),

  GASOLINE((byte) 26),

  COPPER((byte) 30),

  ALUMINUM((byte) 31),

  ZINC((byte) 32),

  NICKEL((byte) 33),

  LEAD((byte) 34),

  TIN((byte) 35),

  CORN((byte) 40),

  WHEAT((byte) 41),

  /** Soybean complex including soybeans, soybean oil and soybean meal. */
  SOYBEANS((byte) 42),

  SUGAR((byte) 43),

  COFFEE((byte) 44),

  COCOA((byte) 45),

  COTTON((byte) 46),

  /** Live and feeder cattle. */
  CATTLE((byte) 50),

  LEAN_HOGS((byte) 51),

  /** Group remainder or sole valid type for non-economic groups. */
  OTHER((byte) 90);

  private final byte value;

  CommodityType(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  /** Owning economic commodity group, or null for {@link #OTHER}. */
  public CommodityGroup group() {
    return switch (this) {
    case GOLD, SILVER, PLATINUM, PALLADIUM -> CommodityGroup.PRECIOUS_METALS;
    case WTI_CRUDE, BRENT_CRUDE, CRUDE_OIL, NATURAL_GAS, HEATING_OIL, GAS_OIL, GASOLINE -> CommodityGroup.ENERGY;
    case COPPER, ALUMINUM, ZINC, NICKEL, LEAD, TIN -> CommodityGroup.INDUSTRIAL_METALS;
    case CORN, WHEAT, SOYBEANS, SUGAR, COFFEE, COCOA, COTTON -> CommodityGroup.AGRICULTURE;
    case CATTLE, LEAN_HOGS -> CommodityGroup.LIVESTOCK;
    case OTHER -> null;
    };
  }

  /** Whether this constant identifies a concrete individual commodity rather than a group remainder. */
  public boolean isConcrete() {
    return this != OTHER;
  }

  /** Whether {@code group} and {@code type} satisfy the two-level commodity taxonomy invariants. */
  public static boolean validPair(CommodityGroup group, CommodityType type) {
    if (group == null || type == null) {
      return false;
    }
    if (type == OTHER) {
      return true;
    }
    return group.isEconomic() && group == type.group();
  }

  public static CommodityType getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown CommodityType value: " + value);
  }
}
