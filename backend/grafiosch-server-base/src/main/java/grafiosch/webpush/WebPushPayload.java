package grafiosch.webpush;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import tools.jackson.databind.json.JsonMapper;

/**
 * The plaintext of a push message, in the format the Angular service worker {@code ngsw-worker.js} displays without own
 * code: a {@code notification} object whose click opens a URL relative to the scope of the worker.
 *
 * <p>
 * A title is cut to 120 characters and a body to 300. A cut is made at the last space within the final 40 characters of
 * the limit, otherwise hard, and {@code …} is appended. Cuts work on code points. The serialised JSON is then measured
 * in UTF-8 bytes and the body shortened further until it fits into {@value #MAX_BYTES} bytes, which covers JSON
 * escaping and multi-byte characters.
 * </p>
 */
public final class WebPushPayload {
  public static final int TITLE_MAX = 120;
  public static final int BODY_MAX = 300;
  static final int MAX_BYTES = 3000;
  private static final int CUT_WINDOW = 40;
  private static final String ELLIPSIS = "…";
  static final String ICON = "assets/icons/icon-192.png";
  /** Target of a tap, relative to the scope of the service worker. */
  public static final String DEFAULT_URL = "#/tabs/dashboard";
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private WebPushPayload() {
  }

  /**
   * Serialises one notification.
   *
   * @param title title, cut to {@value #TITLE_MAX} characters
   * @param body  text, cut to {@value #BODY_MAX} characters and further until the payload fits
   * @param topic tag of the notification; omitted when null
   * @param url   relative target of a tap; {@link #DEFAULT_URL} when null
   * @return the UTF-8 bytes of the JSON payload
   */
  public static byte[] build(String title, String body, String topic, String url) {
    String cutTitle = cut(title == null ? "" : title, TITLE_MAX);
    String cutBody = cut(body == null ? "" : body, BODY_MAX);
    byte[] payload = serialize(cutTitle, cutBody, topic, url);
    while (payload.length > MAX_BYTES && !cutBody.isEmpty()) {
      String shorter = withoutEllipsis(cutBody);
      int end = shorter.offsetByCodePoints(shorter.length(),
          -Math.min(10, shorter.codePointCount(0, shorter.length())));
      cutBody = end == 0 ? "" : shorter.substring(0, end) + ELLIPSIS;
      payload = serialize(cutTitle, cutBody, topic, url);
    }
    return payload;
  }

  private static String withoutEllipsis(String text) {
    return text.endsWith(ELLIPSIS) ? text.substring(0, text.length() - ELLIPSIS.length()) : text;
  }

  private static byte[] serialize(String title, String body, String topic, String url) {
    Map<String, Object> notification = new LinkedHashMap<>();
    notification.put("title", title);
    notification.put("body", body);
    notification.put("icon", ICON);
    if (topic != null) {
      notification.put("tag", topic);
    }
    notification.put("data", Map.of("onActionClick",
        Map.of("default", Map.of("operation", "navigateLastFocusedOrOpen", "url", url == null ? DEFAULT_URL : url))));
    return JSON.writeValueAsString(Map.of("notification", notification)).getBytes(StandardCharsets.UTF_8);
  }

  /**
   * Cuts a text to at most {@code max} code points including the appended ellipsis. The cut is made at the last space
   * within the final {@value #CUT_WINDOW} code points of the limit; without one it cuts hard.
   *
   * @param text the text
   * @param max  the limit in code points
   * @return the text itself when it fits, otherwise the cut text ending with {@code …}
   */
  public static String cut(String text, int max) {
    int length = text.codePointCount(0, text.length());
    if (length <= max) {
      return text;
    }
    int keep = max - 1;
    String head = text.substring(0, text.offsetByCodePoints(0, keep));
    int windowStart = head.offsetByCodePoints(0, Math.max(0, keep - CUT_WINDOW));
    int space = head.lastIndexOf(' ');
    if (space >= windowStart && space > 0) {
      head = head.substring(0, space);
    }
    return head.stripTrailing() + ELLIPSIS;
  }
}
