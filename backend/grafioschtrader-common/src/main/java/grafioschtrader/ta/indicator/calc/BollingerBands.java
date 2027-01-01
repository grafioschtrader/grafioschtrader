package grafioschtrader.ta.indicator.calc;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import grafioschtrader.ta.TaIndicatorData;
import grafioschtrader.ta.TaIndicators;
import grafioschtrader.ta.TaTraceIndicatorData;

/**
 * Calculates the Bollinger Bands: a simple moving average and, above and below it, a band at a multiple of the standard
 * deviation of the same closing prices.
 * <p>
 * The standard deviation is that of the population (divisor n), as John Bollinger defined it. It is calculated anew for
 * every window instead of being carried along as a running sum of squares, because the rounding errors of such a sum
 * can exceed the deviation of a window of nearly equal prices.
 * </p>
 */
public class BollingerBands {

  public static final String TRACE_LOWER = "BOLLINGER_LOWER";
  public static final String TRACE_UPPER = "BOLLINGER_UPPER";
  public static final String TRACE_MIDDLE = "BOLLINGER_MIDDLE";

  /** The last closing prices, overwritten in turn; their order within the window does not matter. */
  private final double[] window;
  private final double standardDeviations;
  private final List<TaIndicatorData> lower = new ArrayList<>();
  private final List<TaIndicatorData> middle = new ArrayList<>();
  private final List<TaIndicatorData> upper = new ArrayList<>();
  private int count = 0;

  /**
   * @param period             number of closing prices in the window
   * @param standardDeviations distance of the bands from the moving average in standard deviations
   */
  public BollingerBands(int period, double standardDeviations) {
    this.window = new double[period];
    this.standardDeviations = standardDeviations;
  }

  /**
   * Adds the next closing price. The first values are available with the price that fills the window.
   *
   * @param date       the date of the closing price
   * @param closePrice the closing price
   */
  public void addData(LocalDate date, double closePrice) {
    window[count++ % window.length] = closePrice;
    if (count >= window.length) {
      double sum = 0;
      for (double close : window) {
        sum += close;
      }
      double mean = sum / window.length;
      double sumOfSquares = 0;
      for (double close : window) {
        sumOfSquares += (close - mean) * (close - mean);
      }
      double distance = standardDeviations * Math.sqrt(sumOfSquares / window.length);
      lower.add(new TaIndicatorData(date, mean - distance));
      middle.add(new TaIndicatorData(date, mean));
      upper.add(new TaIndicatorData(date, mean + distance));
    }
  }

  /**
   * Returns the calculated series. The upper band directly follows the lower one, so that a chart can fill the area
   * between them.
   *
   * @param parameters the parameters to show behind the name of the indicator
   * @return the lower band, the upper band and the moving average; empty when there were fewer prices than the period
   */
  public List<TaTraceIndicatorData> getTraces(String parameters) {
    return middle.isEmpty() ? List.of()
        : List.of(createTrace(TRACE_LOWER, parameters, lower), createTrace(TRACE_UPPER, parameters, upper),
            createTrace(TRACE_MIDDLE, parameters, middle));
  }

  private TaTraceIndicatorData createTrace(String traceName, String parameters, List<TaIndicatorData> data) {
    return new TaTraceIndicatorData(TaIndicators.BOLLINGER, traceName, parameters,
        data.toArray(TaIndicatorData[]::new));
  }

}
