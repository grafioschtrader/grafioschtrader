package grafiosch.m2m.client;

import java.io.IOException;
import java.time.Duration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.http.codec.json.JacksonJsonDecoder;
import org.springframework.http.codec.json.JacksonJsonEncoder;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetProtocolLimits;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.gnet.model.msg.ApplicationInfo;
import grafiosch.rest.RequestMappings;
import io.netty.channel.ChannelOption;
import io.netty.handler.timeout.TimeoutException;
import io.netty.resolver.ResolvedAddressTypes;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * HTTP client for machine-to-machine (M2M) communication with remote GTNet instances.
 *
 * Uses Spring WebClient with Reactor Netty for non-blocking HTTP calls (though currently used in blocking mode via
 * .block()). Handles two types of requests:
 * <ul>
 * <li><b>Actuator Info</b>: GET to /actuator/info for liveness checks and metadata retrieval</li>
 * <li><b>GTNet Messages</b>: POST to /m2m/gtnet for all GTNet protocol messages</li>
 * </ul>
 *
 * <h3>Authentication</h3> M2M messages include the remote-supplied token in the Authorization header. This token was
 * exchanged during the handshake and must be validated by the receiving endpoint.
 *
 * <h3>Network Configuration</h3> The client is configured to prefer IPv6 addresses, which may need adjustment depending
 * on deployment environments.
 *
 * <h3>Error Handling</h3> Currently no explicit error handling - WebClient exceptions will propagate to callers. Future
 * improvements should include retry logic and proper error classification.
 */
@Service
public class BaseDataClient {

  private static final Logger log = LoggerFactory.getLogger(BaseDataClient.class);

  /** Standard HTTP Authorization header name. */
  public static final String AUTHORIZATION_HEADER = "Authorization";

  private final ObjectMapper objectMapper;

  private final GNetProtocolLimits protocolLimits;

  public BaseDataClient(ObjectMapper objectMapper, GNetProtocolLimits protocolLimits) {
    this.objectMapper = objectMapper;
    this.protocolLimits = protocolLimits;
  }

  /**
   * Result wrapper for M2M message sending operations. Distinguishes between successful delivery, HTTP errors, and
   * network failures.
   */
  public record SendResult(boolean serverReachable, boolean httpError, int httpStatusCode, MessageEnvelope response,
      boolean serverBusy, String errorMessage, String failureReason) {

    /** {@link #failureReason()} of an answer that exceeds {@code g.gnet.max.response.bytes}. */
    public static final String RESPONSE_TOO_LARGE = "RESPONSE_TOO_LARGE";

    /** {@link #failureReason()} of an answer that arrived but cannot be read as an envelope. */
    public static final String UNREADABLE_RESPONSE = "UNREADABLE_RESPONSE";

    /**
     * Message was successfully delivered and a response was received.
     */
    public static SendResult success(MessageEnvelope response) {
      return new SendResult(true, false, 200, response, response != null && response.serverBusy, null,
          null);
    }

    /**
     * Server is unreachable due to network/connection error.
     */
    public static SendResult unreachable() {
      return new SendResult(false, false, 0, null, false, null, null);
    }

    public static SendResult unreachable(String errorMessage) {
      return new SendResult(false, false, 0, null, false, errorMessage, null);
    }

    /**
     * Server responded with an HTTP error status (4xx, 5xx).
     *
     * @param statusCode   the HTTP status code
     * @param errorMessage the error response body from the server, if available
     */
    public static SendResult httpError(int statusCode, String errorMessage) {
      return new SendResult(true, true, statusCode, null, false, errorMessage, null);
    }

    /**
     * The server answered, but its answer could not be taken over. It is neither an HTTP error nor a lost connection,
     * so the online status of the peer must not change because of it.
     *
     * @param failureReason {@link #RESPONSE_TOO_LARGE} or {@link #UNREADABLE_RESPONSE}
     * @param errorMessage  what went wrong, for the log
     */
    public static SendResult unusable(String failureReason, String errorMessage) {
      return new SendResult(true, false, 200, null, false, errorMessage, failureReason);
    }

    /**
     * Server responded with an HTTP error status (4xx, 5xx).
     *
     * @deprecated Use {@link #httpError(int, String)} to capture error details.
     */
    @Deprecated
    public static SendResult httpError(int statusCode) {
      return httpError(statusCode, null);
    }

    /**
     * Returns true if the message was successfully delivered (server reachable and no HTTP error).
     */
    public boolean isDelivered() {
      return serverReachable && !httpError && response != null;
    }

    /**
     * Returns true if delivery failed (unreachable, HTTP error or an answer that could not be taken over).
     */
    public boolean isFailed() {
      return !serverReachable || httpError || failureReason != null;
    }

    /**
     * Whether the peer refused the message outright. The envelope is the protocol and the HTTP status stays 200 for
     * every protocol outcome, so a refusal is only visible in the answering code — which is why {@link #isDelivered()}
     * alone must never be read as success.
     *
     * <p>
     * The daily-limit refusal counts as well. Like the error it is an outcome of the transport, not an answer: the peer
     * processed nothing, and no decision will follow. Taking it for an accepted delivery left the request open for
     * good, which kept it undeletable and blocked deleting the peer.
     * </p>
     *
     * @return true when the peer answered with GT_NET_ERROR_S or GT_NET_DAILY_REQUEST_LIMIT_EXCEEDED_S
     */
    public boolean isRefused() {
      return isDelivered() && (response.messageCode == GNetCoreMessageCode.GT_NET_ERROR_S.getValue()
          || response.messageCode == GNetCoreMessageCode.GT_NET_DAILY_REQUEST_LIMIT_EXCEEDED_S.getValue());
    }

    /**
     * Whether the peer accepted the message: it processed it, took it for later decision, or answered it properly. This
     * is the semantic counterpart of {@link #isDelivered()}, which only says that the bytes arrived.
     *
     * @return true when the answer is anything other than an error
     */
    public boolean isAccepted() {
      return isDelivered() && !isRefused();
    }
  }

