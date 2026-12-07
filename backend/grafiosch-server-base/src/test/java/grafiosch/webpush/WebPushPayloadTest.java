package grafiosch.webpush;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Length limits and format of the notification payload. */
class WebPushPayloadTest {
  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  @DisplayName("A body of emoji, quotes, line breaks and one long word stays within 3000 bytes and valid JSON")
  void payloadStaysWithinLimit() {
    String body = "📈\"Zürich\"\n".repeat(40) + "x".repeat(400);
    byte[] payload = WebPushPayload.build("Alarm 🚨 " + "Ä".repeat(200), body, "a42", null);
    assertThat(payload.length).isLessThanOrEqualTo(WebPushPayload.MAX_BYTES);
    JsonNode notification = JSON.readTree(new String(payload, StandardCharsets.UTF_8)).get("notification");
    String title = notification.get("title").stringValue();
    String text = notification.get("body").stringValue();
    assertThat(title.codePointCount(0, title.length())).isLessThanOrEqualTo(WebPushPayload.TITLE_MAX);
    assertThat(text.codePointCount(0, text.length())).isLessThanOrEqualTo(WebPushPayload.BODY_MAX);
    assertThat(text).endsWith("…");
    assertThat(notification.get("tag").stringValue()).isEqualTo("a42");
    assertThat(notification.get("data").get("onActionClick").get("default").get("url").stringValue())
        .isEqualTo("#/tabs/dashboard");
  }

  @Test
  @DisplayName("Without a topic the tag is omitted")
  void noTopicNoTag() {
    byte[] payload = WebPushPayload.build("Title", "Body", null, null);
    assertThat(JSON.readTree(new String(payload, StandardCharsets.UTF_8)).get("notification").has("tag")).isFalse();
  }

  @Test
  @DisplayName("A title is cut at the last space within the final 40 characters, otherwise hard")
  void titleCutRule() {
    String withSpace = "a".repeat(100) + " " + "b".repeat(30);
    assertThat(WebPushPayload.cut(withSpace, 120)).isEqualTo("a".repeat(100) + "…");
    String noSpace = "a".repeat(60) + " " + "b".repeat(80);
    String cut = WebPushPayload.cut(noSpace, 120);
    assertThat(cut).hasSize(120).endsWith("b…");
    assertThat(WebPushPayload.cut("short", 120)).isEqualTo("short");
  }

  @Test
  @DisplayName("A cut never splits a surrogate pair")
  void cutOnCodePoints() {
    String emoji = "😀".repeat(130);
    String cut = WebPushPayload.cut(emoji, 120);
    assertThat(cut.codePointCount(0, cut.length())).isEqualTo(120);
    assertThat(cut).isEqualTo("😀".repeat(119) + "…");
  }
}
