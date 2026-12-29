package grafioschtrader.mcp.oauth;

import static org.springframework.http.MediaType.APPLICATION_JSON_VALUE;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import grafiosch.config.LimitKeyBaseConfig;
import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafiosch.repository.OAuthAuthorizationJpaRepository;
import grafiosch.service.DemoAccountService;
import grafiosch.service.EntityLimitService;
import grafiosch.types.AccessTokenScope;
import grafioschtrader.mcp.oauth.ClientMetadataService.ClientMetadata;
import grafioschtrader.mcp.oauth.OAuthRequestStore.CodeGrant;
import grafioschtrader.mcp.oauth.OAuthRequestStore.PendingRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.servlet.http.HttpServletRequest;

/**
 * The two server steps behind the Angular authorization page. The page receives the authorization request of a client
 * as query parameters, has it validated here, lets the user log in if necessary, shows the consent and finally sends
 * the browser to the address this resource returns.
 *
 * <ul>
 * <li>{@code validate} is anonymous and bounded per client address. An unknown client or a redirect URI that its
 * metadata document does not list is reported to the page only, never redirected, so GT cannot be used as an open
 * redirector. Every other refusal is returned as the client's redirect URI with {@code error}, {@code state} and
 * {@code iss}.</li>
 * <li>{@code consent} needs the GT login of the user in the home tenant. An approval issues a one-time code bound to
 * client, redirect URI, code challenge, scope, resource and user; a refusal answers {@code access_denied}.</li>
 * </ul>
 */
@RestController
@ConditionalOnProperty(prefix = "gt.use", name = "mcp", havingValue = "true")
public class OAuthAuthorizeResource {

  private final McpOAuthEndpoints endpoints;
  private final ClientMetadataService clientMetadataService;
  private final OAuthRequestStore requestStore;
  private final OAuthValidateRateLimiter rateLimiter;
  private final OAuthAuthorizationJpaRepository oAuthAuthorizationJpaRepository;
  private final EntityLimitService entityLimitService;
  private final DemoAccountService demoAccountService;

  public OAuthAuthorizeResource(McpOAuthEndpoints endpoints, ClientMetadataService clientMetadataService,
      OAuthRequestStore requestStore, OAuthValidateRateLimiter rateLimiter,
      OAuthAuthorizationJpaRepository oAuthAuthorizationJpaRepository, EntityLimitService entityLimitService,
      DemoAccountService demoAccountService) {
    this.endpoints = endpoints;
    this.clientMetadataService = clientMetadataService;
    this.requestStore = requestStore;
    this.rateLimiter = rateLimiter;
    this.oAuthAuthorizationJpaRepository = oAuthAuthorizationJpaRepository;
    this.entityLimitService = entityLimitService;
    this.demoAccountService = demoAccountService;
  }

  @Schema(description = "The query parameters of an OAuth authorization request, as the authorization page received them")
  public record AuthorizationRequest(@JsonProperty("response_type") String responseType,
      @JsonProperty("client_id") String clientId, @JsonProperty("redirect_uri") String redirectUri,
      @JsonProperty("state") String state, @JsonProperty("code_challenge") String codeChallenge,
      @JsonProperty("code_challenge_method") String codeChallengeMethod, @JsonProperty("scope") String scope,
      @JsonProperty("resource") String resource) {
  }

  @Schema(description = """
      Outcome of the validation. Either the request is valid and waits for the consent (authorizationRequestId with the
      client's name), or it is refused: with redirect when the client may be told, without when the page has to show
      the error itself.""")
  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record ValidationResponse(String authorizationRequestId, String clientName, String clientHost, String scope,
      String error, String redirect) {
  }

  @Schema(description = """
      The user's decision on a validated authorization request. allowWrite is the user's explicit permission to create
      and delete alerts, allowExternal in addition the one to let GT call addresses the client names and to save generic
      connectors every user sees. Each only takes effect when the client asked for the scope and the home tenant is
      writable, and allowExternal only together with allowWrite.""")
  public record ConsentRequest(String authorizationRequestId, boolean approve, Boolean allowWrite,
      Boolean allowExternal) {
  }

  @Schema(description = "Where the browser goes next: back to the client, with a code or with an error")
  public record RedirectResponse(String redirect) {
  }

  @Operation(summary = "Validates an OAuth authorization request before the consent", tags = { "oauth" })
  @PostMapping(value = McpOAuthEndpoints.VALIDATE_PATH, produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<ValidationResponse> validate(@RequestBody AuthorizationRequest request,
      HttpServletRequest httpRequest) {
    if (!endpoints.isOAuthAvailable()) {
      return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
    }
    if (!rateLimiter.tryAcquire(httpRequest)) {
      return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(error("temporarily_unavailable", null));
    }
    ClientMetadata client = clientMetadataService.findClient(request.clientId());
    if (client == null) {
      return ResponseEntity.badRequest().body(error("invalid_client", null));
    }
    if (!client.allowsRedirectUri(request.redirectUri())) {
      return ResponseEntity.badRequest().body(error("invalid_redirect_uri", null));
    }
    String refusal = refusal(request);
    if (refusal != null) {
      return ResponseEntity.ok(error(refusal, redirectWithError(request.redirectUri(), refusal, request.state())));
    }
    AccessTokenScope scope = OAuthScopes.toScope(request.scope()).orElseThrow();
    String id = requestStore.putRequest(new PendingRequest(client.clientId(), client.clientName(), client.clientHost(),
        request.redirectUri(), request.state(), request.codeChallenge(), scope, request.resource(), System.nanoTime()));
    if (id == null) {
      return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(error("temporarily_unavailable", null));
    }
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new ValidationResponse(id, client.clientName(),
        client.clientHost(), OAuthScopes.toOAuthScope(scope), null, null));
  }

