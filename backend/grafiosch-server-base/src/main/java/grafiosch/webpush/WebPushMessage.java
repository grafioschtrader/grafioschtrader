package grafiosch.webpush;

import java.time.Duration;

/**
 * One notification for the devices of a user. A device whose subscription has {@code full_content} set receives the
 * full pair, every other device the short pair.
 *
 * @param title      full title
 * @param body       full text
 * @param shortTitle title for devices without full content
 * @param shortBody  text for devices without full content
 * @param url        relative target of a tap, null for the dashboard
 * @param urgency    {@code Urgency} header of the request
 * @param topic      {@code Topic} header and notification tag, at most 32 characters of the base64url alphabet; null
 *                   for none
 * @param ttl        how long the push service keeps an undelivered message
 */
public record WebPushMessage(String title, String body, String shortTitle, String shortBody, String url,
    Urgency urgency, String topic, Duration ttl) {

  /** Value of the {@code Urgency} header, RFC 8030. */
  public enum Urgency {
    HIGH("high"), NORMAL("normal");

    private final String headerValue;

    Urgency(String headerValue) {
      this.headerValue = headerValue;
    }

    public String headerValue() {
      return headerValue;
    }
  }

  public WebPushMessage {
    if (topic != null && !topic.matches("[A-Za-z0-9_-]{1,32}")) {
      throw new IllegalArgumentException("Topic must be 1 to 32 characters of the base64url alphabet");
    }
  }
}
