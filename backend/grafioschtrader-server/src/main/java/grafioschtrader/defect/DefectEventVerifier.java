package grafioschtrader.defect;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

import grafioschtrader.defect.DefectResearchAnswer.EventClaim;
import grafioschtrader.dto.DefectResearchResult.Event;
import grafioschtrader.dto.DefectResearchResult.Evidence;
import grafioschtrader.dto.DefectResearchResult.Quotation;
import grafioschtrader.research.QuotationMatcher;
import grafioschtrader.research.RenumberedSecurity;
import grafioschtrader.research.SecurityIdentifiers;
import grafioschtrader.research.SecurityNames;
import grafioschtrader.research.SourceDocument;
import grafioschtrader.research.SourceDocument.SourceLine;
import grafioschtrader.research.SourceReference;
import grafioschtrader.types.DefectResearchDateKind;
import grafioschtrader.types.DefectResearchEvent;
import grafioschtrader.types.DefectResearchIdentification;

/**
 * Lets an event a model claims count only if one named source proves all of it: the lines name the security, contain
 * the date and state the event. The server copies these lines as quotations. A proved event is what the source says;
 * whether the source is right stays with the administrator.
 */
@Component
public class DefectEventVerifier {

  static final int MAX_EVENTS = 3;

  /** Days a date may lie before the last delivered price and after today. */
  private static final int MAX_DISTANCE_DAYS = 366;
  /** An older trade does not show that an instrument is traded today. */
  private static final int MAX_TRADE_AGE_DAYS = 30;
  /** Lines an entry of a list usually spans. */
  private static final int MAX_ENTRY_LINES = 5;
  /** Months after a claimed delisting in which the source may name the end of another listing. */
  private static final int LATER_DELISTING_MONTHS = 12;

  /** Words directly before a date that make it approximate, whatever kind the model has chosen. */
  private static final Pattern APPROXIMATELY = Pattern.compile(
      "(?iu)(?:on or (?:around|about)|around|approximately|circa|ca\\.|voraussichtlich(?: am)?|etwa(?: am)?|environ|vers le)\\s*$");
  /** A price beside the date; the parts of a date and a time do not match. */
  private static final Pattern PRICE = Pattern
      .compile("(?<![\\d.,:/-])\\d+(?:[.,'\u2019]\\d{3})*[.,]\\d+(?![\\d:/-]|[.,]\\d)");

  /**
   * What the check needs to know of the case.
   *
   * @param isin       ISIN of the security
   * @param ticker     its ticker symbol, may be null
   * @param name       its name
   * @param lastPrice  day of the newest price a connector delivered, null without one
   * @param today      the current day in UTC
   * @param lastQuoted day of the latest price at a venue that still quotes the security, null without one
   */
  record Subject(String isin, String ticker, String name, LocalDate lastPrice, LocalDate today, LocalDate lastQuoted) {
  }

  /** The proved events and the number of claims that were left out. */
  record Verified(List<Event> events, int dropped) {
  }

  /**
   * How the lines of a source name the security: by what, where, the numbers of these lines, and the ISIN when the
   * source uses a newer number.
   */
  private record Naming(DefectResearchIdentification by, Quotation quotation, List<Integer> lines, String newIsin) {

    private Naming(DefectResearchIdentification by, Quotation quotation, List<Integer> lines) {
      this(by, quotation, lines, null);
    }
  }

  /**
   * Checks the claimed events.
   *
   * @param subject   the security of the case
   * @param claims    the events of the model
   * @param documents the sources that were read, by their id
   * @return the proved events in the order of the claims
   */
  Verified verify(Subject subject, List<EventClaim> claims, Map<String, SourceDocument> documents) {
    List<Event> events = new ArrayList<>();
    Set<String> keys = new HashSet<>();
    claims.stream().filter(claim -> claim != null).limit(MAX_EVENTS).forEach(claim -> verify(subject, claim, documents)
        .filter(event -> keys.add(event.event() + "|" + event.date())).ifPresent(events::add));
    return new Verified(events, claims.size() - events.size());
  }

