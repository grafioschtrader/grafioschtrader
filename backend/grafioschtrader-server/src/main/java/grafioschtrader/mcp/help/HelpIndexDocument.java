package grafioschtrader.mcp.help;

import java.util.List;

/**
 * The index file of one language as the build of the gt-user-manual publishes it. Its format is a contract between the
 * manual and every installed version: fields may be added, anything else raises {@link #SCHEMA_VERSION}.
 *
 * @param schemaVersion the version of the format
 * @param language      the language of the pages, {@code de} or {@code en}
 * @param generated     when the manual was built, ISO 8601 in UTC
 * @param pages         the pages with a text of their own
 */
public record HelpIndexDocument(int schemaVersion, String language, String generated, List<HelpIndexPage> pages) {

  /** The only format this version reads. */
  public static final int SCHEMA_VERSION = 1;

  /**
   * One page. A page of the manual carries {@code html}, a page of the wiki {@code markdown}.
   *
   * @param source   {@code manual} or {@code wiki}
   * @param url      the public address
   * @param title    the title of the page
   * @param path     the titles of the pages above it, from the top, without the start page
   * @param date     the date of the last change, null for the wiki
   * @param html     the rendered content, null for the wiki
   * @param markdown the source of a wiki page, null for the manual
   */
  public record HelpIndexPage(String source, String url, String title, List<String> path, String date, String html,
      String markdown) {

    public HelpIndexPage {
      path = path == null ? List.of() : List.copyOf(path);
    }
  }
}
