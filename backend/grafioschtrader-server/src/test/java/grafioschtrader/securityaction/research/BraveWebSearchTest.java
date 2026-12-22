package grafioschtrader.securityaction.research;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.securityaction.research.SecurityActionWebSearch.Hit;
import tools.jackson.databind.json.JsonMapper;

/** Reads an answer in the documented format of the search service. The answer is not a recording of a real request. */
class BraveWebSearchTest {

  private final BraveWebSearch search = new BraveWebSearch(null, JsonMapper.builder().build());

  @Test
  @DisplayName("Entries with an address become hits, a missing short text stays empty")
  void readsResults() throws IOException {
    try (InputStream answer = getClass().getResourceAsStream("/securityaction/brave-answer.json")) {
      assertThat(search.parse(new String(answer.readAllBytes(), StandardCharsets.UTF_8))).containsExactly(
          new Hit("https://www.proshares.com/press-releases/proshares-announces-etf-share-splits",
              "ProShares Announces ETF Share Splits",
              "The reverse split will be effective prior to market open on November 7, 2024."),
          new Hit("https://example.com/notice.pdf", "Notice", ""));
    }
  }

  @Test
  @DisplayName("An answer without web results is empty, an unreadable one is an error")
  void withoutResults() throws IOException {
    assertThat(search.parse("{\"type\":\"search\"}")).isEmpty();
    assertThatThrownBy(() -> search.parse("<html>")).isInstanceOf(IOException.class);
  }
}
