package grafiosch.webpush;

import java.time.Duration;
import java.util.List;
import java.util.Locale;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.MessageSource;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import grafiosch.dto.MailSendForwardDefaultBase;
import grafiosch.repository.WebPushSubscriptionJpaRepository;
import grafiosch.types.IMessageComType;
import grafiosch.webpush.WebPushMessage.Urgency;

/**
 * Pushes a message of the internal messaging system to the devices of its recipient, outside the request that created
 * the message. A failure is logged and never fails the message itself: the internal message and the e-mail remain the
 * record, and a push is not retried.
 *
 * <p>
 * Message texts can be private, so a device without {@code full_content} receives only the application name and the
 * generic {@code g.push.new.message} text. Alarms do not come through here: their push is a durable step of the alarm
 * delivery, with per-device progress and retries.
 * </p>
 */
@Component
public class WebPushAsyncSender {
  private static final Logger log = LoggerFactory.getLogger(WebPushAsyncSender.class);

  static final Duration TTL = Duration.ofHours(24);

  private final WebPushService webPush;
  private final WebPushSubscriptionJpaRepository subscriptions;
  private final MessageSource messages;
  /** Title of the short pair, the name of the application; empty when the application declares none. */
  private final String shortTitle;

  /**
   * @param shortTitle title of the short pair: {@code g.push.short.title}, otherwise the {@code info.name} the
   *                   application declares; with neither, the short text serves as title as well
   */
  public WebPushAsyncSender(WebPushService webPush, WebPushSubscriptionJpaRepository subscriptions,
      MessageSource messages, @Value("${g.push.short.title:${info.name:}}") String shortTitle) {
    this.webPush = webPush;
    this.subscriptions = subscriptions;
    this.messages = messages;
    this.shortTitle = shortTitle;
  }

  /**
   * Pushes one message to every device of a user.
   *
   * @param idUser    the recipient, after any redirection of the forward setting
   * @param subject   subject of the message, already in the recipient's language
   * @param text      body of the message; HTML tags are removed
   * @param localeStr language of the recipient, for the short text
   */
  @Async
  public void send(Integer idUser, String subject, String text, String localeStr) {
    try {
      webPush.sendToUser(idUser, message(subject, text, Locale.forLanguageTag(localeStr)), null);
    } catch (RuntimeException e) {
      log.warn("Push of a message to user {} failed: {}", idUser, e.toString());
    }
  }

  /**
   * Pushes a message sent to every user, such as an administrator announcement, to each user whose effective push flag
   * for the type is true and who has a device. Users without a device cost no request.
   *
   * @param messageComType the message type whose push flags apply
   * @param subject        subject of the announcement
   * @param text           body of the announcement; HTML tags are removed
   */
  @Async
  public void sendToEveryUser(IMessageComType messageComType, String subject, String text) {
    if (webPush.unavailableReason().isPresent()) {
      return;
    }
    boolean pushDefault = MailSendForwardDefaultBase.effectivePush(messageComType, null);
    List<Object[]> recipients = subscriptions.findPushRecipientsForMessageType(messageComType.getValue(),
        pushDefault ? 1 : 0);
    for (Object[] recipient : recipients) {
      Integer idUser = ((Number) recipient[0]).intValue();
      try {
        webPush.sendToUser(idUser, message(subject, text, Locale.forLanguageTag((String) recipient[1])), null);
      } catch (RuntimeException e) {
        log.warn("Push of an announcement to user {} failed: {}", idUser, e.toString());
      }
    }
  }

  private WebPushMessage message(String subject, String text, Locale locale) {
    String shortBody = messages.getMessage("g.push.new.message", null, locale);
    return new WebPushMessage(stripTags(subject), stripTags(text), shortTitle.isBlank() ? shortBody : shortTitle,
        shortBody, null, Urgency.NORMAL, null, TTL);
  }

  /**
   * Turns a message text that may contain HTML into plain text for a notification: line breaks and paragraph ends
   * become line breaks, every other tag is removed, the common entities are decoded and runs of blanks are collapsed.
   *
   * @param text the text, may be null
   * @return the plain text, empty for null
   */
  static String stripTags(String text) {
    if (text == null) {
      return "";
    }
    String plain = text.replaceAll("(?i)<br\\s*/?>|</p\\s*>|</div\\s*>|</li\\s*>", "\n").replaceAll("<[^>]*>", "")
        .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&amp;", "&");
    return plain.replaceAll("[ \\t]+", " ").replaceAll(" *\\n *", "\n").replaceAll("\\n{3,}", "\n\n").strip();
  }
}
