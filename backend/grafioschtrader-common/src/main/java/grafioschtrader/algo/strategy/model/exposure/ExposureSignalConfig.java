package grafioschtrader.algo.strategy.model.exposure;

/**
 * Historical exposure configuration. Executable validation belongs to ExposureSignalConfigValidator in the server;
 * fields deliberately remain nullable so an inactive draft can be saved. How far a controlled leaf is invested or
 * reduced is not part of it: the signal moves the leaf to the upper limit of its allocation range when invested and to
 * the lower limit when reduced (AlgoAllocationRange.signalLeafRange).
 */
public class ExposureSignalConfig {
  private ExposureSignalBinding signalBinding;
  private Integer idReferenceSecurity;
  private ExposureSampleFrequency sampleFrequency;
  @jakarta.validation.constraints.Size(max = 500)
  private String enterExpression;
  @jakarta.validation.constraints.Size(max = 500)
  private String exitExpression;

  public ExposureSignalBinding getSignalBinding() {
    return signalBinding;
  }

  public void setSignalBinding(ExposureSignalBinding value) {
    signalBinding = value;
  }

  public Integer getIdReferenceSecurity() {
    return idReferenceSecurity;
  }

  public void setIdReferenceSecurity(Integer value) {
    idReferenceSecurity = value;
  }

  public ExposureSampleFrequency getSampleFrequency() {
    return sampleFrequency;
  }

  public void setSampleFrequency(ExposureSampleFrequency value) {
    sampleFrequency = value;
  }

  public String getEnterExpression() {
    return enterExpression;
  }

  public void setEnterExpression(String value) {
    enterExpression = value;
  }

  public String getExitExpression() {
    return exitExpression;
  }

  public void setExitExpression(String value) {
    exitExpression = value;
  }
}
