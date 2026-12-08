package grafiosch.webpush;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import grafiosch.common.PublicBaseUrl;
import grafiosch.entities.WebPushSubscription;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafiosch.repository.WebPushSubscriptionJpaRepository;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Sends one message to the devices of a user and keeps the delivery state of each subscription. Devices are addressed
 * one after the other through {@link WebPushTransport}; with at most 20 devices and a request timeout of 10 s one
 * message needs at most 200 s.
 *
 * <p>
 * Never logged: endpoint (a capability URL), client keys, JWT, payload and the unfiltered response body. Logged:
 * subscription id, platform, status and the short {@code reason} of an error body.
 * </p>
 */
@Service
public class WebPushService {
  private static final Logger log = LoggerFactory.getLogger(WebPushService.class);

  /**
   * Why push is unavailable, in the order the conditions are checked. {@code DEMO_ACCOUNT} concerns only the caller and
   * is reported by the configuration endpoint for a shared demo account, whose password is public.
   */
  public enum UnavailableReason {
    DISABLED, NO_PUBLIC_HTTPS_URL, KEY_UNAVAILABLE, DEMO_ACCOUNT
  }

  @Schema(description = "Whether Web Push can be used on this instance, and the public key for the subscription")
  public record WebPushConfigDTO(@Schema(description = "True when push is available") boolean available,
      @Schema(description = "The first unmet condition: DISABLED, NO_PUBLIC_HTTPS_URL, KEY_UNAVAILABLE or DEMO_ACCOUNT; null when available") UnavailableReason reason,
      @Schema(description = "Uncompressed VAPID public key as base64url, the applicationServerKey of the subscription; null when unavailable") String publicKey) {
  }

  private record Availability(UnavailableReason reason, VapidKeys keys, String subject) {
  }

  private final GlobalparametersJpaRepository parameters;
  private final WebPushVapidKeyService keyService;
  private final WebPushSubscriptionJpaRepository subscriptions;
  private final WebPushEndpointPolicy endpointPolicy;
  private final VapidJwt vapidJwt;
  private final WebPushTransport transport;

  public WebPushService(GlobalparametersJpaRepository parameters, WebPushVapidKeyService keyService,
      WebPushSubscriptionJpaRepository subscriptions, WebPushEndpointPolicy endpointPolicy, VapidJwt vapidJwt,
      WebPushTransport transport) {
    this.parameters = parameters;
    this.keyService = keyService;
    this.subscriptions = subscriptions;
    this.endpointPolicy = endpointPolicy;
    this.vapidJwt = vapidJwt;
    this.transport = transport;
  }

  /** Availability and public key as the clients receive them. */
  public WebPushConfigDTO config() {
    Availability availability = availability();
    return availability.reason() == null ? new WebPushConfigDTO(true, null, availability.keys().publicKey())
        : new WebPushConfigDTO(false, availability.reason(), null);
  }

  /**
   * The first unmet precondition of push.
   *
   * @return the reason, or empty when push is available
   */
  public Optional<UnavailableReason> unavailableReason() {
    return Optional.ofNullable(availability().reason());
  }

  private Availability availability() {
    if (!parameters.isWebPushEnabled()) {
      return new Availability(UnavailableReason.DISABLED, null, null);
    }
    PublicBaseUrl url = parameters.getPublicBaseUrl();
    if (!isPushSubject(url)) {
      return new Availability(UnavailableReason.NO_PUBLIC_HTTPS_URL, null, null);
    }
    return keyService.keys().map(keys -> new Availability(null, keys, url.toString()))
        .orElseGet(() -> new Availability(UnavailableReason.KEY_UNAVAILABLE, null, null));
  }

  /**
   * Whether the public address can be the VAPID subject. Stricter than the passkey rule: Apple rejects a subject that
   * is missing, {@code localhost} or not {@code https:}.
   */
  static boolean isPushSubject(PublicBaseUrl url) {
    return url != null && url.origin().startsWith("https://") && url.isDnsName()
        && !"localhost".equals(url.host().toLowerCase(Locale.ROOT));
  }

