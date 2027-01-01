package grafioschtrader.ta.indicator.calc;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import grafioschtrader.ta.TaIndicatorData;
import grafioschtrader.ta.TaIndicators;
import grafioschtrader.ta.TaTraceIndicatorData;

/**
 * Calculates the Moving Average Convergence Divergence (MACD).
 * <ol>
 * <li>MACD line = EMA of the shorter period - EMA of the longer period</li>
 * <li>Signal line = EMA of the MACD line</li>
 * <li>Histogram = MACD line - signal line</li>
 * </ol>
 * It builds on {@link ExponentialMovingAverage}, so the MACD line is exactly the distance between two EMA lines of the
 * same periods in the price chart.
 */
public class MovingAverageConvergenceDivergence {

  public static final String TRACE_HISTOGRAM = "MACD_HISTOGRAM";
  public static final String TRACE_MACD = "MACD";
  public static final String TRACE_SIGNAL = "MACD_SIGNAL";

  private final int shortPeriod;
  private final int longPeriod;
  private final int signalPeriod;
  private final int numberOfDatapoints;
  private final ExponentialMovingAverage shortEma;
  private final ExponentialMovingAverage longEma;

  /**
   * @param periodA            period of one exponential moving average
   * @param periodB            period of the other one. The smaller of the two is used as the short period; exchanged
   *                           periods would only turn the indicator upside down.
   * @param signalPeriod       period of the signal line
   * @param numberOfDatapoints number of closing prices that will be added, more than the longer period
   */
  public MovingAverageConvergenceDivergence(int periodA, int periodB, int signalPeriod, int numberOfDatapoints) {
    this.shortPeriod = Math.min(periodA, periodB);
    this.longPeriod = Math.max(periodA, periodB);
    this.signalPeriod = signalPeriod;
    this.numberOfDatapoints = numberOfDatapoints;
    this.shortEma = new ExponentialMovingAverage(shortPeriod, numberOfDatapoints);
    this.longEma = new ExponentialMovingAverage(longPeriod, numberOfDatapoints);
  }

  public void addData(LocalDate date, double closePrice) {
    shortEma.addData(date, closePrice);
    longEma.addData(date, closePrice);
  }

  /**
   * Returns the calculated series once all closing prices are added.
   *
   * @return the histogram, the MACD line and the signal line, in this order so that the lines are drawn over the bars.
   *         Only the MACD line when its history is too short for a signal line.
   */
  public List<TaTraceIndicatorData> getTraces() {
    TaIndicatorData[] macd = calculateMacd();
    List<TaTraceIndicatorData> traces = new ArrayList<>();
    traces.add(new TaTraceIndicatorData(TaIndicators.MACD, TRACE_MACD, shortPeriod + ", " + longPeriod, macd));
    if (macd.length > signalPeriod) {
      TaIndicatorData[] signal = calculateSignal(macd);
      traces.addFirst(
          new TaTraceIndicatorData(TaIndicators.MACD, TRACE_HISTOGRAM, null, calculateHistogram(macd, signal)));
      traces.add(new TaTraceIndicatorData(TaIndicators.MACD, TRACE_SIGNAL, String.valueOf(signalPeriod), signal));
    }
    return traces;
  }

  /** The values of an EMA start at the index of its period, so those of the short one are ahead by the difference. */
  private TaIndicatorData[] calculateMacd() {
    TaIndicatorData[] shortData = shortEma.getTaIndicatorData();
    TaIndicatorData[] longData = longEma.getTaIndicatorData();
    TaIndicatorData[] macd = new TaIndicatorData[numberOfDatapoints - longPeriod];
    for (int i = 0; i < macd.length; i++) {
      macd[i] = new TaIndicatorData(longData[i].date,
          shortData[i + longPeriod - shortPeriod].value - longData[i].value);
    }
    return macd;
  }

  private TaIndicatorData[] calculateSignal(TaIndicatorData[] macd) {
    ExponentialMovingAverage signalEma = new ExponentialMovingAverage(signalPeriod, macd.length);
    for (TaIndicatorData data : macd) {
      signalEma.addData(data.date, data.value);
    }
    return signalEma.getTaIndicatorData();
  }

  private TaIndicatorData[] calculateHistogram(TaIndicatorData[] macd, TaIndicatorData[] signal) {
    TaIndicatorData[] histogram = new TaIndicatorData[signal.length];
    for (int i = 0; i < signal.length; i++) {
      histogram[i] = new TaIndicatorData(signal[i].date, macd[i + signalPeriod].value - signal[i].value);
    }
    return histogram;
  }

}
