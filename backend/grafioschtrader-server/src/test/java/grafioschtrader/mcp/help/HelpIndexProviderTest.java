package grafioschtrader.mcp.help;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.core.io.DefaultResourceLoader;

import grafioschtrader.udffill.http.FakeHttpTransport;
import grafioschtrader.udffill.http.FakeHttpTransport.Answer;
import grafioschtrader.udffill.http.UDFFillHttp;

/** When the documentation index is loaded, and what happens when it cannot be. */
class HelpIndexProviderTest {

  private static final String URL = "https://public.example/{language}/helpindex.json";
  private static final String INDEX = """
      {"schemaVersion": 1, "language": "de", "generated": "2026-12-11T05:44:00Z", "later": true, "pages": [
        {"source": "manual", "url": "https://public.example/de/alarm/", "title": "Alarm", "path": [],
         "html": "<p>Ein Alarm meldet eine Kursgrenze.</p>"}]}""";

  @Test
  @DisplayName("Each language is loaded once, at the first call that needs it")
  void loadsOncePerLanguage() {
    FakeHttpTransport transport = new FakeHttpTransport(_ -> Answer.json(INDEX));
    HelpIndexProvider provider = provider(transport);
    assertThat(transport.getRequests()).isEmpty();
    assertThat(provider.get("de").orElseThrow().search("Kursalarm", 5)).hasSize(1);
    assertThat(provider.get("de")).isPresent();
    assertThat(provider.get("en")).isPresent();
    assertThat(transport.getRequests()).extracting(r -> r.uri().getPath()).containsExactly("/de/helpindex.json",
        "/en/helpindex.json");
  }

  @ParameterizedTest
  @ValueSource(strings = { "no json", "{\"schemaVersion\": 2, \"pages\": []}",
      "{\"schemaVersion\": 1, \"pages\": []}" })
  @DisplayName("An unusable index gives no help and is not requested again at once")
  void unusableIndexIsNotRepeated(String body) {
    assertFailsOnce(new FakeHttpTransport(_ -> Answer.json(body)));
  }

  @Test
  @DisplayName("A missing index and a failing connection give no help and are not requested again at once")
  void failureIsNotRepeated() {
    assertFailsOnce(new FakeHttpTransport(_ -> Answer.status(404)));
    assertFailsOnce(new FakeHttpTransport(_ -> null));
  }

  private static void assertFailsOnce(FakeHttpTransport transport) {
    HelpIndexProvider provider = provider(transport);
    assertThat(provider.get("de")).isEmpty();
    assertThat(provider.get("de")).isEmpty();
    assertThat(transport.getRequests()).hasSize(1);
  }

  private static HelpIndexProvider provider(FakeHttpTransport transport) {
    return new HelpIndexProvider(
        new UDFFillHttp(_ -> new InetAddress[] { InetAddress.ofLiteral("93.184.215.14") }, transport, "test"),
        new DefaultResourceLoader(), URL);
  }
}
