package grafioschtrader.defect;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Orders the connectors that deliver dividends of a security with a defective dividend connector, the most suitable one
 * first.
 *
 * <p>
 * Two sources describe the same instrument when most of their ex-dates coincide and the amounts agree. A connector that
 * contradicts the stored dividends, or whose last dividend is too old, is not eligible. One that neither the stored
 * dividends nor another connector confirm stays eligible, but ranks behind the confirmed ones and is never recommended.
 * Among the others the one that knows the latest dividend and misses the fewest comes first, then the one that works
 * best at the exchange.
 * </p>
 */
public final class DividendRanking {

  /** Even an annual dividend may be paid some weeks later than in the year before. */
  static final int OUTDATED_DAYS = 450;
  /** Providers differ by a few days, some name the record date. */
  private static final int SAME_EVENT_DAYS = 7;
  /** Deviation in percent up to which two amounts are the same; providers round small ones. */
  private static final double SAME_AMOUNT_PERCENT = 3;
  /** Number of the latest common dividends whose amounts are compared; a split separates older ones. */
  private static final int COMPARED_AMOUNTS = 4;
  /** Difference in the number of dividends that says nothing about the quality, e.g. a special dividend. */
  private static final int EQUAL_COUNT = 1;

  private DividendRanking() {
  }

  /** One dividend of a connector or of GT; a source may know only one of the two amounts. */
  public record Payment(LocalDate exDate, Double amount, Double amountAdjusted, String currency) {
  }

  /** The dividends one address of a connector delivered. */
  public record DividendCandidate(String idConnector, String readableName, String urlExtension, List<Payment> payments,
      List<String> sourceDomains) {
  }

  /**
   * Orders the dividend connectors.
   *
   * @param today       the current day; announced dividends after it are ignored as long as there are paid ones
   * @param stored      the stored dividends of the security
   * @param reliability share of the securities of the exchange a connector works for, by connector id
   * @param candidates  the connectors with their dividends, none empty
   * @return the connectors, the most suitable one first and those that are not eligible last
   */
  public static List<ConnectorOption> rank(LocalDate today, List<Payment> stored, Map<String, Double> reliability,
      List<DividendCandidate> candidates) {
    NavigableMap<LocalDate, Payment> known = byExDate(stored, today);
    List<NavigableMap<LocalDate, Payment>> series = candidates.stream().map(c -> byExDate(c.payments(), today))
        .toList();
    List<Comparison> comparisons = series.stream().map(s -> compare(s, known)).toList();
    List<ConnectorOptionProblem> problems = new ArrayList<>();
    for (int i = 0; i < candidates.size(); i++) {
      problems.add(problemOf(series.get(i), comparisons.get(i), today));
    }
    List<ConnectorOption> options = new ArrayList<>();
    for (int i = 0; i < candidates.size(); i++) {
      boolean confirmed = problems.get(i) == null
          && (comparisons.get(i) != null || confirmedByOther(i, candidates, series, problems));
      options.add(toOption(candidates.get(i), series.get(i), comparisons.get(i), confirmed, problems.get(i)));
    }
    return options.stream().sorted(order(options, reliability)).toList();
  }

  private static NavigableMap<LocalDate, Payment> byExDate(List<Payment> payments, LocalDate today) {
    NavigableMap<LocalDate, Payment> byDate = new TreeMap<>();
    payments.forEach(payment -> byDate.put(payment.exDate(), payment));
    NavigableMap<LocalDate, Payment> past = byDate.headMap(today, true);
    // Copied, because a view refuses the days after today a comparison reaches out to
    return past.isEmpty() ? byDate : new TreeMap<>(past);
  }

  private static ConnectorOptionProblem problemOf(NavigableMap<LocalDate, Payment> series, Comparison withStored,
      LocalDate today) {
    if (series.lastKey().isBefore(today.minusDays(OUTDATED_DAYS))) {
      return ConnectorOptionProblem.CONNECTOR_OUTDATED;
    }
    return withStored != null && !withStored.sameInstrument() ? ConnectorOptionProblem.CONNECTOR_DEVIATING : null;
  }

  /** Whether an eligible connector of another data source delivers the same dividends. */
  private static boolean confirmedByOther(int index, List<DividendCandidate> candidates,
      List<NavigableMap<LocalDate, Payment>> series, List<ConnectorOptionProblem> problems) {
    for (int i = 0; i < candidates.size(); i++) {
      if (problems.get(i) == null && !candidates.get(i).idConnector().equals(candidates.get(index).idConnector())) {
        Comparison comparison = compare(series.get(index), series.get(i));
        if (comparison != null && comparison.sameInstrument()) {
          return true;
        }
      }
    }
    return false;
  }

