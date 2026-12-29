package grafiosch.types;

import java.util.Arrays;

/**
 * What a personal access token may do on the paths that accept it. The token never reaches a path outside the
 * application's machine endpoint, so the scope only distinguishes the kinds of tools there. The scopes are levels: each
 * one allows everything the ones before it allow, which {@link #includes(AccessTokenScope)} answers.
 */
public enum AccessTokenScope {
  /** Reading tools only. */
  READ((byte) 1),
  /**
   * Reading and writing tools. Every writing tool decides itself what it may write; the application lists the tools
   * that need this scope.
   */
  WRITE((byte) 2),
  /**
   * In addition tools that call an address named by the client or that create data visible to other users. A separate
   * level, because a text the client reads somewhere could make it send data to a foreign address this way.
   */
  WRITE_EXTERNAL((byte) 3);

  private final Byte value;

  private AccessTokenScope(final Byte value) {
    this.value = value;
  }

  public Byte getValue() {
    return this.value;
  }

  /**
   * Tells whether a token of this scope may use a tool.
   *
   * @param required the scope the tool needs
   * @return true when this scope is the required one or a higher level
   */
  public boolean includes(AccessTokenScope required) {
    return value >= required.value;
  }

  public static AccessTokenScope getAccessTokenScopeByValue(byte value) {
    return Arrays.stream(AccessTokenScope.values()).filter(e -> e.getValue().equals(value)).findFirst().orElse(null);
  }
}
