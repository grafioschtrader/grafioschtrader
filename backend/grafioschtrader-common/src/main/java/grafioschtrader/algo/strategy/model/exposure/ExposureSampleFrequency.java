package grafioschtrader.algo.strategy.model.exposure;

/**
 * The sessions on which a historical exposure signal is checked: every session, or the last one of each week or month.
 * It does not change what an indicator counts; {@code SMA(200)} always means 200 trading days.
 */
public enum ExposureSampleFrequency {
  SAMPLE_DAILY, SAMPLE_WEEK_END, SAMPLE_MONTH_END
}
