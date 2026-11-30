package grafioschtrader.algo.strategy.model.exposure;

/** Run-local state; UNKNOWN never permits an automatic initial purchase. */
public enum ExposureRegime {
  UNKNOWN, INVESTED, REDUCED
}
