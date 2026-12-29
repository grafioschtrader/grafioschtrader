package grafioschtrader.mcp.oauth;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import grafiosch.types.AccessTokenScope;

/**
 * Translates between the OAuth scopes of the MCP server and {@link AccessTokenScope}. {@code mcp.read} is
 * {@link AccessTokenScope#READ}, {@code mcp.write} is {@link AccessTokenScope#WRITE} and {@code mcp.external} is
 * {@link AccessTokenScope#WRITE_EXTERNAL}; each includes the ones before it. A request for more than reading only says
 * what the client asks for: the consent grants each further scope only when the user ticks it, so
 * the scope of an authorization can be smaller than the requested one.
 */
public final class OAuthScopes {

  /** All scopes, each including the ones before it. */
  static final List<String> SUPPORTED = List.of(McpOAuthEndpoints.SCOPE_READ, McpOAuthEndpoints.SCOPE_WRITE,
      McpOAuthEndpoints.SCOPE_EXTERNAL);

  private OAuthScopes() {
  }

  /**
   * Parses the space separated scope parameter of a request.
   *
   * @param scope the parameter; null or blank means reading
   * @return the highest of the requested scopes, or empty when the parameter names an unknown scope
   */
  public static Optional<AccessTokenScope> toScope(String scope) {
    if (scope == null || scope.isBlank()) {
      return Optional.of(AccessTokenScope.READ);
    }
    Set<String> requested = Arrays.stream(scope.trim().split("\\s+")).collect(Collectors.toSet());
    if (!SUPPORTED.containsAll(requested)) {
      return Optional.empty();
    }
    if (requested.contains(McpOAuthEndpoints.SCOPE_EXTERNAL)) {
      return Optional.of(AccessTokenScope.WRITE_EXTERNAL);
    }
    return Optional
        .of(requested.contains(McpOAuthEndpoints.SCOPE_WRITE) ? AccessTokenScope.WRITE : AccessTokenScope.READ);
  }

  public static String toOAuthScope(AccessTokenScope scope) {
    return String.join(" ", SUPPORTED.subList(0, scope.getValue()));
  }
}
