package grafioschtrader.service;

import java.time.*;
import java.util.*;

import org.springframework.context.MessageSource;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.BaseConstants;
import grafiosch.dto.MailSendForwardDefaultBase;
import grafiosch.entities.*;
import grafiosch.repository.*;
import grafiosch.service.*;
import grafiosch.types.*;
import grafiosch.webpush.WebPushMessage;
import grafiosch.webpush.WebPushPayload;
import grafiosch.webpush.WebPushResult;
import grafiosch.webpush.WebPushService;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.entities.AlgoMessageAlert;
import grafioschtrader.repository.*;
import grafioschtrader.types.MessageGTComType;

/**
 * Durable per-channel delivery. Database leases fence retries; SMTP and push are performed outside database
 * transactions. One pass tries every open channel in the order internal, push, external, and commits each completion
 * before the next step starts, so an outage of one channel never holds back another and a completed step is never
 * repeated.
 */
@Service
public class AlgoAlarmDeliveryService {
  private final AlgoMessageAlertJpaRepository alarms;
  private final TenantJpaRepository tenants;
  private final AlgoStrategyJpaRepository strategies;
  private final UserJpaRepository users;
  private final TenantAccessJpaRepository access;
  private final MailSettingForwardJpaRepository settings;
  private final MailEntityJpaRepository mailEntities;
  private final SendMailInternalExternalService mail;
  private final MailExternalService smtp;
  private final MessageSource messages;
  private final AlgoAlarmTextRenderer renderer;
  private final WebPushService webPush;
  private final WebPushSubscriptionJpaRepository pushSubscriptions;
  private final FeatureConfig features;
  private final TransactionTemplate transaction;
  /** Short title of a push notification on a device without full content. */
  private static final String PUSH_SHORT_TITLE = "Grafioschtrader";
  private Clock clock = Clock.systemUTC();

  @org.springframework.beans.factory.annotation.Autowired
  private AlgoMonitoringService monitoring;

