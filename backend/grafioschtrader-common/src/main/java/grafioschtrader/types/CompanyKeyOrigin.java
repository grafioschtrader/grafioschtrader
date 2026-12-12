package grafioschtrader.types;

/** How the grouping of share classes into a company was determined. */
public enum CompanyKeyOrigin {
  CUSIP_ISSUER((byte) 1), MANUAL((byte) 2),
  /** An administrator explicitly separated this issue from other share classes. */
  MANUAL_SPLIT((byte) 3);

  private final byte value;

  CompanyKeyOrigin(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  public static CompanyKeyOrigin getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown CompanyKeyOrigin value: " + value);
  }
}
