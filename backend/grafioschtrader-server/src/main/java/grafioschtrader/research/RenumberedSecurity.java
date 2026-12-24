package grafioschtrader.research;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.IntStream;

import grafioschtrader.research.SourceDocument.SourceLine;

/**
 * The entry of a source that names a security under a newer number than the recorded one. A reverse split of a share in
 * the United States or Canada brings a new CUSIP, of which the first six characters stay, because they stand for the
 * issuer. As another share class has the same issuer, name and ticker have to stand beside the number as well.
 *
 * @param national  the number the source states
 * @param isin      the ISIN it belongs to
 * @param firstLine number of the first line of the entry
 * @param lastLine  number of its last line
 */
public record RenumberedSecurity(String national, String isin, int firstLine, int lastLine) {

  /** Characters of a CUSIP that stand for the issuer. */
  private static final int ISSUER_LENGTH = 6;
  /** Lines around the number in which name and ticker may stand. */
  private static final int SURROUNDING_LINES = 5;

  /**
   * Looks for the entry in a source.
   *
   * @param document the source
   * @param isin     the recorded ISIN
   * @param ticker   the recorded ticker symbol, may be null
   * @param name     the recorded name
   * @return the entry, empty when the source names the recorded number, any further security or not all three
   */
  public static Optional<RenumberedSecurity> find(SourceDocument document, String isin, String ticker, String name) {
    String cusip = SecurityIdentifiers.cusipOf(isin).orElse(null);
    if (cusip == null || ticker == null || ticker.isBlank() || name == null) {
      return Optional.empty();
    }
    Set<String> stated = SecurityIdentifiers.nationalNumbers(document.fullText());
    String national = stated.size() == 1 ? stated.iterator().next() : cusip;
    if (national.equals(cusip) || !national.startsWith(cusip.substring(0, ISSUER_LENGTH))) {
      return Optional.empty();
    }
    List<SourceLine> lines = document.lines();
    return IntStream.rangeClosed(1, lines.size())
        .filter(number -> SecurityIdentifiers.nationalNumbers(lines.get(number - 1).text()).contains(national))
        .mapToObj(number -> entry(lines, number, ticker.strip(), name)).flatMap(Optional::stream).findFirst()
        .flatMap(range -> SecurityIdentifiers.resolve(national, document.fullText(), isin)
            .map(isinNew -> new RenumberedSecurity(national, isinNew, range.first(), range.last())));
  }

  /**
   * Whether a source names securities of the issuer, but not the recorded one. Name and ticker in it do not tell which
   * of them is meant.
   *
   * @param document the source
   * @param isin     the recorded ISIN
   * @return false for an ISIN without a CUSIP
   */
  public static boolean namesOnlyOthersOfIssuer(SourceDocument document, String isin) {
    String cusip = SecurityIdentifiers.cusipOf(isin).orElse(null);
    if (cusip == null) {
      return false;
    }
    Set<String> stated = SecurityIdentifiers.nationalNumbers(document.fullText());
    return !stated.contains(cusip)
        && stated.stream().anyMatch(national -> national.startsWith(cusip.substring(0, ISSUER_LENGTH)));
  }

  private record Range(int first, int last) {
  }

  private static Optional<Range> entry(List<SourceLine> lines, int number, String ticker, String name) {
    OptionalInt tickerLine = nearest(lines, number, text -> QuotationMatcher.word(text, ticker).isPresent());
    OptionalInt nameLine = nearest(lines, number, text -> SecurityNames.isNamedIn(text, name));
    if (tickerLine.isEmpty() || nameLine.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(new Range(Math.min(number, Math.min(tickerLine.getAsInt(), nameLine.getAsInt())),
        Math.max(number, Math.max(tickerLine.getAsInt(), nameLine.getAsInt()))));
  }

  private static OptionalInt nearest(List<SourceLine> lines, int number, Predicate<String> names) {
    for (int distance = 0; distance <= SURROUNDING_LINES; distance++) {
      for (int candidate : new int[] { number - distance, number + distance }) {
        if (candidate >= 1 && candidate <= lines.size() && names.test(lines.get(candidate - 1).text())) {
          return OptionalInt.of(candidate);
        }
      }
    }
    return OptionalInt.empty();
  }
}
