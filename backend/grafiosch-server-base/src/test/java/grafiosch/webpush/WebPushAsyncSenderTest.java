package grafiosch.webpush;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** A message text becomes the plain text of a notification. */
class WebPushAsyncSenderTest {

  @Test
  @DisplayName("Tags are removed, line breaks kept, entities decoded and blanks collapsed")
  void stripsHtml() {
    String html = "<p>Release <b>0.41</b> &amp; maintenance</p><p>Logout at&nbsp;22:00<br/>Thanks</p>";
    assertThat(WebPushAsyncSender.stripTags(html)).isEqualTo("Release 0.41 & maintenance\nLogout at 22:00\nThanks");
  }

  @Test
  @DisplayName("Plain text stays as it is, null becomes empty")
  void plainText() {
    assertThat(WebPushAsyncSender.stripTags("Price 5 < 7, ok")).isEqualTo("Price 5 < 7, ok");
    assertThat(WebPushAsyncSender.stripTags(null)).isEmpty();
  }
}
