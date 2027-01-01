package grafioschtrader.ta.indicator.calc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.ta.TaIndicatorData;
import grafioschtrader.ta.TaTraceIndicatorData;

class BollingerBandsTest {

  private static final LocalDate START = LocalDate.of(2026, 1, 5);

  @Test
  @DisplayName("Bands lie at two population standard deviations around the moving average")
  void bandsAroundMovingAverage() {
    List<TaTraceIndicatorData> traces = calculate(8, 2, 2, 4, 4, 4, 5, 5, 7, 9, 10);

    assertEquals(List.of("BOLLINGER_LOWER", "BOLLINGER_UPPER", "BOLLINGER_MIDDLE"),
        traces.stream().map(trace -> trace.traceName).toList());
    // First window: average 5, deviation 2. Second window without the 2 and with the 10: average 6, deviation sqrt(5).
    assertSeries(traces.get(0), 1, 6 - 2 * Math.sqrt(5));
    assertSeries(traces.get(1), 9, 6 + 2 * Math.sqrt(5));
    assertSeries(traces.get(2), 5, 6);
  }

  @Test
  @DisplayName("An unchanged high price has bands without width")
  void constantPrice() {
    List<TaTraceIndicatorData> traces = calculate(3, 2, 123456.7, 1, 123456.7, 123456.7, 123456.7);

    TaIndicatorData[] lower = traces.get(0).taIndicatorData;
    TaIndicatorData[] upper = traces.get(1).taIndicatorData;
    assertEquals(0, upper[upper.length - 1].value - lower[lower.length - 1].value, 1e-9);
  }

  @Test
  @DisplayName("Fewer prices than the period give no bands")
  void tooFewPrices() {
    assertTrue(calculate(4, 2, 1, 2, 3).isEmpty());
  }

  private static List<TaTraceIndicatorData> calculate(int period, double standardDeviations, double... closes) {
    BollingerBands bollingerBands = new BollingerBands(period, standardDeviations);
    for (int i = 0; i < closes.length; i++) {
      bollingerBands.addData(START.plusDays(i), closes[i]);
    }
    return bollingerBands.getTraces("");
  }

  /** The window of 8 prices is filled on the eighth day. */
  private static void assertSeries(TaTraceIndicatorData trace, double... expected) {
    assertEquals(expected.length, trace.taIndicatorData.length);
    for (int i = 0; i < expected.length; i++) {
      assertEquals(START.plusDays(7 + i), trace.taIndicatorData[i].date);
      assertEquals(expected[i], trace.taIndicatorData[i].value, 1e-9);
    }
  }

}