  /**
   * Retrieves application metadata from a remote instance's actuator endpoint. Uses Reactor Netty default connection
   * timeout.
   *
   * @param domainName the base URL of the remote instance (e.g., "https://example.com:8080")
   * @return application info with name, description and version
   * @throws WebClientResponseException if the remote returns an error status
   * @throws WebClientRequestException  if the remote is unreachable
   */
  public ApplicationInfo getActuatorInfo(String domainName) {
    return getActuatorInfo(domainName, 0);
  }

  /**
   * Retrieves application metadata from a remote instance's actuator endpoint.
   *
   * @param domainName               the base URL of the remote instance (e.g., "https://example.com:8080")
   * @param connectionTimeoutSeconds TCP connection timeout in seconds (0 = use Netty default)
   * @return application info with name, description and version
   * @throws WebClientResponseException if the remote returns an error status
   * @throws WebClientRequestException  if the remote is unreachable
   */
  public ApplicationInfo getActuatorInfo(String domainName, int connectionTimeoutSeconds) {
    return getWebClientForDomain(domainName, connectionTimeoutSeconds).get()
        .uri(uriBuilder -> uriBuilder.path(RequestMappings.ACTUATOR_MAP + "/info").build()).retrieve()
        .bodyToMono(ApplicationInfo.class).block();
  }

  /**
   * Sends an identity challenge to a URL and returns what answers it. Whether the answer proves that the URL leads back
   * to this instance is decided by {@code GNetInstanceIdentity}, not here.
   *
   * @param domainName               the base URL to ask (e.g., "https://example.com")
   * @param challenge                the challenge drawn by {@code GNetInstanceIdentity}
   * @param connectionTimeoutSeconds TCP connection and response timeout in seconds (0 = use Netty default)
   * @return the answer body, or null when the URL returned none
   * @throws WebClientResponseException if the URL returns an error status, e.g. 404 from an older instance
   * @throws WebClientRequestException  if the URL is unreachable
   */
  public String getIdentityAnswer(String domainName, String challenge, int connectionTimeoutSeconds) {
    return getWebClientForDomain(domainName, connectionTimeoutSeconds).get().uri(uriBuilder -> uriBuilder
        .path(RequestMappings.GTNET_IDENTITY_M2M_MAP).queryParam("challenge", challenge).build()).retrieve()
        .bodyToMono(String.class).block();
  }

  /**
   * Sends a GTNet message to a remote instance.
   *
   * @param tokenRemote     the authentication token received from the remote during handshake
   * @param targetDomain    the base URL of the remote instance
   * @param messageEnvelope the message to send
   * @return the response envelope from the remote
   * @throws WebClientResponseException if the remote returns an error (e.g., 401 for invalid token)
   * @throws WebClientRequestException  if the remote is unreachable
   */
  public MessageEnvelope sendToMsg(String tokenRemote, String targetDomain, MessageEnvelope messageEnvelope) {
    return sendToMsgWithStatus(tokenRemote, targetDomain, messageEnvelope).response();
  }

  /**
   * Sends a GTNet message to a remote instance and returns detailed status information. Uses Reactor Netty default
   * connection timeout.
   *
   * @param tokenRemote     the authentication token received from the remote during handshake
   * @param targetDomain    the base URL of the remote instance
   * @param messageEnvelope the message to send
   * @return SendResult containing reachability status, response, and remote server's busy flag
   */
  public SendResult sendToMsgWithStatus(String tokenRemote, String targetDomain, MessageEnvelope messageEnvelope) {
    return sendToMsgWithStatus(tokenRemote, targetDomain, messageEnvelope, 0);
  }

