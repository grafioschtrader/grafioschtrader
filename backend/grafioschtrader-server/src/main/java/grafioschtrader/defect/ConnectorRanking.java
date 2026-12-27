package grafioschtrader.defect;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import grafioschtrader.connector.instrument.generic.CashCh;

/**
 * Orders the connectors that deliver prices of a security with a defective connector, the most suitable one first.
 *
 * <p>
 * A connector whose prices are out of date or deviate from the stored ones is not eligible and goes to the end; the
 * deviation reveals another exchange, currency or instrument. Among the others the quality of the present data decides:
 * whether the gap since the last stored price is closed, how many trading days of the past year are missing, whether
 * open, high and low are delivered, whether the prices equal the stored ones, and how well the connector works for the
 * other securities of the exchange. The oldest date comes first only for a security with few or no stored prices,
 * because the stored history survives a change of the connector.
 * </p>
 *
 * <p>
 * A connector nobody confirms, neither the stored prices nor another connector, may deliver another listing. It stays
 * eligible but ranks behind the confirmed ones and is never recommended.
 * </p>
 *
 * <p>
 * When no connector agrees with the stored prices, but several agree with each other and the stored prices differ from
 * theirs by an exchange rate, the stored prices are in the wrong currency. These connectors are eligible, with the
 * presumed currency, and are not recommended either: the user decides.
 * </p>
 */
public final class ConnectorRanking {

  /** Deviation in percent up to which two price series are those of the same listing; EUR and CHF differ by more. */
  static final double SAME_LISTING_PERCENT = 3;
  /** Beyond this deviation the prices are adjusted differently, for dividends for example. */
  static final double EXACT_PERCENT = 0.5;
  /** An intraday price moves away from a closing price of the last days, so more is tolerated before it is excluded. */
  static final double INTRADAY_CONFIRMED_PERCENT = 5;
  static final double INTRADAY_EXCLUDED_PERCENT = 20;
  /** Number of the latest common days a comparison uses; dividend-adjusted prices drift apart further back. */
  private static final int COMPARED_DAYS = 60;
  private static final int MIN_COMPARED_DAYS = 5;
  /** Stored prices from which on the history of a security counts as long, about one year. */
  private static final int LONG_HISTORY = 250;
  /** Differences up to these values say nothing about the quality. */
  private static final int EQUAL_MISSING_DAYS = 3;
  private static final int EQUAL_OLDEST_DAYS = 90;
  /** An intraday or closing price older than this confirms no price of today. */
  private static final int RECENT_DAYS = 10;

  private ConnectorRanking() {
  }

  /** One closing price of a connector. */
  public record Quote(LocalDate date, double close, boolean openHighLow) {
  }

  /** The prices one address of a history connector delivered. */
  public record HistoryCandidate(String idConnector, String readableName, String urlExtension, List<Quote> quotes,
      List<String> sourceDomains) {
  }

  /** The last price one address of an intraday connector delivered; its day may be unknown. */
  public record IntradayCandidate(String idConnector, String readableName, String urlExtension, LocalDate date,
      double price, List<String> sourceDomains) {
  }

  /**
   * What the connectors are measured against.
   *
   * @param today       the current day
   * @param staleDays   age in days from which prices count as out of date
   * @param stored      the stored closing prices of the security
   * @param sessions    the trading days of the exchange in the past year up to yesterday
   * @param reliability share of the securities of the exchange a connector works for, by connector id
   */
  public record Reference(LocalDate today, int staleDays, NavigableMap<LocalDate, Double> stored,
      Set<LocalDate> sessions, Map<String, Double> reliability) {

    private double reliabilityOf(String idConnector) {
      return reliability.getOrDefault(idConnector, 0.5);
    }
  }

  /**
   * Orders the history connectors.
   *
   * @param reference      what they are measured against
   * @param candidates     the connectors with their prices, none empty
   * @param storedCurrency returns for the closing prices of a connector the other currency the stored ones are in
   * @return the connectors, the most suitable one first and those that are not eligible last
   */
  public static List<ConnectorOption> rankHistory(Reference reference, List<HistoryCandidate> candidates,
      Function<NavigableMap<LocalDate, Double>, Optional<String>> storedCurrency) {
    List<NavigableMap<LocalDate, Quote>> series = candidates.stream().map(ConnectorRanking::byDate).toList();
    List<ConnectorOption> options = new ArrayList<>();
    for (int i = 0; i < candidates.size(); i++) {
      options.add(measure(reference, candidates.get(i), series.get(i)));
    }
    for (int i = 0; i < options.size(); i++) {
      ConnectorOption option = options.get(i);
      if (option.problem() == null && !option.confirmed() && confirmedByOther(i, options, series)) {
        options.set(i, withConfirmation(option));
      }
    }
    if (options.stream().noneMatch(option -> option.problem() == null && option.deviationPercent() != null)) {
      List<ConnectorOption> measured = List.copyOf(options);
      for (int i = 0; i < measured.size(); i++) {
        ConnectorOption option = measured.get(i);
        if (option.problem() == ConnectorOptionProblem.CONNECTOR_DEVIATING && confirmedByOther(i, measured, series)) {
          Optional<String> currency = storedCurrency.apply(closes(series.get(i)));
          if (currency.isPresent()) {
            options.set(i, withStoredCurrency(option, currency.get()));
          }
        }
      }
    }
    return options.stream().sorted(historyOrder(reference, options)).toList();
  }

