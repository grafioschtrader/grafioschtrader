package grafioschtrader.mcp.help;

import java.util.Locale;
import java.util.Optional;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.info.BuildProperties;
import org.springframework.stereotype.Service;

import grafiosch.types.Language;
import grafioschtrader.mcp.McpCaller;
import grafioschtrader.mcp.McpErrorCode;
import grafioschtrader.mcp.McpToolException;
import grafioschtrader.mcp.McpToolResults.HelpHit;
import grafioschtrader.mcp.McpToolResults.HelpPage;
import grafioschtrader.mcp.McpToolResults.HelpSearch;
import grafioschtrader.mcp.help.HelpIndexDocument.HelpIndexPage;
import grafioschtrader.mcp.help.HelpSearchIndex.Hit;

/**
 * The work behind the help tools of the MCP server: it checks the parameters and reads the documentation index. It
 * reads no data of the tenant, and it never fetches an address a client names.
 */
@Service
@ConditionalOnProperty(prefix = "gt.use", name = "mcp", havingValue = "true")
public class McpHelpToolService {

  private static final String MANUAL_URL = "https://grafioschtrader.github.io/gt-user-manual/";
  private static final String GERMAN = Language.GERMAN.getKey();
  private static final String ENGLISH = Language.ENGLISH.getKey();

  private static final int MIN_QUERY_LENGTH = 2;
  private static final int MAX_QUERY_LENGTH = 200;
  private static final int DEFAULT_HITS = 5;
  private static final int MAX_HITS = 10;
  private static final int MAX_HIT_TEXT_LENGTH = 2000;
  private static final int MAX_PAGE_TEXT_LENGTH = 20_000;
  private static final String URL_RULE = "the url of a hit of search_help";

  private final HelpIndexProvider helpIndexProvider;
  private final String gtVersion;

  public McpHelpToolService(HelpIndexProvider helpIndexProvider, Optional<BuildProperties> buildProperties) {
    this.helpIndexProvider = helpIndexProvider;
    this.gtVersion = buildProperties.map(BuildProperties::getVersion).orElse(null);
  }

  /**
   * Searches the documentation.
   *
   * @param caller   who calls; the language of the user applies when none is passed
   * @param query    the question or its keywords
   * @param language {@code de}, {@code en} or null
   * @param limit    the most hits, null for the default
   * @return the sections found, possibly none
   */
  public HelpSearch search(McpCaller caller, String query, String language, Integer limit) {
    String text = query == null ? "" : query.strip();
    if (text.length() < MIN_QUERY_LENGTH || text.length() > MAX_QUERY_LENGTH) {
      throw McpToolException.invalidArgument("query",
          "between " + MIN_QUERY_LENGTH + " and " + MAX_QUERY_LENGTH + " characters");
    }
    int maxHits = limit == null ? DEFAULT_HITS : limit;
    if (maxHits < 1 || maxHits > MAX_HITS) {
      throw McpToolException.invalidArgument("limit", "between 1 and " + MAX_HITS);
    }
    String searchLanguage = searchLanguage(caller, language);
    HelpSearchIndex index = index(searchLanguage);
    return new HelpSearch(text, searchLanguage, gtVersion, index.getGenerated(),
        index.search(text, maxHits).stream().map(McpHelpToolService::toHelpHit).toList());
  }

  /**
   * Reads a page of the documentation, or the next part of a long one.
   *
   * @param url    the address of a page the index holds
   * @param offset the first character, null for the start
   * @return the text from there on
   */
  public HelpPage read(String url, Integer offset) {
    if (url == null || url.isBlank()) {
      throw McpToolException.invalidArgument("url", URL_RULE);
    }
    String language = url.contains("/" + GERMAN + "/") ? GERMAN : ENGLISH;
    HelpIndexPage page = index(language).findPage(url)
        .orElseThrow(() -> McpToolException.invalidArgument("url", URL_RULE));
    String text = HelpSectionExtractor.pageText(page);
    int start = offset == null ? 0 : offset;
    if (start < 0 || start >= text.length()) {
      throw McpToolException.invalidArgument("offset", "between 0 and " + (text.length() - 1));
    }
    int end = endOfPart(text, start);
    return new HelpPage(page.title(), page.path(), page.url(), page.source(), language, page.date(), gtVersion,
        text.substring(start, end), end < text.length() ? end : null);
  }

  private static int endOfPart(String text, int start) {
    if (text.length() - start <= MAX_PAGE_TEXT_LENGTH) {
      return text.length();
    }
    int lineEnd = text.lastIndexOf('\n', start + MAX_PAGE_TEXT_LENGTH - 1);
    return lineEnd > start ? lineEnd + 1 : start + MAX_PAGE_TEXT_LENGTH;
  }

  private static String searchLanguage(McpCaller caller, String language) {
    if (language == null || language.isBlank()) {
      return caller.language() == Language.GERMAN ? GERMAN : ENGLISH;
    }
    String key = language.strip().toLowerCase(Locale.ROOT);
    if (!key.equals(GERMAN) && !key.equals(ENGLISH)) {
      throw McpToolException.invalidArgument("language", GERMAN + " or " + ENGLISH);
    }
    return key;
  }

  private HelpSearchIndex index(String language) {
    String manualUrl = MANUAL_URL + language + "/";
    return helpIndexProvider.get(language)
        .orElseThrow(() -> new McpToolException(McpErrorCode.HELP_UNAVAILABLE, "gt.mcp.help.unavailable", manualUrl)
            .with("url", manualUrl));
  }

  private static HelpHit toHelpHit(Hit hit) {
    HelpIndexPage page = hit.page();
    String anchor = hit.section().anchor();
    String text = hit.section().text();
    boolean truncated = text.length() > MAX_HIT_TEXT_LENGTH;
    return new HelpHit(page.title(), hit.section().heading(), page.path(),
        anchor.isEmpty() ? page.url() : page.url() + "#" + anchor, page.source(), page.date(),
        truncated ? text.substring(0, MAX_HIT_TEXT_LENGTH) : text, truncated);
  }
}
