package grafioschtrader.entities;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.stream.IntStream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import grafioschtrader.types.CreateType;
import grafioschtrader.types.HistoryquoteCreateType;

/** Closes on consecutive days, of which the fourth is the split date. */
class SecuritysplitReflectedTest {
  private static final LocalDate SPLIT_DATE = LocalDate.of(2026, 12, 23);

  @ParameterizedTest(name = "{0}")
  @CsvSource(delimiter = '|', value = {
      "adjusted reverse split, falling price | 10 | 1 | 1.93 1.76 1.573 1.6 1.44 | true",
      "unadjusted reverse split              | 10 | 1 | 0.193 0.176 0.157 1.6 1.44 | false",
      "adjusted forward split                | 1 | 10 | 120 122 121 124 119 | true",
      "unadjusted forward split              | 1 | 10 | 1200 1220 1210 124 119 | false",
      "jump one day after the split date     | 2 | 1 | 10 10.1 10.2 10.1 20.4 | false",
      "only the last days were reloaded      | 10 | 1 | 0.193 1.76 1.573 1.6 1.44 | false",
      "ratio too small to tell               | 11 | 10 | 10 10.1 10 10.1 10 | false",
      "market move as large as half a split  | 2 | 1 | 10 10.1 10.2 7 7.1 | false",
      "one close since the split             | 10 | 1 | 1.93 1.76 1.573 1.6 | false",
      "no close since the split              | 10 | 1 | 1.93 1.76 1.573 | false" })
  @DisplayName("Only a history without the jump of the split counts as adjusted")
  void reflected(String name, int from, int to, String closes, boolean expected) {
    double[] prices = Arrays.stream(closes.trim().split(" ")).mapToDouble(Double::parseDouble).toArray();
    var quotes = IntStream.range(0, prices.length)
        .mapToObj(i -> quote(i - 3, prices[i], HistoryquoteCreateType.CONNECTOR_CREATED)).toList();
    assertEquals(expected, split(from, to).isReflectedBy(quotes), name);
  }

  @Test
  @DisplayName("Repeated old prices of a security that has not traded since the split prove nothing")
  void filledQuotesAreIgnored() {
    var quotes = IntStream.range(-3, 3).mapToObj(day -> quote(day, 0.157,
        day < 0 ? HistoryquoteCreateType.CONNECTOR_CREATED : HistoryquoteCreateType.FILL_GAP_BY_CONNECTOR)).toList();
    assertEquals(false, split(10, 1).isReflectedBy(quotes));
  }

  private static Securitysplit split(int from, int to) {
    return new Securitysplit(1, SPLIT_DATE, from, to, CreateType.CONNECTOR_CREATED);
  }

  private static Historyquote quote(int day, double close, HistoryquoteCreateType createType) {
    return new Historyquote(1, createType, SPLIT_DATE.plusDays(day), close);
  }
}
