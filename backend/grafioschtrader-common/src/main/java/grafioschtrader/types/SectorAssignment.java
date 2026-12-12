package grafioschtrader.types;

/** How the sectors of a published composition were determined. */
public enum SectorAssignment {
  CANONICAL((byte) 1), PROVIDER((byte) 2), MANUAL((byte) 3), CATEGORY_ESTIMATE((byte) 4);

  private final byte value;

  SectorAssignment(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  public static SectorAssignment getByValue(byte value) {
    for (var item : values()) {
      if (item.value == value) {
        return item;
      }
    }
    throw new IllegalArgumentException("Unknown SectorAssignment value: " + value);
  }
}