  private static NavigableMap<LocalDate, Quote> byDate(HistoryCandidate candidate) {
    return candidate.quotes().stream()
        .collect(Collectors.toMap(Quote::date, quote -> quote, (_, last) -> last, TreeMap::new));
  }

  private static ConnectorOption measure(Reference reference, HistoryCandidate candidate,
      NavigableMap<LocalDate, Quote> series) {
    LocalDate last = series.lastKey();
    Comparison comparison = compare(closes(series), reference.stored());
    boolean deviating = comparison != null && comparison.percent() > SAME_LISTING_PERCENT;
    ConnectorOptionProblem problem = null;
    if (last.isBefore(reference.today().minusDays(reference.staleDays()))) {
      problem = ConnectorOptionProblem.CONNECTOR_OUTDATED;
    } else if (deviating) {
      problem = ConnectorOptionProblem.CONNECTOR_DEVIATING;
    }
    List<Quote> pastYear = List.copyOf(series.tailMap(reference.today().minusYears(1), true).values());
    boolean openHighLow = !pastYear.isEmpty()
        && pastYear.stream().filter(Quote::openHighLow).count() >= pastYear.size() * 0.9;
    // A session before the first price of any source is no gap: the security may be younger
    LocalDate first = reference.stored().isEmpty() || series.firstKey().isBefore(reference.stored().firstKey())
        ? series.firstKey()
        : reference.stored().firstKey();
    int missing = (int) reference.sessions().stream().filter(day -> !day.isBefore(first) && !series.containsKey(day))
        .count();
    return new ConnectorOption(candidate.idConnector(), candidate.readableName(), candidate.urlExtension(),
        series.firstKey(), last, series.lastEntry().getValue().close(), missing, openHighLow,
        comparison == null ? 0 : comparison.days(), comparison == null ? null : comparison.percent(),
        problem == null && comparison != null, problem, candidate.sourceDomains(), null, null, null);
  }

  private static NavigableMap<LocalDate, Double> closes(NavigableMap<LocalDate, Quote> series) {
    NavigableMap<LocalDate, Double> closes = new TreeMap<>();
    series.forEach((date, quote) -> closes.put(date, quote.close()));
    return closes;
  }

  /** Whether a connector of another data source with the same problem, or without one, delivers the same prices. */
  private static boolean confirmedByOther(int index, List<ConnectorOption> options,
      List<NavigableMap<LocalDate, Quote>> series) {
    for (int i = 0; i < options.size(); i++) {
      if (options.get(i).problem() == options.get(index).problem()
          && !options.get(i).idConnector().equals(options.get(index).idConnector())) {
        Comparison comparison = compare(closes(series.get(index)), closes(series.get(i)));
        if (comparison != null && comparison.percent() <= SAME_LISTING_PERCENT) {
          return true;
        }
      }
    }
    return false;
  }

  /** Median deviation in percent on the latest common days. */
  private record Comparison(int days, double percent) {
  }

  private static Comparison compare(NavigableMap<LocalDate, Double> delivered, NavigableMap<LocalDate, Double> other) {
    List<Double> deviations = new ArrayList<>();
    for (Map.Entry<LocalDate, Double> entry : other.descendingMap().entrySet()) {
      Double close = delivered.get(entry.getKey());
      if (close != null && entry.getValue() != 0) {
        deviations.add(Math.abs(close / entry.getValue() - 1) * 100);
        if (deviations.size() == COMPARED_DAYS) {
          break;
        }
      }
    }
    if (deviations.size() < MIN_COMPARED_DAYS) {
      return null;
    }
    deviations.sort(null);
    return new Comparison(deviations.size(), deviations.get(deviations.size() / 2));
  }

