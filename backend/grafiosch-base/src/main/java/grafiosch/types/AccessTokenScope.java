package grafiosch.types;

import java.util.Arrays;

/**
 * What a personal access token may do on the paths that accept it. The token never reaches a path outside the
 * application's machine endpoint, so the scope only distinguishes reading from writing there. {@link #WRITE} is the
 * value 2 and not a flag added to {@link #READ}: "may write" means {@code scope == WRITE}.
 */
public enum AccessTokenScope {
  /** Reading tools only. */
  READ((byte) 1),
  /**
   * Reading and writing tools. Every writing tool decides itself what it may write; the application lists the tools that
   * need this scope.
   */
  WRITE((byte) 2);

  private final Byte value;

  private AccessTokenScope(final Byte value) {
    this.value = value;
  }

  public Byte getValue() {
    return this.value;
  }

  public static AccessTokenScope getAccessTokenScopeByValue(byte value) {
    return Arrays.stream(AccessTokenScope.values()).filter(e -> e.getValue().equals(value)).findFirst().orElse(null);
  }
}
