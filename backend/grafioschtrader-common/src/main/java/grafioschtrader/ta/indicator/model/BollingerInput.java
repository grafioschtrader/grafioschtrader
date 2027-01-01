package grafioschtrader.ta.indicator.model;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/**
 * Input model of the Bollinger Bands: the window of the moving average and the width of the bands.
 */
public class BollingerInput {

  /**
   * Number of closing prices for both the moving average and the standard deviation.
   */
  @Max(value = 999)
  @Min(value = 2)
  @NotNull
  public Integer taPeriod;

  /**
   * Distance of the upper and the lower band from the moving average, in standard deviations.
   */
  @DecimalMin("0.1")
  @DecimalMax("10")
  @NotNull
  public Double taStandardDeviations;

  public BollingerInput() {
  }

  public BollingerInput(Integer taPeriod, Double taStandardDeviations) {
    this.taPeriod = taPeriod;
    this.taStandardDeviations = taStandardDeviations;
  }

}
