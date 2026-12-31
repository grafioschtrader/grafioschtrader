package grafioschtrader.types;

import java.util.Arrays;

/** What the exchange of connector definitions over GTNet knows about a generic connector. */
public enum GTNetDefinitionState {

  /** Not offered to other instances. */
  OWN((byte) 0),
  /** Offered to other instances. */
  OFFERED((byte) 1),
  /** Its content came from a peer and has not been changed here since. It cannot be offered. */
  FROM_PEER((byte) 2);

  private final byte value;

  GTNetDefinitionState(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return value;
  }

  /** The state of a stored value; an unknown one counts as not offered. */
  public static GTNetDefinitionState getByValue(byte value) {
    return Arrays.stream(values()).filter(state -> state.value == value).findFirst().orElse(OWN);
  }
}
