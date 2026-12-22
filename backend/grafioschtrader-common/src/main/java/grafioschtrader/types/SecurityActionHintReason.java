package grafioschtrader.types;

/** Why an administrator dismissed a case. */
public enum SecurityActionHintReason {

  /** The instrument was not replaced and nothing has to be converted. */
  NO_SECURITY_ACTION((byte) 0),

  /** The source reported something that does not concern this instrument. */
  WRONG_HINT((byte) 1),

  /** The action is right, but nobody needs it here. */
  INSTRUMENT_NOT_USED((byte) 2);

  private final byte value;

  SecurityActionHintReason(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  public static SecurityActionHintReason getByValue(byte value) {
    for (SecurityActionHintReason entry : values()) {
      if (entry.value == value) {
        return entry;
      }
    }
    throw new IllegalArgumentException("Unknown SecurityActionHintReason: " + value);
  }
}
