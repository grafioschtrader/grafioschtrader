package grafioschtrader.priceupdate.historyquote;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Optional;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.ToDoubleFunction;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Stored prices in another currency against the other reasons why prices deviate. */
class PriceCurrencyDetectorTest {

  private static final LocalDate START = LocalDate.of(2026, 1, 1);
  private static final int DAYS = 300;

  private final NavigableMap<LocalDate, Double> price = walk(280, 0.012, 1);
  private final Map<String, Map<LocalDate, Double>> rates = new HashMap<>(
      Map.of("EUR", walk(0.87, 0.004, 2), "CHF", walk(0.8, 0.004, 3), "JPY", walk(155, 0.005, 4)));

  @Test
  @DisplayName("Prices of the listing in Frankfurt follow the exchange rate, also when quoted at another time")
  void otherCurrency() {
    Random noise = new Random(5);
    assertThat(currencyOf(day -> price.get(day) * rates.get("EUR").get(day) * (1 + noise.nextGaussian() * 0.004)))
        .contains("EUR");
    assertThat(currencyOf(day -> price.get(day) * rates.get("JPY").get(day))).contains("JPY");
  }

  @Test
  @DisplayName("A constant factor is no currency, even when it equals the mean of an exchange rate")
  void constantFactor() {
    double mean = rates.get("EUR").values().stream().mapToDouble(rate -> rate).average().orElseThrow();
    for (double factor : new double[] { mean, 0.5, 0.01, 1.05, 10 }) {
      assertThat(currencyOf(day -> price.get(day) * factor)).as("factor %s", factor).isEmpty();
    }
  }

  @Test
  @DisplayName("The same currency, another instrument, too few days and an unknown rate say nothing")
  void nothingToTell() {
    NavigableMap<LocalDate, Double> other = walk(245, 0.015, 6);
    assertThat(currencyOf(price::get)).isEmpty();
    assertThat(currencyOf(other::get)).isEmpty();

    NavigableMap<LocalDate, Double> inEuro = map(day -> price.get(day) * rates.get("EUR").get(day));
    assertThat(currencyOf(inEuro.tailMap(START.plusDays(DAYS - 50L), true))).isEmpty();
    rates.remove("EUR");
    assertThat(currencyOf(inEuro)).isEmpty();
  }

  private Optional<String> currencyOf(ToDoubleFunction<LocalDate> stored) {
    return currencyOf(map(stored));
  }

  private Optional<String> currencyOf(NavigableMap<LocalDate, Double> stored) {
    NavigableMap<LocalDate, Double> ratios = PriceCurrencyDetector.ratios(stored, price);
    return PriceCurrencyDetector.isDeviating(ratios) ? PriceCurrencyDetector.detect(ratios, rates) : Optional.empty();
  }

  private NavigableMap<LocalDate, Double> map(ToDoubleFunction<LocalDate> value) {
    NavigableMap<LocalDate, Double> result = new TreeMap<>();
    price.keySet().forEach(day -> result.put(day, value.applyAsDouble(day)));
    return result;
  }

  private static NavigableMap<LocalDate, Double> walk(double start, double volatility, long seed) {
    Random random = new Random(seed);
    NavigableMap<LocalDate, Double> result = new TreeMap<>();
    double value = start;
    for (int i = 0; i < DAYS; i++) {
      value *= 1 + random.nextGaussian() * volatility;
      result.put(START.plusDays(i), value);
    }
    return result;
  }
}