  private static Optional<Event> verify(Subject subject, EventClaim claim, Map<String, SourceDocument> documents) {
    DefectResearchEvent event = nameOf(DefectResearchEvent.class, claim.event()).orElse(null);
    LocalDate date = dateOf(claim.date()).orElse(null);
    if (event == null || date == null || !isPlausible(subject, event, date)) {
      return Optional.empty();
    }
    Event proved = null;
    for (SourceReference reference : claim.sources()) {
      SourceDocument document = reference == null ? null : documents.get(reference.source());
      Event found = document == null ? null : prove(subject, event, date, claim, document, reference).orElse(null);
      if (proved == null) {
        proved = found;
      } else if (found != null) {
        List<Evidence> evidence = new ArrayList<>(proved.evidence());
        evidence.addAll(found.evidence());
        proved = new Event(event, date, proved.dateKind(), proved.line(), proved.place(), evidence);
      }
    }
    return Optional.ofNullable(proved);
  }

  private static <E extends Enum<E>> Optional<E> nameOf(Class<E> type, String name) {
    try {
      return Optional.of(Enum.valueOf(type, String.valueOf(name)));
    } catch (IllegalArgumentException _) {
      return Optional.empty();
    }
  }

  private static Optional<LocalDate> dateOf(String date) {
    try {
      return date == null ? Optional.empty() : Optional.of(LocalDate.parse(date));
    } catch (DateTimeParseException _) {
      return Optional.empty();
    }
  }

  private static boolean isPlausible(Subject subject, DefectResearchEvent event, LocalDate date) {
    if (event == DefectResearchEvent.STILL_TRADED) {
      return !date.isAfter(subject.today()) && !date.isBefore(subject.today().minusDays(MAX_TRADE_AGE_DAYS))
          && (subject.lastPrice() == null || date.isAfter(subject.lastPrice()));
    }
    if (event == DefectResearchEvent.DELISTED && subject.lastQuoted() != null && date.isBefore(subject.lastQuoted())) {
      // Trading has not ended everywhere, whatever a notice of a single exchange says
      return false;
    }
    return !date.isAfter(subject.today().plusDays(MAX_DISTANCE_DAYS))
        && (subject.lastPrice() == null || !date.isBefore(subject.lastPrice().minusDays(MAX_DISTANCE_DAYS)));
  }

  // ---- one source

  private static Optional<Event> prove(Subject subject, DefectResearchEvent event, LocalDate date, EventClaim claim,
      SourceDocument document, SourceReference reference) {
    Naming naming = naming(subject, document, reference.ids()).orElse(null);
    Quotation dateText = quotation(document, reference.date(), text -> QuotationMatcher.date(text, date)).orElse(null);
    Quotation terms = quotation(document, reference.terms(), text -> DefectEventTerms.find(event, text)).or(
        () -> event == DefectResearchEvent.DELISTED ? endByTakeover(subject, document, reference) : Optional.empty())
        .orElse(null);
    if (naming == null || dateText == null || terms == null
        || !belongsToSecurity(subject, document, naming, linesWith(document, reference.date(), date))
        || event == DefectResearchEvent.STILL_TRADED && !statesTrade(document, reference.date(), date)
        || event == DefectResearchEvent.DELISTED && endsLaterElsewhere(subject, document, date)) {
      return Optional.empty();
    }
    String quoted = String.join("\n", document.text(reference.ids()).orElse(""),
        document.text(reference.date()).orElse(""), document.text(reference.terms()).orElse(""));
    String line = event.concernsTradingLine() ? stated(quoted, claim.line()) : null;
    if (event.concernsTradingLine() && line == null) {
      return Optional.empty();
    }
    return Optional.of(new Event(event, date, dateKind(claim, document, reference.date(), date), line,
        stated(quoted, claim.place()), List.of(new Evidence(document.url(), document.title(), document.retrievedAt(),
            naming.by(), naming.quotation(), dateText, terms, naming.newIsin()))));
  }

  /**
   * The words that report a completed takeover, for a source that names the last trading day but no delisting. In a
   * source without any other security they may stand anywhere.
   */
  private static Optional<Quotation> endByTakeover(Subject subject, SourceDocument document,
      SourceReference reference) {
    if (document.text(reference.date()).filter(DefectEventTerms::namesLastTradingDay).isEmpty()) {
      return Optional.empty();
    }
    return quotation(document, reference.terms(), DefectEventTerms::findCompletedTakeover)
        .or(() -> namesFurther(subject, document) ? Optional.empty()
            : numbers(List.of(1, document.lines().size())).stream()
                .map(number -> quotation(document, List.of(number), DefectEventTerms::findCompletedTakeover))
                .flatMap(Optional::stream).findFirst());
  }

