package grafiosch.webpush;

import java.net.URI;
import java.time.Duration;
import java.util.Map;

/**
 * Sends one encrypted request to a push service. The production implementation is {@link HttpWebPushTransport}; tests
 * replace it with a recording implementation that answers the status a case sets.
 */
public interface WebPushTransport {

  /**
   * Answer of the push service.
   *
   * @param status     HTTP status, 0 for a timeout or an I/O error
   * @param retryAfter delay of a {@code Retry-After} header, null when absent or unreadable
   * @param reason     the {@code reason} field of a JSON error body, cut to 100 characters, null when absent
   */
  record Response(int status, Duration retryAfter, String reason) {
  }

  /**
   * Posts the body to the endpoint.
   *
   * @param endpoint the push service URL, already checked against the allow-list
   * @param headers  the request headers
   * @param body     the encrypted body
   * @return the answer; never throws for a network failure, which is status 0
   */
  Response send(URI endpoint, Map<String, String> headers, byte[] body);
}
