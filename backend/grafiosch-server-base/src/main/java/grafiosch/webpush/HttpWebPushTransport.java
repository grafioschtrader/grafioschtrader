package grafiosch.webpush;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Map;

import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The production transport: one shared {@link HttpClient} with a connect timeout of 5 s, a request timeout of 10 s and
 * no redirects. The protocol is left at the default, so HTTP/2 is negotiated where offered; Apple's push service
 * requires HTTP/2, so the client is never forced to HTTP/1.1. The response body is read only to extract a short
 * {@code reason}, it is never logged as a whole.
 */
@Component
public class HttpWebPushTransport implements WebPushTransport {
  private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(10);
  private static final int REASON_MAX = 100;
  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
      .followRedirects(HttpClient.Redirect.NEVER).build();

  @Override
  public Response send(URI endpoint, Map<String, String> headers, byte[] body) {
    HttpRequest.Builder request = HttpRequest.newBuilder(endpoint).timeout(REQUEST_TIMEOUT)
        .POST(HttpRequest.BodyPublishers.ofByteArray(body));
    headers.forEach(request::header);
    try {
      HttpResponse<byte[]> response = client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
      return new Response(response.statusCode(),
          retryAfter(response.headers().firstValue("Retry-After").orElse(null), Instant.now()),
          reason(response.body()));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return new Response(0, null, null);
    } catch (Exception _) {
      return new Response(0, null, null);
    }
  }

  /** A {@code Retry-After} header as delay: seconds or an HTTP date; null when absent or unreadable. */
  static Duration retryAfter(String value, Instant now) {
    if (value == null || value.isBlank()) {
      return null;
    }
    String trimmed = value.trim();
    try {
      return trimmed.matches("\\d{1,9}") ? Duration.ofSeconds(Long.parseLong(trimmed))
          : maxZero(Duration.between(now, ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME)));
    } catch (RuntimeException _) {
      return null;
    }
  }

  private static Duration maxZero(Duration duration) {
    return duration.isNegative() ? Duration.ZERO : duration;
  }

  /** The {@code reason} field of a JSON error body of Apple or FCM, cut to 100 characters. */
  static String reason(byte[] body) {
    if (body == null || body.length == 0 || body[0] != '{') {
      return null;
    }
    try {
      JsonNode node = JSON.readTree(new String(body, StandardCharsets.UTF_8)).get("reason");
      if (node == null || !node.isString()) {
        return null;
      }
      String reason = node.stringValue();
      return reason.length() > REASON_MAX ? reason.substring(0, REASON_MAX) : reason;
    } catch (RuntimeException _) {
      return null;
    }
  }
}
