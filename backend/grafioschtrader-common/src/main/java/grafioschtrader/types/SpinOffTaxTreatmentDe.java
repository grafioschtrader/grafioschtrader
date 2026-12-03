package grafioschtrader.types;

/**
 * German tax treatment recorded for one allotment of a spin-off. {@code COST_SPLIT} and {@code UNDETERMINED} move a
 * share of the parent's euro cost to the new shares, {@code TAXABLE_DISTRIBUTION} books their value as income, and
 * {@code ZERO_COST_BASIS} gives them a euro cost of 0 while the parent keeps its whole cost, as some German banks do.
 */
public enum SpinOffTaxTreatmentDe {
  UNDETERMINED((byte) 0), COST_SPLIT((byte) 1), TAXABLE_DISTRIBUTION((byte) 2), ZERO_COST_BASIS((byte) 3);

  private final byte value;

  SpinOffTaxTreatmentDe(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  /** Whether the treatment moves a share of the parent's German cost basis to the new shares. */
  public boolean splitsCost() {
    return this == COST_SPLIT || this == UNDETERMINED;
  }

  public static SpinOffTaxTreatmentDe getByValue(byte value) {
    for (SpinOffTaxTreatmentDe entry : values()) {
      if (entry.value == value) {
        return entry;
      }
    }
    throw new IllegalArgumentException("Unknown SpinOffTaxTreatmentDe: " + value);
  }
}
