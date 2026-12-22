package grafiosch.gnet;

/**
 * Interface for exchange kind type enums.
 *
 * Allows message classes in the base module to work with exchange kinds without depending on specific implementations.
 * Application modules can provide their own enum implementations with specific exchange kind values.
 *
 * <h3>Usage Example</h3>
 *
 * <pre>
 * public enum GTNetExchangeKindType implements IExchangeKindType {
 *   LAST_PRICE((byte) 0), HISTORICAL_PRICES((byte) 1);
 *   // ...
 * }
 * </pre>
 */
public interface IExchangeKindType {

  /**
   * Returns the byte value representing this exchange kind.
   *
   * @return the byte value for serialization/deserialization
   */
  Byte getValue();

  /**
   * Returns the enum constant name.
   *
   * @return the name of this enum constant
   */
  String name();

  /**
   * Indicates whether this exchange kind participates in bulk synchronization.
   *
   * Syncable kinds (like LAST_PRICE, HISTORICAL_PRICES) participate in data request/accept/revoke flows and are
   * included in default exchange configurations. Non-syncable kinds (like SECURITY_METADATA) use on-demand lookup
   * patterns and are excluded from bulk sync operations.
   *
   * @return true if this kind participates in bulk sync, false for on-demand lookup kinds
   */
  default boolean isSyncable() {
    return true;
  }

  /**
   * Indicates whether this exchange kind supports AC_PUSH_OPEN mode.
   *
   * Push-enabled kinds can be configured with AC_PUSH_OPEN to actively receive pushed updates from remote instances.
   * Kinds that don't support push (like SECURITY_METADATA) can only use AC_CLOSED or AC_OPEN modes.
   *
   * @return true if this kind supports AC_PUSH_OPEN configuration, false otherwise
   */
  default boolean supportsPush() {
    return true;
  }

  /**
   * Indicates whether a dataset query of this kind needs an agreement with the asking peer.
   *
   * With an agreement, an administrator decides for every single peer. Without one, a query is answered to every
   * connected peer as soon as the own kind is open, which is how security metadata has always been handled.
   *
   * @return true if only a peer with an accepted data exchange may ask, false if the open kind is sufficient
   */
  default boolean requiresGrant() {
    return true;
  }

  /**
   * Indicates whether the own kind starts closed and is opened by a decision of the administrator only.
   *
   * It is meant for data an installation should not share before somebody has thought about it. The editor of the own
   * entry shows such a kind as closed until it is saved, and an automatic answer to a data request never opens it.
   *
   * @return true if neither a default nor an automatic answer may open this kind
   */
  default boolean opensOnlyManually() {
    return false;
  }
}
