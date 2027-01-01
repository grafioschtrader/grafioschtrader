package grafioschtrader.ta.indicator.model;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * Input model of the MACD: the periods of the two exponential moving averages and of the signal line.
 */
public class MacdInputPeriod {

  @Max(value = 999)
  @Min(value = 2)
  @NotNull
  public Integer taShortPeriod;

  @Max(value = 999)
  @Min(value = 2)
  @NotNull
  public Integer taLongPeriod;

  /**
   * Period of the exponential moving average of the MACD line itself.
   */
  @Max(value = 999)
  @Min(value = 2)
  @NotNull
  public Integer taSignalPeriod;

  public MacdInputPeriod() {
  }

  public MacdInputPeriod(Integer taShortPeriod, Integer taLongPeriod, Integer taSignalPeriod) {
    this.taShortPeriod = taShortPeriod;
    this.taLongPeriod = taLongPeriod;
    this.taSignalPeriod = taSignalPeriod;
  }

}
