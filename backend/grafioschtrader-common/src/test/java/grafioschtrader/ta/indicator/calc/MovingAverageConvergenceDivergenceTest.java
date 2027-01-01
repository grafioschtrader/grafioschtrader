package grafioschtrader.ta.indicator.calc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDate;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.ta.TaTraceIndicatorData;

class MovingAverageConvergenceDivergenceTest {

  private static final LocalDate START = LocalDate.of(2026, 1, 5);
  private static final double[] CLOSES = { 1, 2, 4, 8, 16, 32 };

  /*
   * Worked by hand, both averages start with the first price: EMA(2) = 1, 5/3, 29/9, 173/27, 1037/81, 6221/243 and
   * EMA(3) = 1, 1.5, 2.75, 5.375, 10.6875, 21.34375. The MACD starts with the fourth price, where EMA(3) starts.
   */
  private static final double MACD_4 = 173d / 27 - 5.375;
  private static final double MACD_5 = 1037d / 81 - 10.6875;
  private static final double MACD_6 = 6221d / 243 - 21.34375;
  /** EMA(2) of the three MACD values, which weighs them with 1/9, 2/9 and 6/9. */
  private static final double SIGNAL_6 = (MACD_4 + 2 * MACD_5 + 6 * MACD_6) / 9;

  @Test
  @DisplayName("MACD line, signal line and histogram of a rising price")
  void macdSignalAndHistogram() {
    List<TaTraceIndicatorData> traces = calculate(2, 3, 2);

    assertEquals(List.of("MACD_HISTOGRAM", "MACD", "MACD_SIGNAL"),
        traces.stream().map(trace -> trace.traceName).toList());
    assertSeries(traces.get(0), 5, MACD_6 - SIGNAL_6);
    assertSeries(traces.get(1), 3, MACD_4, MACD_5, MACD_6);
    assertSeries(traces.get(2), 5, SIGNAL_6);
  }

  @Test
  @DisplayName("Exchanged periods do not turn the indicator upside down")
  void exchangedPeriods() {
    TaTraceIndicatorData macd = calculate(3, 2, 2).get(1);

    assertEquals("2, 3", macd.parameters);
    assertSeries(macd, 3, MACD_4, MACD_5, MACD_6);
  }

  @Test
  @DisplayName("A history too short for the signal line still gives the MACD line")
  void tooShortForSignal() {
    List<TaTraceIndicatorData> traces = calculate(2, 3, 3);

    assertEquals(1, traces.size());
    assertSeries(traces.get(0), 3, MACD_4, MACD_5, MACD_6);
  }

  private static List<TaTraceIndicatorData> calculate(int periodA, int periodB, int signalPeriod) {
    MovingAverageConvergenceDivergence macd = new MovingAverageConvergenceDivergence(periodA, periodB, signalPeriod,
        CLOSES.length);
    for (int i = 0; i < CLOSES.length; i++) {
      macd.addData(START.plusDays(i), CLOSES[i]);
    }
    return macd.getTraces();
  }

  private static void assertSeries(TaTraceIndicatorData trace, int firstDay, double... expected) {
    assertEquals(expected.length, trace.taIndicatorData.length);
    for (int i = 0; i < expected.length; i++) {
      assertEquals(START.plusDays(firstDay + i), trace.taIndicatorData[i].date);
      assertEquals(expected[i], trace.taIndicatorData[i].value, 1e-9);
    }
  }

}