  /**
   * Sends a message to the devices of a user.
   *
   * @param idUser              the receiving user
   * @param message             the message
   * @param onlySubscriptionIds restricts the devices to these subscription ids, null for all devices of the user
   * @return the outcome per addressed subscription; empty without any request when push is unavailable
   */
  public WebPushResult sendToUser(Integer idUser, WebPushMessage message, Set<Integer> onlySubscriptionIds) {
    Availability availability = availability();
    if (availability.reason() != null) {
      return WebPushResult.EMPTY;
    }
    Map<Integer, WebPushOutcome> outcomes = new LinkedHashMap<>();
    Duration retryAfter = null;
    for (WebPushSubscription subscription : subscriptions.findByIdUserOrderByCreatedAt(idUser)) {
      if (onlySubscriptionIds != null && !onlySubscriptionIds.contains(subscription.getIdWebPushSubscription())) {
        continue;
      }
      WebPushTransport.Response response = sendOne(subscription, message, availability);
      WebPushOutcome outcome = record(subscription, response);
      outcomes.put(subscription.getIdWebPushSubscription(), outcome);
      if (outcome == WebPushOutcome.TRANSIENT && response.retryAfter() != null
          && (retryAfter == null || response.retryAfter().compareTo(retryAfter) > 0)) {
        retryAfter = response.retryAfter();
      }
    }
    return new WebPushResult(outcomes, retryAfter);
  }

  private WebPushTransport.Response sendOne(WebPushSubscription subscription, WebPushMessage message,
      Availability availability) {
    if (!endpointPolicy.isAllowed(subscription.getEndpoint())) {
      // A host removed from the allow-list after the subscription was stored
      return new WebPushTransport.Response(403, null, "endpoint not allowed");
    }
    URI endpoint = URI.create(subscription.getEndpoint());
    boolean full = subscription.isFullContent();
    byte[] payload = WebPushPayload.build(full ? message.title() : message.shortTitle(),
        full ? message.body() : message.shortBody(), message.topic(), message.url());
    byte[] body = WebPushCrypto.encrypt(P256.fromBase64Url(subscription.getP256dh()),
        P256.fromBase64Url(subscription.getAuth()), payload);
    Map<String, String> headers = new LinkedHashMap<>();
    headers.put("Authorization",
        vapidJwt.authorization(endpoint, availability.keys(), availability.subject(), Instant.now()));
    headers.put("Content-Encoding", "aes128gcm");
    headers.put("Content-Type", "application/octet-stream");
    headers.put("TTL", String.valueOf(Math.max(0, message.ttl().toSeconds())));
    headers.put("Urgency", message.urgency().headerValue());
    if (message.topic() != null) {
      headers.put("Topic", message.topic());
    }
    return transport.send(endpoint, headers, body);
  }

  /**
   * Applies the answer to the subscription the request was started for, conditional on its unchanged endpoint hash.
   */
  private WebPushOutcome record(WebPushSubscription subscription, WebPushTransport.Response response) {
    WebPushOutcome outcome = WebPushOutcome.ofStatus(response.status());
    Integer id = subscription.getIdWebPushSubscription();
    String hash = subscription.getEndpointHash();
    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
    String platform = WebPushEndpointPolicy.platform(subscription.getEndpoint());
    switch (outcome) {
    case ACCEPTED -> subscriptions.recordSuccess(id, hash, now);
    case GONE -> {
      subscriptions.deleteGone(id, hash);
      log.info("Push subscription {} ({}) is gone at the push service, status {}", id, platform, response.status());
    }
    case REJECTED -> {
      subscriptions.recordFailure(id, hash, now, (short) response.status());
      log.error("Push to subscription {} ({}) rejected, status {}, reason {}", id, platform, response.status(),
          response.reason());
    }
    case TRANSIENT -> {
      subscriptions.recordFailure(id, hash, now, (short) response.status());
      log.warn("Push to subscription {} ({}) failed transiently, status {}, reason {}", id, platform,
          response.status(), response.reason());
    }
    }
    return outcome;
  }
}
