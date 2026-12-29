package grafioschtrader.connector.instrument.generic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.function.IntToDoubleFunction;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import grafioschtrader.connector.instrument.generic.ConnectorQuoteComparison.Result;

/** The comparison of two price series on series whose difference is known. */
class ConnectorQuoteComparisonTest {

  private static final List<LocalDate> DAYS = weekdays(500);
  private static final double[] PRICES = randomWalk(500, 1);

  @Test
  @DisplayName("The same prices with a noise of 0.03 percent show no change")
  void noise() {
    Random random = new Random(7);
    Result result = compare(500, _ -> 1 + 0.0003 * random.nextGaussian());

    assertThat(result.changes()).isEmpty();
    assertThat(result.factor()).isCloseTo(1, within(0.0005));
    assertThat(result.sameInstrument()).isTrue();
    assertThat(result.daysOffHalfPct()).isZero();
  }

  @Test
  @DisplayName("A dividend adjustment of 0.55 percent after 30 of 60 days is found on its day")
  void smallAdjustment() {
    Result result = compare(60, i -> i < 30 ? 0.9945 : 1);

    assertThat(result.changes()).singleElement().satisfies(change -> {
      assertThat(change.date()).isEqualTo(DAYS.get(30));
      assertThat(change.factor()).isCloseTo(0.9945, within(0.001));
    });
    assertThat(result.factor()).isCloseTo(1, within(1e-9));
  }

  @Test
  @DisplayName("A change is found on its day wherever it lies relative to the window")
  void everyPosition() {
    for (int position = 200; position < 220; position++) {
      int day = position;
      Result result = compare(500, i -> i < day ? 4 : 1);
      assertThat(result.changes()).as("change on day %d", day).singleElement().satisfies(change -> {
        assertThat(change.index()).isEqualTo(day);
        assertThat(change.factor()).isCloseTo(4, within(1e-9));
      });
    }
  }

  @Test
  @DisplayName("Quarterly dividends give one change each")
  void quarterlyDividends() {
    Result result = compare(500, i -> Math.pow(0.99, 7 - Math.min(7, i / 63)));

    assertThat(result.changes()).extracting(ConnectorQuoteComparison.Change::index).containsExactly(63, 126, 189, 252,
        315, 378, 441);
    assertThat(result.changes()).allSatisfy(change -> assertThat(change.factor()).isCloseTo(0.99, within(1e-9)));
  }

  @ParameterizedTest
  @ValueSource(doubles = { 1.08, 10, 0.01, 100 })
  @DisplayName("A constant factor is no change")
  void constantFactor(double factor) {
    Result result = compare(500, _ -> factor);

    assertThat(result.changes()).isEmpty();
    assertThat(result.factor()).isCloseTo(factor, within(factor * 1e-9));
    assertThat(result.rankCorrelation()).isCloseTo(1, within(1e-9));
  }

  @Test
  @DisplayName("One price wrong by the factor 100 is an outlier and does not hide the instrument")
  void singleWrongPrice() {
    Result result = compare(500, i -> i == 250 ? 100 : 1);

    assertThat(result.outliers()).containsExactly(DAYS.get(250));
    assertThat(result.changes()).isEmpty();
    assertThat(result.sameInstrument()).isTrue();
  }

  @Test
  @DisplayName("Prices shifted by one trading day and prices of another share are not the same instrument")
  void otherSeries() {
    Map<LocalDate, Double> own = series(500, i -> PRICES[i]);

    assertThat(ConnectorQuoteComparison.compare(series(499, i -> PRICES[i + 1]), own).sameInstrument()).isFalse();
    double[] other = randomWalk(500, 2);
    assertThat(ConnectorQuoteComparison.compare(series(500, i -> other[i]), own).sameInstrument()).isFalse();
  }

  @Test
  @DisplayName("Two prices that never move agree although their correlation is undefined")
  void constantPrices() {
    Result result = ConnectorQuoteComparison.compare(series(100, _ -> 5), series(100, _ -> 5));

    assertThat(result.rankCorrelation()).isNull();
    assertThat(result.sameInstrument()).isTrue();
    assertThat(result.factor()).isEqualTo(1);
  }

  @Test
  @DisplayName("59 common days are too few, 60 are enough")
  void commonDays() {
    assertThat(compare(59, _ -> 1).tooShort()).isTrue();
    assertThat(compare(60, _ -> 1).tooShort()).isFalse();
  }

  private static Result compare(int days, IntToDoubleFunction factor) {
    return ConnectorQuoteComparison.compare(series(days, i -> PRICES[i] * factor.applyAsDouble(i)),
        series(days, i -> PRICES[i]));
  }

  private static Map<LocalDate, Double> series(int days, IntToDoubleFunction price) {
    Map<LocalDate, Double> series = new TreeMap<>();
    for (int i = 0; i < days; i++) {
      series.put(DAYS.get(i), price.applyAsDouble(i));
    }
    return series;
  }

  private static double[] randomWalk(int days, long seed) {
    Random random = new Random(seed);
    double[] prices = new double[days];
    prices[0] = 100;
    for (int i = 1; i < days; i++) {
      prices[i] = prices[i - 1] * (1 + 0.015 * random.nextGaussian());
    }
    return prices;
  }

  private static List<LocalDate> weekdays(int count) {
    List<LocalDate> days = new ArrayList<>();
    for (LocalDate day = LocalDate.of(2024, 1, 1); days.size() < count; day = day.plusDays(1)) {
      if (day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY) {
        days.add(day);
      }
    }
    return days;
  }
}
