package grafioschtrader.algo.strategy.model.exposure;

/**
 * Historical exposure configuration. Executable validation belongs to ExposureSignalConfigValidator in the server;
 * fields deliberately remain nullable so an inactive draft can be saved.
 */
public class ExposureSignalConfig {
  private ExposureSignalBinding signalBinding;
  private Integer idReferenceSecurity;
  private ExposureSampleFrequency sampleFrequency;
  private String enterExpression;
  private String exitExpression;
  private Double investedPercentage = 100.0;
  private Double reducedPercentage = 0.0;

  public ExposureSignalBinding getSignalBinding() { return signalBinding; }
  public void setSignalBinding(ExposureSignalBinding value) { signalBinding = value; }
  public Integer getIdReferenceSecurity() { return idReferenceSecurity; }
  public void setIdReferenceSecurity(Integer value) { idReferenceSecurity = value; }
  public ExposureSampleFrequency getSampleFrequency() { return sampleFrequency; }
  public void setSampleFrequency(ExposureSampleFrequency value) { sampleFrequency = value; }
  public String getEnterExpression() { return enterExpression; }
  public void setEnterExpression(String value) { enterExpression = value; }
  public String getExitExpression() { return exitExpression; }
  public void setExitExpression(String value) { exitExpression = value; }
  public Double getInvestedPercentage() { return investedPercentage; }
  public void setInvestedPercentage(Double value) { investedPercentage = value; }
  public Double getReducedPercentage() { return reducedPercentage; }
  public void setReducedPercentage(Double value) { reducedPercentage = value; }
}
