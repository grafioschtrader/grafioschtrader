package grafioschtrader.mcp.oauth;

import java.util.Arrays;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import grafiosch.types.AccessTokenScope;

/**
 * Translates between the OAuth scopes of the MCP server and {@link AccessTokenScope}. {@code mcp.read} is
 * {@link AccessTokenScope#READ}; {@code mcp.write} is {@link AccessTokenScope#WRITE}, which includes reading. A request
 * for {@code mcp.write} only says what the client asks for: the consent grants writing only when the user ticks it, so
 * the scope of an authorization can be smaller than the requested one.
 */
public final class OAuthScopes {

  private static final Set<String> KNOWN = Set.of(McpOAuthEndpoints.SCOPE_READ, McpOAuthEndpoints.SCOPE_WRITE);

  private OAuthScopes() {
  }

  /**
   * Parses the space separated scope parameter of a request.
   *
   * @param scope the parameter; null or blank means reading
   * @return the requested scope, {@link AccessTokenScope#WRITE} when {@code mcp.write} is among the requested ones, or
   *         empty when the parameter names an unknown scope
   */
  public static Optional<AccessTokenScope> toScope(String scope) {
    if (scope == null || scope.isBlank()) {
      return Optional.of(AccessTokenScope.READ);
    }
    Set<String> requested = Arrays.stream(scope.trim().split("\\s+")).collect(Collectors.toSet());
    if (!KNOWN.containsAll(requested)) {
      return Optional.empty();
    }
    return Optional
        .of(requested.contains(McpOAuthEndpoints.SCOPE_WRITE) ? AccessTokenScope.WRITE : AccessTokenScope.READ);
  }

  public static String toOAuthScope(AccessTokenScope scope) {
    return scope == AccessTokenScope.WRITE ? McpOAuthEndpoints.SCOPE_READ + " " + McpOAuthEndpoints.SCOPE_WRITE
        : McpOAuthEndpoints.SCOPE_READ;
  }
}
