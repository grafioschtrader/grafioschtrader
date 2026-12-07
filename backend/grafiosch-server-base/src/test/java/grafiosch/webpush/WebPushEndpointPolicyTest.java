package grafiosch.webpush;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The allow-list of push service hosts with its default entries, which keeps the server from posting internally. */
class WebPushEndpointPolicyTest {
  private final WebPushEndpointPolicy policy = new WebPushEndpointPolicy(WebPushEndpointPolicy.DEFAULT_ALLOWED_HOSTS);

  @ParameterizedTest
  @ValueSource(strings = { "https://web.push.apple.com/QGuQyavXutnMH6", "https://fcm.googleapis.com/fcm/send/abc:def",
      "https://updates.push.services.mozilla.com/wpush/v2/gAAAA", "https://wns2-par02p.notify.windows.com/w/?token=x",
      "https://WEB.PUSH.APPLE.COM./QGuQ", "https://web.push.apple.com:443/QGuQ" })
  void accepts(String endpoint) {
    assertThat(policy.isAllowed(endpoint)).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = { "http://web.push.apple.com/QGuQ", "https://10.0.0.1/push", "https://[::1]/push",
      "https://user:pw@web.push.apple.com/QGuQ", "https://web.push.apple.com:8443/QGuQ",
      "https://web.push.apple.com.evil.example/QGuQ", "https://x.fcm.googleapis.com/fcm/send/abc",
      "https://push.apple.com/QGuQ", "not a url", "" })
  void refuses(String endpoint) {
    assertThat(policy.isAllowed(endpoint)).isFalse();
  }
}
