package grafioschtrader.types;

/**
 * German tax treatment recorded on a merger with a successor. {@code SHARE_SWAP} continues the lots of the old shares
 * in the new ones and books the cash as income (§ 20 Abs. 4a Satz 1 and 2 EStG); {@code TAXABLE_EXCHANGE} realizes the
 * old shares at the value of the consideration and opens new lots at market value; {@code UNDETERMINED} is calculated
 * as a share swap and left incomplete.
 */
public enum MergerTaxTreatmentDe {
  UNDETERMINED((byte) 0), SHARE_SWAP((byte) 1), TAXABLE_EXCHANGE((byte) 2);

  private final byte value;

  MergerTaxTreatmentDe(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  /** Whether the lots of the old shares move to the successor instead of being sold. */
  public boolean swapsShares() {
    return this != TAXABLE_EXCHANGE;
  }

  public static MergerTaxTreatmentDe getByValue(byte value) {
    for (MergerTaxTreatmentDe entry : values()) {
      if (entry.value == value) {
        return entry;
      }
    }
    throw new IllegalArgumentException("Unknown MergerTaxTreatmentDe: " + value);
  }
}