  /**
   * Sends a GTNet message to a remote instance and returns detailed status information.
   *
   * This method wraps the HTTP call with error handling to distinguish between: - Server reachable and responded
   * (serverReachable=true, response contains data) - Server unreachable due to network/connection error
   * (serverReachable=false)
   *
   * @param tokenRemote              the authentication token received from the remote during handshake
   * @param targetDomain             the base URL of the remote instance
   * @param messageEnvelope          the message to send
   * @param connectionTimeoutSeconds TCP connection timeout in seconds (0 = use Netty default)
   * @return SendResult containing reachability status, response, and remote server's busy flag
   */
  public SendResult sendToMsgWithStatus(String tokenRemote, String targetDomain, MessageEnvelope messageEnvelope,
      int connectionTimeoutSeconds) {
    try {
      WebClient.RequestBodySpec requestSpec = getWebClientForDomain(targetDomain, connectionTimeoutSeconds).post()
          .uri(uriBuilder -> uriBuilder.path(RequestMappings.GTNET_M2M_MAP).build())
          .contentType(org.springframework.http.MediaType.APPLICATION_JSON);

      if (tokenRemote != null) {
        requestSpec = requestSpec.header(AUTHORIZATION_HEADER, tokenRemote);
      }

      MessageEnvelope response = requestSpec.body(Mono.just(messageEnvelope), MessageEnvelope.class).retrieve()
          .bodyToMono(MessageEnvelope.class).block();

      if (response == null) {
        log.warn("GTNet server at {} returned 2xx but empty/null response body", targetDomain);
      } else {
        log.info("GTNet server reached at {}", targetDomain);
      }
      return SendResult.success(response);
    } catch (RuntimeException e) {
      return toFailedResult(targetDomain, e);
    }
  }

  /**
   * Classifies what went wrong. The size limit is looked for first, because the client may wrap it into an exception
   * that otherwise stands for an error status or a lost connection.
   */
  private static SendResult toFailedResult(String targetDomain, RuntimeException exception) {
    boolean connectionLost = exception instanceof WebClientRequestException;
    for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
      if (cause instanceof DataBufferLimitException) {
        log.warn("The answer of the GTNet server at {} is too large: {}", targetDomain, cause.getMessage());
        return SendResult.unusable(SendResult.RESPONSE_TOO_LARGE, cause.getMessage());
      }
      // A connection that breaks or times out while the body arrives is reported by the client as a response error
      connectionLost |= cause instanceof IOException || cause instanceof TimeoutException;
    }
    if (connectionLost) {
      log.warn("GTNet server unreachable at {}: {}", targetDomain, exception.getMessage());
      return SendResult.unreachable(exception.getMessage());
    }
    if (exception instanceof WebClientResponseException e && e.getStatusCode().isError()) {
      // Server responded with an error status (4xx, 5xx) - server is reachable but returned error
      String errorBody = e.getResponseBodyAsString();
      log.warn("GTNet server at {} returned error status {}: {} - Body: {}", targetDomain, e.getStatusCode(),
          e.getMessage(), errorBody);
      return SendResult.httpError(e.getStatusCode().value(), errorBody);
    }
    log.warn("The answer of the GTNet server at {} cannot be read: {}", targetDomain, exception.getMessage());
    return SendResult.unusable(SendResult.UNREADABLE_RESPONSE, exception.getMessage());
  }

  /**
   * Creates a WebClient configured for the specified domain with optional connection timeout.
   *
   * @param domainName               the base URL for the WebClient
   * @param connectionTimeoutSeconds TCP connection timeout in seconds (0 = use Netty default)
   * @return configured WebClient instance
   */
  private WebClient getWebClientForDomain(String domainName, int connectionTimeoutSeconds) {
    HttpClient httpClient = HttpClient.create().resolver(spec -> {
      spec.resolvedAddressTypes(ResolvedAddressTypes.IPV6_PREFERRED);
      spec.disableRecursionDesired(false);
    });

    if (connectionTimeoutSeconds > 0) {
      httpClient = httpClient.option(ChannelOption.CONNECT_TIMEOUT_MILLIS, connectionTimeoutSeconds * 1000)
          .responseTimeout(Duration.ofSeconds(connectionTimeoutSeconds));
    }

    return WebClient.builder().clientConnector(new ReactorClientHttpConnector(httpClient)).codecs(configurer -> {
      configurer.defaultCodecs().maxInMemorySize(protocolLimits.getMaxResponseBytes());
      configurer.defaultCodecs().jacksonJsonDecoder(new JacksonJsonDecoder((JsonMapper) objectMapper));
      configurer.defaultCodecs().jacksonJsonEncoder(new JacksonJsonEncoder((JsonMapper) objectMapper));
    }).baseUrl(domainName).build();
  }

}
