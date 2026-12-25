package grafioschtrader.securityaction.research;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import grafioschtrader.dto.SecurityActionEvidence;
import grafioschtrader.research.QuotationMatcher;
import grafioschtrader.research.SecurityIdentifiers;
import grafioschtrader.research.SourceDocument;

/**
 * A notice of Nasdaq about a reverse split that brings a new CUSIP. All of these notices use the same sentences, so
 * that they are read without a language model. They state the ticker, the ratio, the date and the new CUSIP, but never
 * the old one, see {@link NasdaqNoticeChain}.
 *
 * @param id        number of the notice, e.g. {@code ECA2026-786}
 * @param source    the page
 * @param ticker    ticker symbol of the security
 * @param cusip     the new CUSIP
 * @param date      first trading day with the new units
 * @param oldUnits  units before the split
 * @param newUnits  units the old ones become
 * @param cusipText the sentence that states the new CUSIP
 * @param dateText  the sentence that states the date
 * @param termsText the sentence that states ticker and ratio
 */
record NasdaqNotice(String id, Source source, String ticker, String cusip, LocalDate date, int oldUnits, int newUnits,
    String cusipText, String dateText, String termsText) {

  /** The website, which restricts a web search to these notices. */
  static final String WEBSITE = "nasdaqtrader.com";

  private static final String ADDRESS = "https://www.nasdaqtrader.com/TraderNews.aspx?id=";
  private static final Pattern URL = Pattern
      .compile("(?i)https?://(?:[a-z]+\\.)?nasdaqtrader\\.com/TraderNews\\.aspx\\?id=(ECA\\d{4}-\\d{1,5})");

  /** The ratio stands in digits in parentheses behind the words, except for one with decimals. */
  private static final Pattern RATIO = Pattern.compile("\\(([A-Z][A-Z.]{0,9})\\) will effect an? one-for-"
      + "(?:(\\d+(?:\\.\\d+)?)(?![\\w.])|[^()]{1,80}\\(1-(\\d+(?:\\.\\d+)?)\\))");
  /** An earlier change that the notice mentions as well is "effective on" a day, but does not "become" it. */
  private static final Pattern DATE = Pattern
      .compile("become effective on (?:[A-Z][a-z]+, )?([A-Z][a-z]+ \\d{1,2}, \\d{4})");
  private static final Pattern CUSIP = Pattern.compile("CUSIP number will change to ([0-9A-Z]{9})(?![0-9A-Z])");
  private static final DateTimeFormatter LONG_DATE = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH);

  /** Lines from the one with the ratio on that may hold the other statements. */
  private static final int LINES = 5;

  /** Where the notice was read. */
  record Source(String url, String title, LocalDateTime retrievedAt) {
  }

  private record Units(int oldUnits, int newUnits) {
  }

  /**
   * The number of the notice an address leads to. The same notice is found under several host names.
   *
   * @param url any address
   * @return the number, empty for every other page
   */
  static Optional<String> idOf(String url) {
    Matcher matcher = URL.matcher(url);
    return matcher.matches() ? Optional.of(matcher.group(1).toUpperCase(Locale.ROOT)) : Optional.empty();
  }

  static String address(String id) {
    return ADDRESS + id;
  }

  /**
   * Reads a notice.
   *
   * @param id       its number
   * @param document its page
   * @return the notice, empty when the page is about something else or one of the statements is missing
   */
  static Optional<NasdaqNotice> parse(String id, SourceDocument document) {
    List<SourceDocument.SourceLine> lines = document.lines();
    for (int first = 0; first < lines.size(); first++) {
      if (RATIO.matcher(lines.get(first).text()).find()) {
        return parse(id, document, lines.subList(first, Math.min(first + LINES, lines.size())).stream()
            .map(SourceDocument.SourceLine::text).collect(Collectors.joining(" ")));
      }
    }
    return Optional.empty();
  }

  private static Optional<NasdaqNotice> parse(String id, SourceDocument document, String text) {
    Matcher ratio = RATIO.matcher(text);
    Matcher date = DATE.matcher(text);
    Matcher cusip = CUSIP.matcher(text);
    if (!ratio.find() || !date.find(ratio.end()) || !cusip.find(ratio.end())) {
      return Optional.empty();
    }
    Optional<Units> units = units(ratio.group(2) == null ? ratio.group(3) : ratio.group(2));
    Optional<LocalDate> effective = dateOf(date.group(1));
    if (units.isEmpty() || effective.isEmpty() || !SecurityIdentifiers.isCusip(cusip.group(1))) {
      return Optional.empty();
    }
    return Optional.of(new NasdaqNotice(id, new Source(document.url(), document.title(), document.retrievedAt()),
        ratio.group(1), cusip.group(1), effective.get(), units.get().oldUnits(), units.get().newUnits(),
        sentence(text, cusip), sentence(text, date), terms(text, ratio)));
  }

  /** The units of "one for so many" as whole numbers. */
  private static Optional<Units> units(String number) {
    int point = number.indexOf('.');
    int decimals = point < 0 ? 0 : number.length() - point - 1;
    try {
      int oldUnits = Integer.parseInt(number.replace(".", ""));
      int newUnits = Integer.parseInt("1" + "0".repeat(decimals));
      return oldUnits > newUnits ? Optional.of(new Units(oldUnits, newUnits)) : Optional.empty();
    } catch (NumberFormatException _) {
      return Optional.empty();
    }
  }

  private static Optional<LocalDate> dateOf(String text) {
    try {
      return Optional.of(LocalDate.parse(text, LONG_DATE));
    } catch (DateTimeParseException _) {
      return Optional.empty();
    }
  }

  /**
   * The part of the line with name, ticker and ratio. The name often contains a full stop, but the page keeps what
   * precedes the statement in a cell of its own.
   */
  private static String terms(String text, Matcher ratio) {
    int cell = text.lastIndexOf(" | ", ratio.start());
    return text.substring(cell < 0 ? 0 : cell + 3, endOfSentence(text, ratio.end())).strip();
  }

  private static String sentence(String text, Matcher found) {
    int before = text.lastIndexOf(". ", found.start());
    return text.substring(before < 0 ? 0 : before + 2, endOfSentence(text, found.end())).strip();
  }

  private static int endOfSentence(String text, int from) {
    int end = text.indexOf(". ", from);
    return end < 0 ? text.length() : end + 1;
  }

  /** Whether a recorded split states the same ratio. */
  boolean hasRatio(int otherOldUnits, int otherNewUnits) {
    return (long) oldUnits * otherNewUnits == (long) newUnits * otherOldUnits;
  }

  /** The source of the step this notice announces. */
  SecurityActionEvidence evidenceOfStep() {
    return new SecurityActionEvidence(source.url(), source.title(), source.retrievedAt(), null, cut(cusipText),
        cut(dateText), cut(termsText), false);
  }

  /** The source of the CUSIP the security had from this notice on, which is the old one of the next step. */
  SecurityActionEvidence evidenceOfCusip() {
    return new SecurityActionEvidence(source.url(), source.title(), source.retrievedAt(), null, cut(cusipText), null,
        null, false);
  }

  private static String cut(String text) {
    return QuotationMatcher.cut(text, 0);
  }
}
