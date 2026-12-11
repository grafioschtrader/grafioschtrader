package grafioschtrader.mcp.help;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvFileSource;

import grafioschtrader.mcp.help.HelpSearchIndex.Hit;
import tools.jackson.databind.json.JsonMapper;

/**
 * The questions users ask must find their page of the manual. The index is an excerpt of the published one: the pages
 * the questions are about and those competing with them.
 *
 * <p>
 * With {@code -Dhelp.index.dir=<public directory of a manual build>} the same questions run against the complete index,
 * which is the check to make after a change of the search or a larger change of the manual.
 * </p>
 */
class HelpSearchIndexTest {

  private static final int HITS = 5;
  private static final Map<String, HelpSearchIndex> INDEXES = new HashMap<>();

  @ParameterizedTest(name = "{0}: {1}")
  @CsvFileSource(resources = "/testdata/help/help-questions.csv", delimiter = '|')
  @DisplayName("A question finds an expected page among the first five hits")
  void questionFindsItsPage(String language, String question, String expected) throws IOException {
    List<String> urls = index(language).search(question, HITS).stream().map(h -> h.page().url()).toList();
    List<String> parts = Arrays.stream(expected.toLowerCase(Locale.ROOT).split(",")).map(String::strip).toList();
    assertThat(urls).as("%s", urls)
        .anyMatch(url -> parts.stream().anyMatch(part -> url.toLowerCase(Locale.ROOT).contains(part)));
  }

  @Test
  @DisplayName("At most two sections of one page are found, best first, and nonsense finds nothing")
  void resultIsSpreadOverPages() throws IOException {
    List<Hit> hits = index("de").search("Abspaltung", 10);
    assertThat(hits).isSortedAccordingTo((a, b) -> Double.compare(b.score(), a.score()));
    Map<String, Integer> hitsByPage = new HashMap<>();
    hits.forEach(h -> hitsByPage.merge(h.page().url(), 1, Integer::sum));
    assertThat(hitsByPage.values()).allMatch(count -> count <= 2);
    assertThat(index("en").search("qqqxxyzzy", HITS)).isEmpty();
  }

  private static HelpSearchIndex index(String language) throws IOException {
    HelpSearchIndex index = INDEXES.get(language);
    if (index == null) {
      index = new HelpSearchIndex(language,
          JsonMapper.builder().build().readValue(read(language), HelpIndexDocument.class));
      INDEXES.put(language, index);
    }
    return index;
  }

  private static String read(String language) throws IOException {
    String dir = System.getProperty("help.index.dir");
    if (dir != null) {
      return Files.readString(Path.of(dir, language, "helpindex.json"));
    }
    try (var in = HelpSearchIndexTest.class.getResourceAsStream("/testdata/help/helpindex-" + language + ".json")) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