  private static Comparator<ConnectorOption> historyOrder(Reference reference, List<ConnectorOption> options) {
    List<ConnectorOption> eligible = options.stream().filter(o -> o.problem() == null).toList();
    int leastMissing = eligible.stream().mapToInt(ConnectorOption::missingDays).min().orElse(0);
    LocalDate oldest = eligible.stream().map(ConnectorOption::oldestDate).min(Comparator.naturalOrder())
        .orElse(reference.today());
    boolean longHistory = reference.stored().size() >= LONG_HISTORY;
    Comparator<ConnectorOption> byOldest = Comparator
        .comparing(o -> o.oldestDate().isBefore(oldest.plusDays(EQUAL_OLDEST_DAYS + 1L)) ? oldest : o.oldestDate());
    Comparator<ConnectorOption> order = Comparator.comparing((ConnectorOption o) -> o.problem() != null)
        .thenComparing(o -> !o.confirmed());
    if (longHistory) {
      LocalDate lastStored = reference.stored().lastKey();
      order = order.thenComparing(o -> o.oldestDate().isAfter(lastStored));
    } else {
      order = order.thenComparing(byOldest);
    }
    return order
        .thenComparing(o -> o.missingDays() - leastMissing <= EQUAL_MISSING_DAYS ? 0 : o.missingDays() - leastMissing)
        .thenComparing(o -> !o.openHighLow())
        .thenComparing(o -> o.deviationPercent() != null && o.deviationPercent() > EXACT_PERCENT)
        .thenComparing(ConnectorRanking::isCashCh).thenComparing(o -> -reference.reliabilityOf(o.idConnector()))
        .thenComparing(byOldest).thenComparing(ConnectorOption::readableName, String::compareToIgnoreCase);
  }

  /** cash.ch adjusts prices before a corporate action differently per title, so it wins no tie. */
  private static boolean isCashCh(ConnectorOption option) {
    return CashCh.ID.equals(option.idConnector());
  }

  private static ConnectorOption withConfirmation(ConnectorOption o) {
    return new ConnectorOption(o.idConnector(), o.readableName(), o.urlExtension(), o.oldestDate(), o.lastDate(),
        o.lastPrice(), o.missingDays(), o.openHighLow(), o.comparedDays(), o.deviationPercent(), true, o.problem(),
        o.sourceDomains(), null, null, null);
  }

  private static ConnectorOption withStoredCurrency(ConnectorOption o, String storedCurrency) {
    return new ConnectorOption(o.idConnector(), o.readableName(), o.urlExtension(), o.oldestDate(), o.lastDate(),
        o.lastPrice(), o.missingDays(), o.openHighLow(), o.comparedDays(), o.deviationPercent(), false, null,
        o.sourceDomains(), null, null, storedCurrency);
  }

  /**
   * Orders the intraday connectors. They deliver a single price, so it is compared with the latest closing price; the
   * connector that works best at the exchange comes first.
   *
   * @param reference   what they are measured against, its reliability being that of the intraday connectors
   * @param latestClose the latest closing price known, stored or delivered by the best history connector; may be null
   * @param candidates  the connectors with their price
   * @return the connectors, the most suitable one first and those that are not eligible last
   */
  public static List<ConnectorOption> rankIntraday(Reference reference, Quote latestClose,
      List<IntradayCandidate> candidates) {
    LocalDate recent = reference.today().minusDays(RECENT_DAYS);
    Quote close = latestClose == null || latestClose.close() == 0 || latestClose.date().isBefore(recent) ? null
        : latestClose;
    return candidates.stream().map(c -> {
      Double deviation = close == null ? null : Math.abs(c.price() / close.close() - 1) * 100;
      ConnectorOptionProblem problem = null;
      if (c.date() != null && c.date().isBefore(reference.today().minusDays(reference.staleDays()))) {
        problem = ConnectorOptionProblem.CONNECTOR_OUTDATED;
      } else if (deviation != null && deviation > INTRADAY_EXCLUDED_PERCENT) {
        problem = ConnectorOptionProblem.CONNECTOR_DEVIATING;
      }
      return new ConnectorOption(c.idConnector(), c.readableName(), c.urlExtension(), null, c.date(), c.price(), null,
          null, close == null ? 0 : 1, deviation, problem == null && deviation != null
              && deviation <= INTRADAY_CONFIRMED_PERCENT && (c.date() == null || !c.date().isBefore(recent)),
          problem, c.sourceDomains(), null, null, null);
    }).sorted(Comparator.comparing((ConnectorOption o) -> o.problem() != null).thenComparing(o -> !o.confirmed())
        .thenComparing(ConnectorRanking::isCashCh).thenComparing(o -> -reference.reliabilityOf(o.idConnector()))
        .thenComparing(ConnectorOption::readableName, String::compareToIgnoreCase)).toList();
  }
}
