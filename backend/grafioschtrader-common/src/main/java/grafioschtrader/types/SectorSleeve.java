package grafioschtrader.types;

/**
 * Asset class portion of a published sector weight. Known sleeves keep the reporting asset class of the underlying
 * holdings; {@link #HELD} defers to the held instrument's own asset class.
 */
public enum SectorSleeve {
  /** Uses the held instrument's asset class. */
  HELD((byte) 0),

  EQUITIES((byte) 1),

  FIXED_INCOME((byte) 2),

  CONVERTIBLE_BOND((byte) 3);

  private final byte value;

  SectorSleeve(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  public static SectorSleeve getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown SectorSleeve value: " + value);
  }

  /**
   * Resolves this sleeve to an asset class, substituting the held instrument's class for {@link #HELD}.
   *
   * @param held asset class of the held security
   * @return asset class represented by this sleeve
   */
  public AssetclassType resolve(AssetclassType held) {
    return switch (this) {
    case HELD -> held;
    case EQUITIES -> AssetclassType.EQUITIES;
    case FIXED_INCOME -> AssetclassType.FIXED_INCOME;
    case CONVERTIBLE_BOND -> AssetclassType.CONVERTIBLE_BOND;
    };
  }

  /** Only multi-asset investments report the asset class of each sleeve separately. */
  public AssetclassType reportingClass(AssetclassType held) {
    return held == AssetclassType.MULTI_ASSET ? resolve(held) : held;
  }
}
