package grafioschtrader.mcp.help;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;

import grafioschtrader.mcp.help.HelpIndexDocument.HelpIndexPage;

/**
 * Splits a page of the documentation into sections at its headings of level 2 and 3 and turns the HTML of the manual
 * into plain text. Markdown of the wiki is kept as it is, because a language model reads it directly.
 */
public final class HelpSectionExtractor {

  private static final Pattern MARKDOWN_HEADING = Pattern.compile("^(#{2,3}) +(.*?)[ #]*$");
  private static final Pattern MARKDOWN_LINK = Pattern.compile("!?\\[([^\\]]*)\\]\\([^)]*\\)");
  private static final String LIST_ITEM = "- ";

  /**
   * A part of a page.
   *
   * @param level   2 or 3, 0 for the text before the first heading
   * @param anchor  the anchor of the heading, empty for level 0
   * @param heading the text of the heading, null for level 0
   * @param text    the text below the heading, without it
   */
  public record HelpSection(int level, String anchor, String heading, String text) {
  }

  private HelpSectionExtractor() {
  }

  /**
   * Splits a page.
   *
   * @param page the page
   * @return its sections in their order, also those with an empty text
   */
  public static List<HelpSection> sections(HelpIndexPage page) {
    if (page.markdown() != null) {
      return markdownSections(page.markdown());
    }
    Element body = Jsoup.parseBodyFragment(page.html() == null ? "" : page.html(), page.url()).body();
    body.select("button, svg, script, style, iframe").remove();
    HtmlReader reader = new HtmlReader();
    reader.readChildren(body);
    return reader.finish();
  }

  /**
   * The whole page as one text. The headings of the sections keep their level.
   *
   * @param page the page
   * @return the text
   */
  public static String pageText(HelpIndexPage page) {
    if (page.markdown() != null) {
      return page.markdown().strip();
    }
    return sections(page).stream()
        .map(s -> s.heading() == null ? s.text() : "#".repeat(s.level()) + " " + s.heading() + "\n" + s.text())
        .map(String::strip).filter(s -> !s.isEmpty()).collect(Collectors.joining("\n\n"));
  }

  private static List<HelpSection> markdownSections(String markdown) {
    List<HelpSection> sections = new ArrayList<>();
    StringBuilder text = new StringBuilder();
    int level = 0;
    String heading = null;
    boolean code = false;
    for (String line : markdown.lines().toList()) {
      String stripped = line.strip();
      if (stripped.startsWith("```") || stripped.startsWith("~~~")) {
        code = !code;
      }
      Matcher matcher = MARKDOWN_HEADING.matcher(line);
      if (!code && matcher.matches()) {
        sections.add(new HelpSection(level, githubAnchor(heading), heading, text.toString().strip()));
        text.setLength(0);
        level = matcher.group(1).length();
        heading = plainHeading(matcher.group(2));
      } else {
        text.append(line).append('\n');
      }
    }
    sections.add(new HelpSection(level, githubAnchor(heading), heading, text.toString().strip()));
    return sections;
  }

  private static String plainHeading(String markdown) {
    return MARKDOWN_LINK.matcher(markdown).replaceAll("$1").replaceAll("[`*]", "").strip();
  }

  /** The anchor GitHub gives a heading: lower case, punctuation removed, blanks as hyphens. */
  private static String githubAnchor(String heading) {
    return heading == null ? ""
        : heading.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}_ -]", "").replace(' ', '-');
  }

  /**
   * Walks through the HTML of one page. A heading may sit inside another element, so the sections are cut while walking
   * rather than at the top level only.
   */
  private static final class HtmlReader {
    private final List<HelpSection> sections = new ArrayList<>();
    private final StringBuilder text = new StringBuilder();
    private final StringBuilder line = new StringBuilder();
    private int level;
    private String anchor = "";
    private String heading;

    void readChildren(Element element) {
      element.childNodes().forEach(this::read);
    }

    List<HelpSection> finish() {
      closeSection();
      return sections;
    }

    private void read(Node node) {
      if (node instanceof TextNode textNode) {
        append(textNode.text());
      } else if (node instanceof Element element) {
        readElement(element);
      }
    }

    private void readElement(Element element) {
      switch (element.normalName()) {
      case "h2", "h3" -> {
        closeSection();
        level = element.normalName().charAt(1) - '0';
        anchor = element.id();
        heading = element.text();
      }
      case "h1", "h4", "h5", "h6" -> addLine(element.text());
      case "br" -> newLine();
      case "li" -> {
        newLine();
        line.append(LIST_ITEM);
        readChildren(element);
        newLine();
      }
      case "tr" -> addLine(element.children().stream().map(Element::text).collect(Collectors.joining(" | ")));
      case "pre" -> {
        newLine();
        element.wholeText().strip().lines().forEach(l -> text.append(l.stripTrailing()).append('\n'));
      }
      default -> {
        if (element.isBlock()) {
          newLine();
          readChildren(element);
          newLine();
        } else {
          readChildren(element);
        }
      }
      }
    }

    /** Blanks at the start of a line or after a blank come from the indentation of the HTML. */
    private void append(String content) {
      boolean afterBlank = line.isEmpty() || line.charAt(line.length() - 1) == ' ';
      line.append(afterBlank ? content.stripLeading() : content);
    }

    private void addLine(String content) {
      newLine();
      line.append(content);
      newLine();
    }

    /** Ends the line. The bare bullet of a list item whose text sits in a paragraph stays open. */
    private void newLine() {
      if (!line.isEmpty() && !LIST_ITEM.contentEquals(line)) {
        text.append(line.toString().stripTrailing()).append('\n');
        line.setLength(0);
      }
    }

    private void closeSection() {
      newLine();
      line.setLength(0);
      sections.add(new HelpSection(level, anchor, heading, text.toString().strip()));
      text.setLength(0);
    }
  }
}