  public AlgoAlarmDeliveryService(AlgoMessageAlertJpaRepository alarms, TenantJpaRepository tenants,
      AlgoStrategyJpaRepository strategies, UserJpaRepository users, TenantAccessJpaRepository access,
      MailSettingForwardJpaRepository settings, MailEntityJpaRepository mailEntities,
      SendMailInternalExternalService mail, MailExternalService smtp, MessageSource messages, WebPushService webPush,
      WebPushSubscriptionJpaRepository pushSubscriptions, FeatureConfig features, PlatformTransactionManager manager) {
    this.alarms = alarms;
    this.tenants = tenants;
    this.strategies = strategies;
    this.users = users;
    this.access = access;
    this.settings = settings;
    this.mailEntities = mailEntities;
    this.mail = mail;
    this.smtp = smtp;
    this.messages = messages;
    this.renderer = new AlgoAlarmTextRenderer(messages);
    this.webPush = webPush;
    this.pushSubscriptions = pushSubscriptions;
    this.features = features;
    transaction = new TransactionTemplate(manager);
    transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  private LocalDateTime now() {
    return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
  }

  /** Delivery is the transport of every alert, so it depends on the alert feature alone. */
  private boolean enabled() {
    return features.isAlert();
  }

  /** Checks only pending transport work, independently of exchange calendars and evaluation intervals. */
  public boolean hasDueDeliveries() {
    return enabled() && !alarms.dueDeliveries(now(), PageRequest.of(0, 1)).isEmpty();
  }

  /** A bounded batch reserves each alarm immediately before sending it. */
  public void deliverPending() {
    if (!enabled())
      return;
    for (Integer id : alarms.dueDeliveries(now(), PageRequest.of(0, 25))) {
      if (!enabled())
        break;
      deliverDue(id);
    }
  }

  /**
   * One delivery attempt of one alarm: reserves it, runs its open channels and records a failure for the next attempt.
   * An alarm that is not due, or is reserved by another pass, is left alone.
   *
   * @param id the alarm
   */
  void deliverDue(Integer id) {
    String token = UUID.randomUUID().toString();
    try {
      AlgoMessageAlert a = transaction.execute(_ -> claim(id, token));
      if (a != null)
        deliverOne(id, token, a);
    } catch (Exception e) {
      transaction.executeWithoutResult(_ -> failed(id, token, e, null));
    }
  }

  /**
   * Runs the open channels of one claimed alarm. A failing step is remembered and the following steps still run; the
   * recipient, permission and lease check runs again before every external step.
   */
  private void deliverOne(Integer id, String token, AlgoMessageAlert claimed) throws Exception {
    Exception failure = null;
    Duration retryAfter = null;
    if (needsInternal(claimed) && claimed.getInternalCompletedAt() == null) {
      try {
        transaction.executeWithoutResult(_ -> completeInternal(id, token));
      } catch (Exception e) {
        failure = e;
      }
    }
    AlgoMessageAlert a = transaction.execute(_ -> authorizedClaim(id, token));
    if (a == null)
      return;
    if (needsPush(a) && a.getPushCompletedAt() == null) {
      try {
        PushStepResult push = pushStep(id, token, a);
        if (push.failed()) {
          failure = failure == null ? new IllegalStateException("Push not yet accepted by every device") : failure;
          retryAfter = push.retryAfter();
        }
      } catch (Exception e) {
        failure = failure == null ? e : failure;
      }
    }
    if (needsExternal(a) && a.getExternalCompletedAt() == null) {
      a = transaction.execute(_ -> authorizedClaim(id, token));
      if (a == null)
        return;
      try {
        smtp.sendSimpleMessage(a.getRecipientEmail(), "GT: " + a.getDeliverySubject(), a.getDeliveryBody());
        transaction.executeWithoutResult(_ -> {
          AlgoMessageAlert locked = locked(id, token);
          if (locked != null)
            locked.setExternalCompletedAt(now());
        });
      } catch (Exception e) {
        failure = failure == null ? e : failure;
      }
    }
    if (failure != null) {
      Exception cause = failure;
      Duration delay = retryAfter;
      transaction.executeWithoutResult(_ -> failed(id, token, cause, delay));
    } else {
      transaction.executeWithoutResult(_ -> finished(id, token));
    }
  }

  /**
   * Ends a pass in which every open step completed. An alarm with push as its only channel fails visibly when no device
   * accepted it, because no message records it.
   */
  private void finished(Integer id, String token) {
    AlgoMessageAlert locked = locked(id, token);
    if (locked == null)
      return;
    if (isPushOnly(locked) && !AlgoAlarmPushProgress.isSuccess(locked.getPushOutcome())) {
      locked.setDeliveryStatus("FAILED");
      locked.setDeliveryError(locked.getPushOutcome());
    } else {
      locked.setDeliveryStatus("DELIVERED");
      locked.setDeliveryError(null);
    }
    clearLease(locked);
    locked.setNextAttemptAt(null);
  }

  /** Whether the push step failed and must be repeated, and the delay a push service asked for. */
  private record PushStepResult(boolean failed, Duration retryAfter) {
  }

  /**
   * Sends the alarm to the recipient's devices still pending and commits the progress. The first attempt addresses
   * every device of the recipient; a device that accepted is never addressed again for this alarm. The TTL is the time
   * remaining to 24 hours after the alarm, and a later alarm is not pushed at all.
   */
  private PushStepResult pushStep(Integer id, String token, AlgoMessageAlert a) {
    Duration remaining = AlgoAlarmPushProgress.remaining(a.getAlertTime(), now());
    if (remaining.compareTo(Duration.ofSeconds(1)) < 0) {
      completePush(id, token, a.getPushProgress(), AlgoAlarmPushProgress.Outcome.EXPIRED);
      return new PushStepResult(false, null);
    }
    AlgoAlarmPushProgress progress = AlgoAlarmPushProgress.fromJson(a.getPushProgress());
    boolean unavailable = webPush.unavailableReason().isPresent();
    if (progress == null) {
      List<Integer> devices = pushSubscriptions.findIdsByIdUser(a.getRecipientUserId());
      if (devices.isEmpty() || unavailable) {
        completePush(id, token, null,
            devices.isEmpty() ? AlgoAlarmPushProgress.Outcome.NO_DEVICE : AlgoAlarmPushProgress.Outcome.DISABLED);
        return new PushStepResult(false, null);
      }
      progress = AlgoAlarmPushProgress.start(devices);
    } else if (unavailable) {
      completePush(id, token, progress.toJson(), progress.unavailableOutcome());
      return new PushStepResult(false, null);
    }
    String topic = "a" + id;
    WebPushMessage message = new WebPushMessage(a.getDeliveryPushTitle(), a.getDeliveryPushBody(), PUSH_SHORT_TITLE,
        a.getDeliveryPushShort(), null, WebPushMessage.Urgency.HIGH, topic, Duration.ofSeconds(remaining.toSeconds()));
    WebPushResult result = webPush.sendToUser(a.getRecipientUserId(), message, progress.pending());
    if (result.outcomes().isEmpty() && webPush.unavailableReason().isPresent()) {
      // Push became unavailable between the check and the send; nothing was addressed
      completePush(id, token, progress.toJson(), progress.unavailableOutcome());
      return new PushStepResult(false, null);
    }
    AlgoAlarmPushProgress next = progress.apply(result.outcomes());
    if (next.done()) {
      completePush(id, token, next.toJson(), next.completedOutcome());
      return new PushStepResult(false, null);
    }
    transaction.executeWithoutResult(_ -> {
      AlgoMessageAlert locked = locked(id, token);
      if (locked != null)
        locked.setPushProgress(next.toJson());
    });
    return new PushStepResult(true, result.retryAfter());
  }

  private void completePush(Integer id, String token, String progressJson, AlgoAlarmPushProgress.Outcome outcome) {
    transaction.executeWithoutResult(_ -> {
      AlgoMessageAlert locked = locked(id, token);
      if (locked != null) {
        locked.setPushProgress(progressJson);
        locked.setPushOutcome(outcome.name());
        locked.setPushCompletedAt(now());
      }
    });
  }

  /**
   * The channels an alarm notification of the given recipient takes: the recipient's forward setting for
   * {@link MessageGTComType#USER_ALGO_ALARM_TRIGGERED}, otherwise its default, and whether push applies. The delivery
   * and the preview of a new alert both use it, so there is one rule.
   *
   * @param channels the message target of internal and external mail
   * @param push     whether the notification is also pushed to the registered devices
   */
  public record Channels(MessageTargetType channels, boolean push) {
    /** The forward setting refuses NO_MAIL without push on save; an older row with it delivers nothing. */
    public boolean delivers() {
      return channels != MessageTargetType.NO_MAIL || push;
    }
  }

  Channels channelsFor(User owner) {
    var setting = settings.findByIdUserAndMessageComType(owner.getIdUser(),
        MessageGTComType.USER_ALGO_ALARM_TRIGGERED.getValue());
    MessageTargetType channels = setting.map(MailSettingForward::getMessageTargetType)
        .orElseGet(() -> MailSendForwardDefaultBase.mailSendForwardDefaultMap
            .get(MessageGTComType.USER_ALGO_ALARM_TRIGGERED).messageTargetDefaultType);
    boolean push = MailSendForwardDefaultBase.effectivePush(MessageGTComType.USER_ALGO_ALARM_TRIGGERED,
        setting.map(MailSettingForward::getPushNotification).orElse(null));
    return new Channels(channels, push);
  }

  /**
   * Where a notification of an alert of this tenant would go, with the same recipient resolution and channel rule as
   * the delivery. The delivery reads the settings again at each attempt, so the preview describes the present state;
   * whether a notification was delivered is the delivery status of that notification.
   *
   * @param recipientResolved false when the tenant has no unambiguous, authorized recipient
   * @param channels          the message target, null without recipient
   * @param push              whether push applies
   * @param pushDevices       the devices registered by the recipient
   * @param delivers          whether a notification would reach the recipient on any channel; push alone counts only
   *                          with at least one registered device
   */
  public record NotificationPreview(boolean recipientResolved, MessageTargetType channels, boolean push,
      int pushDevices, boolean delivers) {
  }

  public NotificationPreview previewNotification(Integer idTenant) {
    User owner;
    try {
      owner = recipient(idTenant);
    } catch (IllegalStateException e) {
      return new NotificationPreview(false, null, false, 0, false);
    }
    Channels channels = channelsFor(owner);
    int devices = pushSubscriptions.countByIdUser(owner.getIdUser());
    // Push alone reaches nobody without a registered device.
    boolean delivers = channels.channels() != MessageTargetType.NO_MAIL || (channels.push() && devices > 0);
    return new NotificationPreview(true, channels.channels(), channels.push(), devices, delivers);
  }

  /** Owner resolution never uses a tenant id as a user id and never selects a viewer arbitrarily. */
  User recipient(Integer tenantId) {
    var tenant = tenants.findById(tenantId).orElseThrow(() -> new IllegalStateException("Tenant no longer exists"));
    List<User> owners = users.findByIdTenantAndHomeTenantReadOnlyFalse(tenantId);
    if (owners.size() == 1 && owners.getFirst().isEnabled())
      return owners.getFirst();
    if (!owners.isEmpty())
      throw new IllegalStateException("Tenant has no unambiguous enabled owner");
    Integer creator = tenant.getCreateIdUser();
    if (creator != null && access.findByIdUserAndIdTenant(creator, tenantId)
        .filter(a -> a.getAccessLevel() == TenantAccessLevel.MANAGE).isPresent()) {
      return users.findById(creator).filter(User::isEnabled)
          .orElseThrow(() -> new IllegalStateException("Managing advisor is unavailable"));
    }
    throw new IllegalStateException("No authorized alert recipient");
  }

  private AlgoMessageAlert claim(Integer id, String token) {
    AlgoMessageAlert a = alarms.lockDelivery(id).orElse(null);
    if (a == null || !Set.of("PENDING", "RETRY", "SENDING").contains(a.getDeliveryStatus())
        || a.getDeliveryLeaseUntil() != null && a.getDeliveryLeaseUntil().isAfter(now())
        || a.getNextAttemptAt() != null && a.getNextAttemptAt().isAfter(now()))
      return null;
    a.setDeliveryLeaseToken(token);
    a.setDeliveryLeaseUntil(now().plusMinutes(5));
    a.setDeliveryStatus("SENDING");
    // Reserve durably even when recipient resolution or rendering will fail on the next transaction.
    return a;
  }

  private AlgoMessageAlert authorizedClaim(Integer id, String token) {
    AlgoMessageAlert a = locked(id, token);
    if (a == null)
      return null;
    if (!tenants.existsById(a.getIdTenant()) || !strategies.existsById(a.getIdAlgoStrategy())
        || !monitoring.permitsDelivery(a)) {
      a.setDeliveryStatus("CANCELLED");
      a.setNextAttemptAt(null);
      clearLease(a);
      return null;
    }
    User owner = recipient(a.getIdTenant());
    if (a.getRecipientUserId() != null && (!a.getRecipientUserId().equals(owner.getIdUser())
        || !Objects.equals(a.getRecipientEmail(), owner.getUsername()))) {
      a.setDeliveryStatus("REVIEW_REQUIRED");
      a.setDeliveryError("Recipient changed; review before retry");
      clearLease(a);
      return null;
    }
    if (a.getRecipientUserId() == null) {
      Channels channelRule = channelsFor(owner);
      MessageTargetType channels = channelRule.channels();
      boolean push = channelRule.push();
      if (!channelRule.delivers()) {
        // The forward setting refuses this combination on save; an older row is cancelled, not retried
        a.setDeliveryStatus("CANCELLED");
        a.setDeliveryError("No notification channel selected");
        a.setNextAttemptAt(null);
        clearLease(a);
        return null;
      }
      Locale locale = owner.getLocaleStr() == null ? Locale.ENGLISH : owner.createAndGetJavaLocale();
      String subject = messages.getMessage("algo.alarm.subject",
          new Object[] { a.getContextName() == null ? a.getIdAlgoStrategy() : a.getContextName() }, locale);
      String body = renderer.body(a.getAlarmType(),
          a.getSecurityName() == null ? String.valueOf(a.getIdSecurityCurrency()) : a.getSecurityName(),
          a.getAlarmDetails(), locale);
      a.setRecipientUserId(owner.getIdUser());
      a.setRecipientEmail(owner.getUsername());
      a.setDeliveryChannels(channels.name());
      a.setDeliverySubject(subject);
      a.setDeliveryBody(mail.renderExternalMessage(BaseConstants.SYSTEM_ID_USER, body, locale));
      a.setDeliveryPush(push);
      if (push)
        snapshotPushTexts(a, subject, locale);
    }
    return a;
  }

  /**
   * Captures the push texts with the delivery snapshot. The full text is the plain description of the signal without
   * the mail prefix, so the instrument name stays visible on a lock screen; the short text names only the strategy.
   */
  private void snapshotPushTexts(AlgoMessageAlert a, String subject, Locale locale) {
    String instrument = a.getSecurityName() == null ? String.valueOf(a.getIdSecurityCurrency()) : a.getSecurityName();
    a.setDeliveryPushTitle(WebPushPayload.cut(subject, WebPushPayload.TITLE_MAX));
    a.setDeliveryPushBody(WebPushPayload
        .cut(renderer.describe(a.getAlarmType(), instrument, a.getAlarmDetails(), locale), WebPushPayload.BODY_MAX));
    a.setDeliveryPushShort(WebPushPayload.cut(
        messages.getMessage("algo.alarm.push.short",
            new Object[] { a.getContextName() == null ? a.getIdAlgoStrategy() : a.getContextName() }, locale),
        WebPushPayload.TITLE_MAX));
  }

  private void completeInternal(Integer id, String token) {
    AlgoMessageAlert a = authorizedClaim(id, token);
    if (a == null || !needsInternal(a) || a.getInternalCompletedAt() != null)
      return;
    Integer messageId = mail.sendInternalMail(BaseConstants.SYSTEM_ID_USER, a.getRecipientUserId(),
        a.getDeliverySubject(), a.getDeliveryBody());
    MailEntity link = new MailEntity(MessageGTComType.USER_ALGO_ALARM_TRIGGERED, a.getIdAlgoStrategy(),
        a.getAlertDay());
    link.setIdMailSendRecv(messageId);
    mailEntities.save(link);
    a.setInternalCompletedAt(now());
  }

  /** Null channels mean "not yet resolved"; the internal step then resolves them. */
  private static boolean needsInternal(AlgoMessageAlert a) {
    return a.getDeliveryChannels() == null || MessageTargetType.INTERNAL_MAIL.name().equals(a.getDeliveryChannels())
        || MessageTargetType.INTERNAL_AND_EXTERNAL_MAIL.name().equals(a.getDeliveryChannels());
  }

  private static boolean needsExternal(AlgoMessageAlert a) {
    return MessageTargetType.EXTERNAL_MAIL.name().equals(a.getDeliveryChannels())
        || MessageTargetType.INTERNAL_AND_EXTERNAL_MAIL.name().equals(a.getDeliveryChannels());
  }

  /** An alarm resolved before the push channel existed has a null flag and is not pushed. */
  private static boolean needsPush(AlgoMessageAlert a) {
    return Boolean.TRUE.equals(a.getDeliveryPush());
  }

  private static boolean isPushOnly(AlgoMessageAlert a) {
    return MessageTargetType.NO_MAIL.name().equals(a.getDeliveryChannels()) && needsPush(a);
  }

  private AlgoMessageAlert locked(Integer id, String token) {
    return alarms.lockDelivery(id).filter(a -> token.equals(a.getDeliveryLeaseToken())
        && a.getDeliveryLeaseUntil() != null && a.getDeliveryLeaseUntil().isAfter(now())).orElse(null);
  }

  private static void clearLease(AlgoMessageAlert a) {
    a.setDeliveryLeaseToken(null);
    a.setDeliveryLeaseUntil(null);
  }

  static long retryMinutes(int attempts) {
    return attempts == 1 ? 5 : attempts == 2 ? 15 : attempts == 3 ? 60 : 360;
  }

  /**
   * Schedules the next attempt, or gives up after the eighth.
   *
   * @param retryAfter delay a push service asked for; moves the next attempt later, never earlier, null for none
   */
  private void failed(Integer id, String token, Exception e, Duration retryAfter) {
    AlgoMessageAlert a = locked(id, token);
    if (a == null)
      return;
    int attempts = a.getDeliveryAttempts() + 1;
    a.setDeliveryAttempts(attempts);
    a.setDeliveryStatus(attempts >= 8 ? "FAILED" : "RETRY");
    LocalDateTime next = now().plusMinutes(retryMinutes(attempts));
    if (retryAfter != null && now().plus(retryAfter).isAfter(next))
      next = now().plus(retryAfter);
    a.setNextAttemptAt(attempts >= 8 ? null : next);
    String error = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    a.setDeliveryError(error.substring(0, Math.min(error.length(), 1000)));
    clearLease(a);
  }

  private static void resetPushStep(AlgoMessageAlert a) {
    a.setPushProgress(null);
    a.setPushOutcome(null);
    a.setPushCompletedAt(null);
  }

  /** Explicit review queues one existing alarm, retaining completed channels and never duplicating an active job. */
  public void retry(Integer tenant, Integer id) {
    transaction.executeWithoutResult(_ -> {
      AlgoMessageAlert a = alarms.lockDelivery(id).filter(x -> tenant.equals(x.getIdTenant()))
          .orElseThrow(() -> new grafiosch.exceptions.ResourceNotFoundException(id));
      if (!Set.of("FAILED", "REVIEW_REQUIRED").contains(a.getDeliveryStatus()))
        return;
      if (!monitoring.permitsDelivery(a)) {
        a.setDeliveryStatus("CANCELLED");
        a.setNextAttemptAt(null);
        clearLease(a);
        return;
      }
      User owner = recipient(tenant);
      if (a.getRecipientUserId() != null && !a.getRecipientUserId().equals(owner.getIdUser())) {
        a.setRecipientUserId(null);
        a.setRecipientEmail(null);
        a.setDeliverySubject(null);
        a.setDeliveryBody(null);
        a.setDeliveryPush(null);
        a.setDeliveryPushTitle(null);
        a.setDeliveryPushBody(null);
        a.setDeliveryPushShort(null);
        resetPushStep(a);
      } else if (AlgoAlarmPushProgress.resetsOnRetry(a.getPushOutcome())) {
        // A device registered or push enabled afterwards receives the alarm
        resetPushStep(a);
      }
      if (a.getRecipientUserId() != null)
        a.setRecipientEmail(owner.getUsername());
      a.setDeliveryStatus("PENDING");
      a.setDeliveryAttempts(0);
      a.setNextAttemptAt(null);
      clearLease(a);
    });
  }
}
