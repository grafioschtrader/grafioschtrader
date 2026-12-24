package grafioschtrader.research;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import grafioschtrader.udffill.ai.ValueSuggestService;

/**
 * A public source as numbered lines. A model refers to the lines, and the server copies their text.
 *
 * @param id          identifies the source in the prompt and in the answer of the model
 * @param url         address after redirects
 * @param title       title of the page or document
 * @param retrievedAt when it was read, UTC
 * @param lines       its text, the first line has the number 1
 */
public record SourceDocument(String id, String url, String title, LocalDateTime retrievedAt, List<SourceLine> lines) {

  /** Largest number of consecutive lines a reference may span. */
  static final int MAX_REFERENCED_LINES = 5;

  /** Characters of one source a model receives. */
  static final int TEXT_LIMIT = ValueSuggestService.PAGE_TEXT_LIMIT;

  /** Lines passed on from the start of a source that is too long. */
  private static final int LEADING_LINES = 20;
  /** Lines passed on before and after a line that names the security. */
  private static final int SURROUNDING_LINES = 12;
  /** Characters of one line a model receives. */
  private static final int LINE_LIMIT = 3000;

  /**
   * A line of a source.
   *
   * @param text the text, of a table row its cells separated by a bar
   * @param page page of a PDF document, null for a web page
   */
  public record SourceLine(String text, Integer page) {
  }

  /**
   * The text of referenced lines.
   *
   * @param range first and last line number, one number for a single line
   * @return the lines, empty when the reference is invalid
   */
  public Optional<String> text(List<Integer> range) {
    if (range == null || range.isEmpty() || range.size() > 2 || range.stream().anyMatch(Objects::isNull)) {
      return Optional.empty();
    }
    int first = range.getFirst();
    int last = range.getLast();
    if (first < 1 || last < first || last > lines.size() || last - first >= MAX_REFERENCED_LINES) {
      return Optional.empty();
    }
    return Optional.of(lines.subList(first - 1, last).stream().map(SourceLine::text).collect(Collectors.joining("\n")));
  }

  /** @return the whole text, one line of the source per line */
  public String fullText() {
    return lines.stream().map(SourceLine::text).collect(Collectors.joining("\n"));
  }

  /**
   * The numbered lines for the model. Of a long source these are its first lines and those around every occurrence of a
   * term, until {@link #TEXT_LIMIT} is reached; the numbers stay those of the whole source.
   *
   * @param terms identifiers and names of the security
   * @return the text for the prompt
   */
  String numberedLines(Collection<String> terms) {
    TreeSet<Integer> selected = new TreeSet<>();
    int size = 0;
    for (int number : order(terms)) {
      int length = numbered(number).length();
      if (!selected.contains(number) && size + length <= TEXT_LIMIT) {
        selected.add(number);
        size += length;
      }
    }
    return selected.stream().map(this::numbered).collect(Collectors.joining());
  }

  /** The line numbers in the order of their importance. */
  private List<Integer> order(Collection<String> terms) {
    List<Integer> all = IntStream.rangeClosed(1, lines.size()).boxed().toList();
    if (all.stream().mapToInt(number -> numbered(number).length()).sum() <= TEXT_LIMIT) {
      return all;
    }
    List<String> wanted = terms.stream().filter(term -> term != null && !term.isBlank())
        .map(term -> term.toLowerCase(Locale.ROOT)).toList();
    List<Integer> naming = all.stream().filter(number -> {
      String line = lines.get(number - 1).text().toLowerCase(Locale.ROOT);
      return wanted.stream().anyMatch(line::contains);
    }).toList();
    var ordered = new LinkedHashSet<>(all.subList(0, Math.min(LEADING_LINES, all.size())));
    ordered.addAll(naming);
    for (int distance = 1; distance <= SURROUNDING_LINES; distance++) {
      for (int number : naming) {
        if (number > distance) {
          ordered.add(number - distance);
        }
        if (number + distance <= lines.size()) {
          ordered.add(number + distance);
        }
      }
    }
    return List.copyOf(ordered);
  }

  private String numbered(int number) {
    String text = lines.get(number - 1).text();
    return number + "| " + (text.length() > LINE_LIMIT ? text.substring(0, LINE_LIMIT) + " ..." : text) + "\n";
  }
}