  /** The checks whose failure may be reported to the client, which is known and its redirect URI registered. */
  private String refusal(AuthorizationRequest request) {
    if (!"code".equals(request.responseType())) {
      return "unsupported_response_type";
    }
    if (!"S256".equals(request.codeChallengeMethod()) || !Pkce.isValidChallenge(request.codeChallenge())) {
      return "invalid_request";
    }
    if (OAuthScopes.toScope(request.scope()).isEmpty()) {
      return "invalid_scope";
    }
    String resource = endpoints.getResource();
    if (resource == null || !resource.equals(request.resource())) {
      return "invalid_target";
    }
    return null;
  }

  @Operation(summary = "Records the user's consent and returns the redirect back to the client", tags = { "oauth" })
  @PostMapping(value = McpOAuthEndpoints.CONSENT_PATH, produces = APPLICATION_JSON_VALUE)
  public ResponseEntity<RedirectResponse> consent(@RequestBody ConsentRequest consent) {
    if (!endpoints.isOAuthAvailable()) {
      return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
    }
    User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    if (!user.getIdTenant().equals(user.getActualIdTenant())) {
      // Tokens always read the home tenant; consenting from another tenant would suggest otherwise
      throw new DataViolationException("oauth.client", "g.access.token.switched.tenant", null);
    }
    PendingRequest pending = requestStore.takeRequest(consent.authorizationRequestId());
    if (pending == null) {
      throw new DataViolationException("oauth.client", "gt.mcp.oauth.request.expired", null);
    }
    // A demo account gets no authorization: anybody holding the public password would hand an MCP client a
    // long-lived bearer access. The client learns this the regular OAuth way, as a refusal.
    if (!consent.approve() || demoAccountService.isDemo(user)) {
      return ResponseEntity
          .ok(new RedirectResponse(redirectWithError(pending.redirectUri(), "access_denied", pending.state())));
    }
    if (oAuthAuthorizationJpaRepository.findByIdUserAndClientId(user.getIdUser(), pending.clientId()).isEmpty()
        && !entityLimitService.fitsWithinLimit(user, LimitKeyBaseConfig.KEY_OAUTH_AUTHORIZATION, null, 1)) {
      throw new DataViolationException("oauth.client", "MAX_OAUTH_AUTHORIZATION", null);
    }
    String code = requestStore
        .putCode(new CodeGrant(user.getIdUser(), pending.clientId(), pending.clientName(), pending.redirectUri(),
            pending.codeChallenge(), grantedScope(pending, consent, user), pending.resource(), System.nanoTime()));
    if (code == null) {
      return ResponseEntity.ok(
          new RedirectResponse(redirectWithError(pending.redirectUri(), "temporarily_unavailable", pending.state())));
    }
    return ResponseEntity.ok().cacheControl(CacheControl.noStore())
        .body(new RedirectResponse(redirect(pending.redirectUri(), "code", code, pending.state())));
  }

  /**
   * The scope the user actually grants. A client asks for every scope it was told about, so a request for
   * {@code mcp.write} or {@code mcp.external} alone grants neither: the user has to tick each of them, and a user whose
   * home tenant is read-only cannot grant them at all. Everything else receives reading.
   */
  static AccessTokenScope grantedScope(PendingRequest pending, ConsentRequest consent, User user) {
    if (!pending.scope().includes(AccessTokenScope.WRITE) || !Boolean.TRUE.equals(consent.allowWrite())
        || user.isHomeTenantReadOnly()) {
      return AccessTokenScope.READ;
    }
    return pending.scope().includes(AccessTokenScope.WRITE_EXTERNAL) && Boolean.TRUE.equals(consent.allowExternal())
        ? AccessTokenScope.WRITE_EXTERNAL
        : AccessTokenScope.WRITE;
  }

  private String redirectWithError(String redirectUri, String error, String state) {
    return redirect(redirectUri, "error", error, state);
  }

  /**
   * Appends the answer to the validated redirect URI of the request, which is used unchanged. The state goes back
   * unchanged, and iss (RFC 9207) lets the client check which server answered.
   */
  private String redirect(String redirectUri, String name, String value, String state) {
    StringBuilder url = new StringBuilder(redirectUri).append(redirectUri.contains("?") ? '&' : '?');
    url.append(name).append('=').append(encode(value));
    if (state != null) {
      url.append("&state=").append(encode(state));
    }
    return url.append("&iss=").append(encode(endpoints.getIssuer())).toString();
  }

  private static String encode(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private static ValidationResponse error(String error, String redirect) {
    return new ValidationResponse(null, null, null, null, error, redirect);
  }
}
