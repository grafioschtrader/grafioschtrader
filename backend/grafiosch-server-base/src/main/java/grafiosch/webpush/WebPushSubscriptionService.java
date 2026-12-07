package grafiosch.webpush;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.config.LimitKeyBaseConfig;
import grafiosch.dto.WebPushDeviceDTO;
import grafiosch.entities.User;
import grafiosch.entities.UserAccessToken;
import grafiosch.entities.WebPushSubscription;
import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafiosch.exceptions.ResourceNotFoundException;
import grafiosch.repository.UserJpaRepository;
import grafiosch.repository.WebPushSubscriptionJpaRepository;
import grafiosch.service.DailyLimitService;
import grafiosch.service.EntityLimitService;
import grafiosch.types.OperationType;
import jakarta.persistence.EntityManager;

/**
 * The devices of a user: explicit activation, confirmation after a sign-in, renaming, the content choice, deletion and
 * the test notification. Only the activation creates a row or takes one over; the confirmation never does, so a device
 * removed from the list stays removed until the user activates it again on that device.
 *
 * <p>
 * Activation, renaming, the content switch and deletion use the daily budget {@code WebPushSubscription}; refreshing an
 * own row, the confirmation and the test notification do not.
 * </p>
 */
@Service
public class WebPushSubscriptionService {
  private static final String ENTITY_NAME = WebPushSubscription.class.getSimpleName();
  private static final Duration TEST_TTL = Duration.ofMinutes(10);

  /** Answer of the confirmation after a sign-in. */
  public enum ConfirmState {
    /** The row belongs to the caller; its confirmation time was refreshed. */
    OWN,
    /** No row has this endpoint hash. */
    UNKNOWN,
    /** The row belongs to another user of the same browser. */
    OTHER_USER
  }

  /** Explicit activation of the browser that sends the request. */
  public record Activation(String endpoint, String p256dh, String auth, String deviceName) {
  }

  private final WebPushSubscriptionJpaRepository subscriptions;
  private final UserJpaRepository users;
  private final DailyLimitService dailyLimits;
  private final EntityLimitService entityLimits;
  private final WebPushService webPushService;
  private final MessageSource messages;
  private final EntityManager entityManager;

  public WebPushSubscriptionService(WebPushSubscriptionJpaRepository subscriptions, UserJpaRepository users,
      DailyLimitService dailyLimits, EntityLimitService entityLimits, WebPushService webPushService,
      MessageSource messages, EntityManager entityManager) {
    this.subscriptions = subscriptions;
    this.users = users;
    this.dailyLimits = dailyLimits;
    this.entityLimits = entityLimits;
    this.webPushService = webPushService;
    this.messages = messages;
    this.entityManager = entityManager;
  }

  /** Hex SHA-256 of an endpoint, the key by which a browser names its subscription. */
  public static String endpointHash(String endpoint) {
    return UserAccessToken.hashToken(endpoint);
  }

  /**
   * The devices of the user.
   *
   * @param idUser           the user
   * @param thisEndpointHash endpoint hash of the requesting browser, may be null
   */
  public List<WebPushDeviceDTO> list(Integer idUser, String thisEndpointHash) {
    return subscriptions.findByIdUserOrderByCreatedAt(idUser).stream().map(s -> toDto(s, thisEndpointHash)).toList();
  }

  private static WebPushDeviceDTO toDto(WebPushSubscription s, String thisEndpointHash) {
    return new WebPushDeviceDTO(s.getIdWebPushSubscription(), s.getDeviceName(), s.isFullContent(),
        WebPushEndpointPolicy.platform(s.getEndpoint()), s.getCreatedAt(), s.getLastSeenAt(), s.getLastSuccessAt(),
        s.getFailureCount(), s.getEndpointHash().equals(thisEndpointHash));
  }

