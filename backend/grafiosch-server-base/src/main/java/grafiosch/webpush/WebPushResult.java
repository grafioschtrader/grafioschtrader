package grafiosch.webpush;

import java.time.Duration;
import java.util.Map;

/**
 * Result of sending one message to the devices of a user.
 *
 * @param outcomes   outcome per subscription id that was addressed; empty when push is unavailable or nothing was sent
 * @param retryAfter the longest {@code Retry-After} a push service asked for, null when none did
 */
public record WebPushResult(Map<Integer, WebPushOutcome> outcomes, Duration retryAfter) {
  public static final WebPushResult EMPTY = new WebPushResult(Map.of(), null);
}
