package grafioschtrader.types;

/**
 * What a public source states about an instrument that no longer gets prices. The values are part of stored results and
 * must not be changed.
 */
public enum DefectResearchEvent {

  /** Trading ended on every exchange and the holder receives neither money nor securities for it. */
  DELISTED((byte) 1),

  /** The fund or sub-fund was dissolved. */
  LIQUIDATED((byte) 2),

  /** The bond was repaid before its maturity. */
  REDEEMED_EARLY((byte) 3),

  /** Insolvency proceedings were filed or opened; the instrument may still be traded. */
  INSOLVENT((byte) 4),

  /** Trading is suspended, for example because of sanctions; the instrument continues to exist. */
  SUSPENDED((byte) 5),

  /** Only one trading line of the instrument ended. */
  TRADING_LINE_REMOVED((byte) 6),

  /** The instrument is still traded, so the connector is the cause. */
  STILL_TRADED((byte) 7);

  private final byte value;

  DefectResearchEvent(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  /** @return true when the instrument has come to its end with this event */
  public boolean endsInstrument() {
    return this == DELISTED || this == LIQUIDATED || this == REDEEMED_EARLY;
  }

  /** @return true when the event concerns one trading line, which the source has to name */
  public boolean concernsTradingLine() {
    return this == TRADING_LINE_REMOVED || this == STILL_TRADED;
  }
}
