package grafiosch.webpush;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Mapping of push service answers. Only {@code GONE} deletes a subscription; a transient failure, however often it
 * repeats, is an outage of the push service and never removes a device.
 */
class WebPushOutcomeTest {

  @ParameterizedTest
  @CsvSource({ "201,ACCEPTED", "202,ACCEPTED", "404,GONE", "410,GONE", "301,REJECTED", "400,REJECTED", "401,REJECTED",
      "403,REJECTED", "413,REJECTED", "418,REJECTED", "429,TRANSIENT", "500,TRANSIENT", "503,TRANSIENT",
      "0,TRANSIENT" })
  void mapsStatus(int status, WebPushOutcome expected) {
    assertThat(WebPushOutcome.ofStatus(status)).isEqualTo(expected);
  }

  @Test
  @DisplayName("Retry-After is read as seconds or as HTTP date")
  void readsRetryAfter() {
    Instant now = Instant.parse("2026-12-07T10:00:00Z");
    assertThat(HttpWebPushTransport.retryAfter("120", now)).isEqualTo(Duration.ofSeconds(120));
    assertThat(HttpWebPushTransport.retryAfter("Mon, 07 Dec 2026 10:05:00 GMT", now)).isEqualTo(Duration.ofMinutes(5));
    assertThat(HttpWebPushTransport.retryAfter("soon", now)).isNull();
    assertThat(HttpWebPushTransport.retryAfter(null, now)).isNull();
  }

  @Test
  @DisplayName("Only the reason field of a JSON error body is kept, cut to 100 characters")
  void readsReason() {
    assertThat(HttpWebPushTransport.reason("{\"reason\":\"BadDeviceToken\"}".getBytes(StandardCharsets.UTF_8)))
        .isEqualTo("BadDeviceToken");
    assertThat(
        HttpWebPushTransport.reason(("{\"reason\":\"" + "x".repeat(150) + "\"}").getBytes(StandardCharsets.UTF_8)))
            .hasSize(100);
    assertThat(HttpWebPushTransport.reason("plain text".getBytes(StandardCharsets.UTF_8))).isNull();
  }
}
