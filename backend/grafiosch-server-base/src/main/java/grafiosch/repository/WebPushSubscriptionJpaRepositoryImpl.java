package grafiosch.repository;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;

import grafiosch.entities.WebPushSubscription;
import grafiosch.exceptions.DataViolationException;
import grafiosch.webpush.P256;
import grafiosch.webpush.WebPushEndpointPolicy;

public class WebPushSubscriptionJpaRepositoryImpl implements WebPushSubscriptionJpaRepositoryCustom {
  private static final int AUTH_SECRET_LENGTH = 16;

  @Autowired
  @Lazy
  private WebPushSubscriptionJpaRepository webPushSubscriptionJpaRepository;

  @Autowired
  private WebPushEndpointPolicy endpointPolicy;

  @Override
  public WebPushSubscription saveOnlyAttributes(WebPushSubscription subscription) {
    validate(subscription);
    return webPushSubscriptionJpaRepository.save(subscription);
  }

  /**
   * Rejects an endpoint outside the allow-list, client keys that cannot encrypt a message and an unusable device name.
   */
  private void validate(WebPushSubscription subscription) {
    String endpoint = subscription.getEndpoint();
    if (endpoint == null || endpoint.length() > WebPushSubscription.ENDPOINT_MAX_LENGTH
        || !endpointPolicy.isAllowed(endpoint)) {
      throw new DataViolationException("web.push.endpoint", "web.push.invalid", null);
    }
    if (!isValidKeys(subscription.getP256dh(), subscription.getAuth())) {
      throw new DataViolationException("web.push.keys", "web.push.invalid", null);
    }
    String name = subscription.getDeviceName();
    if (name == null || name.isBlank() || name.length() > WebPushSubscription.DEVICE_NAME_MAX_LENGTH) {
      throw new DataViolationException("device.name", "web.push.invalid", null);
    }
  }

  /** {@code p256dh} decodes to a point of P-256, {@code auth} to 16 bytes. */
  static boolean isValidKeys(String p256dh, String auth) {
    try {
      P256.decodePoint(P256.fromBase64Url(p256dh));
      return P256.fromBase64Url(auth).length == AUTH_SECRET_LENGTH;
    } catch (RuntimeException _) {
      return false;
    }
  }
}