  /** Whether the source names a security that is neither the recorded nor the renumbered one. */
  private static boolean namesFurther(Subject subject, SourceDocument document) {
    return renumbered(subject, document).isEmpty()
        && document.lines().stream().anyMatch(line -> namesOther(subject, line.text()));
  }

  private static Optional<RenumberedSecurity> renumbered(Subject subject, SourceDocument document) {
    return RenumberedSecurity.find(document, subject.isin(), subject.ticker(), subject.name());
  }

  /** The value as long as the quoted lines contain it word for word, otherwise null. */
  private static String stated(String quoted, String value) {
    return value != null && !value.isBlank() && QuotationMatcher.word(quoted, value.strip()).isPresent() ? value.strip()
        : null;
  }

  private static Optional<Quotation> quotation(SourceDocument document, List<Integer> range,
      Function<String, OptionalInt> matcher) {
    String text = document.text(range).orElse(null);
    OptionalInt position = text == null ? OptionalInt.empty() : matcher.apply(text);
    if (position.isEmpty()) {
      return Optional.empty();
    }
    int line = range.getFirst() + (int) text.substring(0, position.getAsInt()).chars().filter(c -> c == '\n').count();
    return Optional.of(new Quotation(QuotationMatcher.cut(text, position.getAsInt()), line(document, line).page()));
  }

  private static SourceLine line(SourceDocument document, int number) {
    return document.lines().get(number - 1);
  }

  /**
   * How the lines name the security. Ticker and name count only in a source without any identifier of another security,
   * because the page may otherwise speak of that one.
   */
  private static Optional<Naming> naming(Subject subject, SourceDocument document, List<Integer> range) {
    for (DefectResearchIdentification by : List.of(DefectResearchIdentification.ISIN,
        DefectResearchIdentification.CUSIP)) {
      Optional<Quotation> quotation = quotation(document, range, text -> own(subject, text, by));
      if (quotation.isPresent()) {
        return Optional.of(new Naming(by, quotation.get(), numbers(range).stream()
            .filter(number -> own(subject, line(document, number).text(), by).isPresent()).toList()));
      }
    }
    Optional<RenumberedSecurity> renumbered = renumbered(subject, document);
    if (renumbered.isPresent()) {
      return newNumber(subject, document, range, renumbered.get());
    }
    if (namesFurther(subject, document)) {
      return Optional.empty();
    }
    return byWord(document, range, subject.ticker(), DefectResearchIdentification.TICKER)
        .or(() -> byWord(document, range, subject.name(), DefectResearchIdentification.NAME))
        .or(() -> quotation(document, range, text -> SecurityNames.find(text, subject.name()))
            .map(quotation -> new Naming(DefectResearchIdentification.NAME, quotation, List.of())));
  }

  /** The entry with the newer number, as long as the referenced lines name the security in any way. */
  private static Optional<Naming> newNumber(Subject subject, SourceDocument document, List<Integer> range,
      RenumberedSecurity renumbered) {
    return document.text(range)
        .filter(text -> SecurityIdentifiers.nationalNumbers(text).contains(renumbered.national())
            || QuotationMatcher.word(text, subject.ticker().strip()).isPresent()
            || SecurityNames.isNamedIn(text, subject.name()))
        .map(_ -> {
          String entry = document.lines().subList(renumbered.firstLine() - 1, renumbered.lastLine()).stream()
              .map(SourceLine::text).collect(Collectors.joining("\n"));
          int position = SecurityIdentifiers.find(entry).getFirst().start();
          return new Naming(DefectResearchIdentification.NEW_NUMBER,
              new Quotation(QuotationMatcher.cut(entry, position), line(document, renumbered.firstLine()).page()),
              List.of(), renumbered.isin());
        });
  }

  private static Optional<Naming> byWord(SourceDocument document, List<Integer> range, String word,
      DefectResearchIdentification by) {
    return word == null || word.isBlank() ? Optional.empty()
        : quotation(document, range, text -> QuotationMatcher.word(text, word.strip()))
            .map(quotation -> new Naming(by, quotation, List.of()));
  }

