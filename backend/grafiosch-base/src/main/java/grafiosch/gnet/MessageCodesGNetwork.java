package grafiosch.gnet;

/**
 * Simplified message codes for tracking entity data exchange availability.
 *
 * This enum contains only the data availability states needed for tracking individual entity exchanges.
 */
public enum MessageCodesGNetwork {

  /** Entity data is available and can be requested. Normal operational state. */
  DATA_READY_FOR_GIVEN((byte) 0),

  /** Entity data is no longer available. Exchange has been revoked or terminated. */
  DATA_CANNOT_BE_DELIVERED_ANYMORE((byte) 1);

  private final Byte value;

  private MessageCodesGNetwork(final Byte value) {
    this.value = value;
  }

  public Byte getValue() {
    return this.value;
  }

  public static MessageCodesGNetwork getMessageCodesGNetwork(byte value) {
    for (MessageCodesGNetwork messageCodesGNetwork : MessageCodesGNetwork.values()) {
      if (messageCodesGNetwork.getValue() == value) {
        return messageCodesGNetwork;
      }
    }
    return null;
  }
}
