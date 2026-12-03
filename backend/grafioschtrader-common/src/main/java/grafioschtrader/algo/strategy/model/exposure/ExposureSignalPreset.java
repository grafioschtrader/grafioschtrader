package grafioschtrader.algo.strategy.model.exposure;

import static grafioschtrader.algo.strategy.model.exposure.ExposureSampleFrequency.*;

import java.util.Map;

/**
 * Form templates: only their field values, never the selected template, are persisted. An indicator period counts
 * trading days unless its second argument names weeks ("W") or months ("M"); the frequency only sets the check day.
 */
public enum ExposureSignalPreset {
  SMA_200_DAILY(SAMPLE_DAILY, "PRICE > SMA(200)", "PRICE < SMA(200)", 0),
  SMA_10_MONTH_END(SAMPLE_MONTH_END, "PRICE > SMA(10, \"M\")", "PRICE < SMA(10, \"M\")", 0),
  SMA_200_MONTH_END(SAMPLE_MONTH_END, "PRICE > SMA(200)", "PRICE < SMA(200)", 0),
  SMA_200_BAND_2(SAMPLE_DAILY, "PRICE > SMA(200) * 1.02", "PRICE < SMA(200) * 0.98", 0),
  SMA_50_200_CROSS(SAMPLE_DAILY, "SMA(50) > SMA(200)", "SMA(50) < SMA(200)", 0),
  EMA_200_DAILY(SAMPLE_DAILY, "PRICE > EMA(200)", "PRICE < EMA(200)", 0),
  MOMENTUM_12_MONTH_END(SAMPLE_MONTH_END, "PRICE > CLOSE(12, \"M\")", "PRICE < CLOSE(12, \"M\")", 0),
  SMA_200_HALVE(SAMPLE_DAILY, "PRICE > SMA(200)", "PRICE < SMA(200)", 50),
  SMA_40_WEEK_END(SAMPLE_WEEK_END, "PRICE > SMA(40, \"W\")", "PRICE < SMA(40, \"W\")", 0),
  BREAKOUT_100_VOLA(SAMPLE_DAILY, "PRICE >= HIGHEST(100) AND VOLA(20) < 30", "PRICE <= LOWEST(50)", 0);

  private final Map<String, Object> values;

  ExposureSignalPreset(ExposureSampleFrequency frequency, String enter, String exit, double reduced) {
    values = Map.of("sampleFrequency", frequency, "enterExpression", enter, "exitExpression", exit,
        "investedPercentage", 100.0, "reducedPercentage", reduced);
  }

  public Map<String, Object> fieldValues() {
    return values;
  }
}