  private static OptionalInt own(Subject subject, String text, DefectResearchIdentification by) {
    return SecurityIdentifiers.find(text).stream()
        .filter(found -> by == DefectResearchIdentification.ISIN ? subject.isin().equals(found.isin())
            : isOwnCusip(subject, found))
        .mapToInt(SecurityIdentifiers.Found::start).min();
  }

  private static boolean isOwnCusip(Subject subject, SecurityIdentifiers.Found found) {
    return found.isin() == null
        && SecurityIdentifiers.cusipOf(subject.isin()).filter(found.national()::equals).isPresent();
  }

  private static boolean namesOther(Subject subject, String text) {
    return SecurityIdentifiers.find(text).stream()
        .anyMatch(found -> !subject.isin().equals(found.isin()) && !isOwnCusip(subject, found));
  }

  private static List<Integer> numbers(List<Integer> range) {
    List<Integer> numbers = new ArrayList<>();
    for (int number = range.getFirst(); number <= range.getLast(); number++) {
      numbers.add(number);
    }
    return numbers;
  }

  private static List<Integer> linesWith(SourceDocument document, List<Integer> range, LocalDate date) {
    return numbers(range).stream()
        .filter(number -> QuotationMatcher.date(line(document, number).text(), date).isPresent()).toList();
  }

  /**
   * Whether a date belongs to the security and not to another one of the same list: no other identifier stands between
   * the two, or the date stands before the first identifier and applies to every security the source lists.
   */
  private static boolean belongsToSecurity(Subject subject, SourceDocument document, Naming naming,
      List<Integer> dateLines) {
    if (naming.lines().isEmpty()) {
      return true;
    }
    int firstNamed = namingLines(document, text -> !SecurityIdentifiers.find(text).isEmpty()).getFirst();
    List<Integer> others = namingLines(document, text -> namesOther(subject, text));
    return dateLines.stream().anyMatch(dateLine -> dateLine < firstNamed
        || naming.lines().stream().anyMatch(idLine -> isSameEntry(dateLine, idLine, others)));
  }

  private static List<Integer> namingLines(SourceDocument document, Predicate<String> names) {
    return numbers(List.of(1, document.lines().size())).stream()
        .filter(number -> names.test(line(document, number).text())).toList();
  }

  /**
   * Whether date and identifier stand in the same entry of a list. When they are far apart, no other identifier may be
   * closer to the date either: after a page break the date of the next entry may stand before its identifier.
   */
  private static boolean isSameEntry(int dateLine, int idLine, List<Integer> others) {
    int distance = Math.abs(dateLine - idLine);
    return others.stream().noneMatch(other -> Math.min(dateLine, idLine) <= other && other <= Math.max(dateLine, idLine)
        || distance > MAX_ENTRY_LINES && Math.abs(dateLine - other) < distance);
  }

  /** The line with the date has to state a price or a trade as well; the date of a page alone shows no trading. */
  private static boolean statesTrade(SourceDocument document, List<Integer> range, LocalDate date) {
    return linesWith(document, range, date).stream().map(number -> line(document, number).text())
        .anyMatch(text -> PRICE.matcher(text).find()
            || DefectEventTerms.find(DefectResearchEvent.STILL_TRADED, text).isPresent());
  }

  /**
   * Whether the source states a later end of the listing at another exchange. The holder can still sell there, so the
   * claimed day is not the end of all trading.
   */
  private static boolean endsLaterElsewhere(Subject subject, SourceDocument document, LocalDate date) {
    return document.lines().stream().map(SourceLine::text)
        .filter(text -> DefectEventTerms.endsListingAtExchange(text) && !namesOther(subject, text)).anyMatch(text -> {
          for (int months = 1; months <= LATER_DELISTING_MONTHS; months++) {
            if (QuotationMatcher.month(text, YearMonth.from(date).plusMonths(months)).isPresent()) {
              return true;
            }
          }
          return false;
        });
  }

  private static DefectResearchDateKind dateKind(EventClaim claim, SourceDocument document, List<Integer> range,
      LocalDate date) {
    String text = document.text(range).orElse("");
    int position = QuotationMatcher.date(text, date).orElse(0);
    return APPROXIMATELY.matcher(text.substring(0, position)).find() ? DefectResearchDateKind.APPROXIMATE
        : nameOf(DefectResearchDateKind.class, claim.dateKind()).orElse(DefectResearchDateKind.EFFECTIVE);
  }
}