  /**
   * Activates the requesting browser for the user. The user row is locked, so two parallel activations at nine of ten
   * devices yield one more device, not two. An own row is refreshed without using the budget; a row of another user of
   * the same browser is taken over only when the caller stays within the limit, otherwise it stays unchanged.
   *
   * @param idUser     the activating user
   * @param activation endpoint, client keys and device name of the browser
   * @return the device as stored
   */
  @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
  public WebPushDeviceDTO activate(Integer idUser, Activation activation) {
    entityManager.clear();
    User user = users.lockById(idUser).orElseThrow();
    String endpoint = activation.endpoint() == null ? null : activation.endpoint().trim();
    String hash = endpoint == null ? "" : endpointHash(endpoint);
    String deviceName = activation.deviceName() == null ? null : activation.deviceName().trim();
    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
    Optional<WebPushSubscription> existing = endpoint == null ? Optional.empty()
        : subscriptions.findByEndpointHash(hash);
    if (existing.isPresent() && idUser.equals(existing.get().getIdUser())) {
      WebPushSubscription own = existing.get();
      own.activate(idUser, activation.p256dh(), activation.auth(), deviceName, now);
      return toDto(subscriptions.saveOnlyAttributes(own), hash);
    }
    dailyLimits.check(user, ENTITY_NAME, 1);
    if (!entityLimits.fitsWithinLimit(user, LimitKeyBaseConfig.KEY_WEB_PUSH_SUBSCRIPTION, null, 1)) {
      throw new GeneralNotTranslatedWithArgumentsException("MAX_WEB_PUSH_SUBSCRIPTION", null);
    }
    WebPushSubscription subscription = existing.orElseGet(
        () -> new WebPushSubscription(idUser, endpoint, hash, activation.p256dh(), activation.auth(), deviceName, now));
    subscription.activate(idUser, activation.p256dh(), activation.auth(), deviceName, now);
    WebPushSubscription saved = subscriptions.saveOnlyAttributes(subscription);
    dailyLimits.log(idUser, ENTITY_NAME, OperationType.ADD, 1);
    return toDto(saved, hash);
  }

  /**
   * Confirms the subscription of the browser after a sign-in; never creates or takes over a row.
   *
   * @param idUser       the signed-in user
   * @param endpointHash endpoint hash of the browser's subscription
   * @return whose row it is
   */
  @Transactional
  public ConfirmState confirm(Integer idUser, String endpointHash) {
    Optional<WebPushSubscription> row = endpointHash == null ? Optional.empty()
        : subscriptions.findByEndpointHash(endpointHash);
    if (row.isEmpty()) {
      return ConfirmState.UNKNOWN;
    }
    if (!idUser.equals(row.get().getIdUser())) {
      return ConfirmState.OTHER_USER;
    }
    subscriptions.touchLastSeen(row.get().getIdWebPushSubscription(), LocalDateTime.now(ZoneOffset.UTC));
    return ConfirmState.OWN;
  }

  /**
   * Renames a device and sets its content choice.
   *
   * @throws ResourceNotFoundException when the device is not the user's
   */
  @Transactional(rollbackFor = Exception.class)
  public WebPushDeviceDTO update(User user, Integer id, String deviceName, boolean fullContent) {
    WebPushSubscription subscription = own(user.getIdUser(), id);
    dailyLimits.check(user, ENTITY_NAME, 1);
    subscription.setDeviceName(deviceName == null ? null : deviceName.trim());
    subscription.setFullContent(fullContent);
    WebPushSubscription saved = subscriptions.saveOnlyAttributes(subscription);
    dailyLimits.log(user.getIdUser(), ENTITY_NAME, OperationType.UPDATE, 1);
    return toDto(saved, null);
  }

  /**
   * Deletes a device of the user, from any of the user's browsers.
   *
   * @throws ResourceNotFoundException when the device is not the user's
   */
  @Transactional(rollbackFor = Exception.class)
  public void delete(User user, Integer id) {
    dailyLimits.check(user, ENTITY_NAME, 1);
    if (subscriptions.deleteOwn(id, user.getIdUser()) != 1) {
      throw new ResourceNotFoundException(id);
    }
    dailyLimits.log(user.getIdUser(), ENTITY_NAME, OperationType.DELETE, 1);
  }

  /**
   * Deletes the subscription of the requesting browser when it belongs to the user.
   *
   * @return true when a row was deleted
   */
  @Transactional(rollbackFor = Exception.class)
  public boolean deleteThis(User user, String endpointHash) {
    Optional<WebPushSubscription> row = endpointHash == null ? Optional.empty()
        : subscriptions.findByEndpointHash(endpointHash);
    if (row.isEmpty() || !user.getIdUser().equals(row.get().getIdUser())) {
      return false;
    }
    delete(user, row.get().getIdWebPushSubscription());
    return true;
  }

  /**
   * Sends a test notification with the full text to one device of the user.
   *
   * @return the outcome; null when push is unavailable
   * @throws ResourceNotFoundException when the device is not the user's
   */
  public WebPushOutcome test(User user, Integer id) {
    own(user.getIdUser(), id);
    var locale = user.createAndGetJavaLocale();
    String title = messages.getMessage("g.push.test.title", null, locale);
    String body = messages.getMessage("g.push.test.body", null, locale);
    WebPushMessage message = new WebPushMessage(title, body, title, body, null, WebPushMessage.Urgency.HIGH, null,
        TEST_TTL);
    return webPushService.sendToUser(user.getIdUser(), message, Set.of(id)).outcomes().get(id);
  }

  private WebPushSubscription own(Integer idUser, Integer id) {
    return subscriptions.findByIdWebPushSubscriptionAndIdUser(id, idUser)
        .orElseThrow(() -> new ResourceNotFoundException(id));
  }
}
