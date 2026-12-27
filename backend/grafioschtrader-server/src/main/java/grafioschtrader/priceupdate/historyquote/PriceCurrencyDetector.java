package grafioschtrader.priceupdate.historyquote;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Function;

import org.springframework.stereotype.Service;

import grafioschtrader.repository.HistoryquoteJpaRepository;

/**
 * Recognizes prices of a security that are in another currency than the security, e.g. those of a listing in Frankfurt
 * stored for a security in US dollars. They differ from prices in the right currency by an exchange rate, which moves
 * from day to day, whereas an unadjusted split or dividend leaves a constant factor and another instrument none at
 * all. A currency pegged to that of the security therefore cannot be recognized.
 */
@Service
public class PriceCurrencyDetector {

  /** Up to this deviation in percent the two series are in the same currency. */
  private static final double SAME_CURRENCY_PERCENT = 3;
  /** Exchange rates are of another time of the day than the prices, which makes up for about a quarter percent. */
  private static final double SAME_RATE_PERCENT = 1.5;
  /** Number of the latest common days that are compared, and the least that are needed. */
  private static final int COMPARED_DAYS = 250;
  private static final int MIN_COMPARED_DAYS = 60;

  private final HistoryquoteJpaRepository historyquotes;

  public PriceCurrencyDetector(HistoryquoteJpaRepository historyquotes) {
    this.historyquotes = historyquotes;
  }

  /**
   * Prepares the check of some prices against others that are known to be in the currency of the security. The exchange
   * rates are read only once, and only when the prices deviate.
   *
   * @param prices   the closing prices whose currency is in doubt
   * @param currency the currency of the security
   * @return returns for closing prices in the currency of the security the other currency the doubtful ones are in,
   *         empty when they are in the same currency or when it cannot be told
   */
  public Function<NavigableMap<LocalDate, Double>, Optional<String>> currencyOf(NavigableMap<LocalDate, Double> prices,
      String currency) {
    Map<String, Map<LocalDate, Double>> rates = new HashMap<>();
    return reference -> {
      NavigableMap<LocalDate, Double> ratios = ratios(prices, reference);
      if (!isDeviating(ratios)) {
        return Optional.empty();
      }
      if (rates.isEmpty()) {
        rates.putAll(loadRates(currency, ratios.lastKey()));
      }
      return detect(ratios, rates);
    };
  }

  /** The price of one unit of the currency in every other currency there is a currency pair for. */
  private Map<String, Map<LocalDate, Double>> loadRates(String currency, LocalDate last) {
    Map<String, Map<LocalDate, Double>> rates = new HashMap<>();
    for (Object[] row : historyquotes.getClosesOfPairsWithCurrency(currency, last.minusYears(2), last)) {
      double close = ((Number) row[3]).doubleValue();
      if (close > 0) {
        boolean from = currency.equals(row[0]);
        rates.computeIfAbsent((String) row[from ? 1 : 0], _ -> new HashMap<>())
            .put(toLocalDate(row[2]), from ? close : 1 / close);
      }
    }
    return rates;
  }

  private static LocalDate toLocalDate(Object value) {
    return value instanceof java.sql.Date date ? date.toLocalDate() : (LocalDate) value;
  }

  /** The quotient of the two prices on the latest common days. */
  static NavigableMap<LocalDate, Double> ratios(NavigableMap<LocalDate, Double> prices,
      NavigableMap<LocalDate, Double> reference) {
    NavigableMap<LocalDate, Double> ratios = new TreeMap<>();
    for (Map.Entry<LocalDate, Double> entry : prices.descendingMap().entrySet()) {
      Double other = reference.get(entry.getKey());
      if (other != null && other > 0 && entry.getValue() > 0) {
        ratios.put(entry.getKey(), entry.getValue() / other);
        if (ratios.size() == COMPARED_DAYS) {
          break;
        }
      }
    }
    return ratios;
  }

  static boolean isDeviating(NavigableMap<LocalDate, Double> ratios) {
    return ratios.size() >= MIN_COMPARED_DAYS && medianDeviation(ratios.values(), 1) > SAME_CURRENCY_PERCENT;
  }

  /**
   * Finds the exchange rate the quotients follow: they stay close to it, and closer than to any constant factor.
   *
   * @param ratios the quotients of the two prices by day
   * @param rates  the price of one unit of the currency of the security by other currency and day
   * @return the other currency, empty when the quotients follow no exchange rate
   */
  static Optional<String> detect(NavigableMap<LocalDate, Double> ratios, Map<String, Map<LocalDate, Double>> rates) {
    String found = null;
    double least = SAME_RATE_PERCENT;
    for (Map.Entry<String, Map<LocalDate, Double>> entry : rates.entrySet()) {
      List<Double> common = new ArrayList<>();
      List<Double> relative = new ArrayList<>();
      ratios.forEach((day, ratio) -> {
        Double rate = entry.getValue().get(day);
        if (rate != null) {
          common.add(ratio);
          relative.add(ratio / rate);
        }
      });
      if (common.size() >= MIN_COMPARED_DAYS) {
        double deviation = medianDeviation(relative, 1);
        if (deviation <= least && deviation < medianDeviation(common, median(common))) {
          least = deviation;
          found = entry.getKey();
        }
      }
    }
    return Optional.ofNullable(found);
  }

  private static double medianDeviation(Collection<Double> values, double from) {
    return median(values.stream().map(value -> Math.abs(value / from - 1) * 100).toList());
  }

  private static double median(List<Double> values) {
    return values.stream().sorted().skip(values.size() / 2).findFirst().orElseThrow();
  }
}