  private static ConnectorOption toOption(DividendCandidate candidate, NavigableMap<LocalDate, Payment> series,
      Comparison withStored, boolean confirmed, ConnectorOptionProblem problem) {
    Payment last = series.lastEntry().getValue();
    return new ConnectorOption(candidate.idConnector(), candidate.readableName(), candidate.urlExtension(), null,
        last.exDate(), last.amount() != null ? last.amount() : last.amountAdjusted(), null, null,
        withStored == null ? 0 : withStored.matched(), withStored == null ? null : withStored.percent(), confirmed,
        problem, candidate.sourceDomains(), series.size(), last.currency(), null);
  }

  private static Comparator<ConnectorOption> order(List<ConnectorOption> options, Map<String, Double> reliability) {
    List<ConnectorOption> eligible = options.stream().filter(o -> o.problem() == null).toList();
    LocalDate newest = eligible.stream().map(ConnectorOption::lastDate).max(Comparator.naturalOrder())
        .orElse(LocalDate.MIN);
    int most = eligible.stream().mapToInt(ConnectorOption::dividendCount).max().orElse(0);
    return Comparator.comparing((ConnectorOption o) -> o.problem() != null).thenComparing(o -> !o.confirmed())
        .thenComparing(o -> ChronoUnit.DAYS.between(o.lastDate(), newest) > SAME_EVENT_DAYS)
        // Dividends in another currency than the stored ones: the amounts could not be compared
        .thenComparing(o -> o.comparedDays() > 0 && o.deviationPercent() == null)
        .thenComparing(o -> most - o.dividendCount() <= EQUAL_COUNT ? 0 : most - o.dividendCount())
        .thenComparing(o -> -reliability.getOrDefault(o.idConnector(), 0.5))
        .thenComparing(ConnectorOption::readableName, String::compareToIgnoreCase);
  }

  /**
   * What two sources have in common in the period both cover.
   *
   * @param events  dividends of the other source in that period
   * @param matched those with a dividend of this source on about the same day
   * @param percent median deviation of the latest amounts, null when they are in different currencies
   */
  private record Comparison(int events, int matched, Double percent) {

    boolean sameInstrument() {
      return matched * 2 >= events && matched > 0 && (percent == null || percent <= SAME_AMOUNT_PERCENT);
    }
  }

  /** Returns null when the two sources have no period in common, so that nothing can be said. */
  private static Comparison compare(NavigableMap<LocalDate, Payment> delivered,
      NavigableMap<LocalDate, Payment> other) {
    if (delivered.isEmpty() || other.isEmpty()) {
      return null;
    }
    LocalDate from = max(delivered.firstKey(), other.firstKey()).minusDays(SAME_EVENT_DAYS);
    LocalDate to = min(delivered.lastKey(), other.lastKey()).plusDays(SAME_EVENT_DAYS);
    if (from.isAfter(to)) {
      return null;
    }
    int events = 0;
    int matched = 0;
    List<Double> deviations = new ArrayList<>();
    for (Payment payment : other.subMap(from, true, to, true).descendingMap().values()) {
      events++;
      Payment same = nearest(delivered, payment.exDate());
      if (same != null) {
        matched++;
        Double deviation = deviation(same, payment);
        if (deviation != null && deviations.size() < COMPARED_AMOUNTS) {
          deviations.add(deviation);
        }
      }
    }
    deviations.sort(null);
    return events == 0 ? null
        : new Comparison(events, matched, deviations.isEmpty() ? null : deviations.get(deviations.size() / 2));
  }

  private static Payment nearest(NavigableMap<LocalDate, Payment> payments, LocalDate exDate) {
    return payments.subMap(exDate.minusDays(SAME_EVENT_DAYS), true, exDate.plusDays(SAME_EVENT_DAYS), true).values()
        .stream().min(Comparator.comparing(p -> Math.abs(ChronoUnit.DAYS.between(p.exDate(), exDate)))).orElse(null);
  }

  /** Deviation of the amounts in percent, null when they cannot be compared. */
  private static Double deviation(Payment a, Payment b) {
    if (a.currency() != null && b.currency() != null && !Objects.equals(a.currency(), b.currency())) {
      return null;
    }
    Double smallest = null;
    for (Double x : new Double[] { a.amount(), a.amountAdjusted() }) {
      for (Double y : new Double[] { b.amount(), b.amountAdjusted() }) {
        if (x != null && y != null && y != 0) {
          double percent = Math.abs(x / y - 1) * 100;
          smallest = smallest == null ? percent : Math.min(smallest, percent);
        }
      }
    }
    return smallest;
  }

  private static LocalDate max(LocalDate a, LocalDate b) {
    return a.isAfter(b) ? a : b;
  }

  private static LocalDate min(LocalDate a, LocalDate b) {
    return a.isBefore(b) ? a : b;
  }
}
