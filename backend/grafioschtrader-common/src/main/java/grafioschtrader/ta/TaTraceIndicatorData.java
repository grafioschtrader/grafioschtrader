package grafioschtrader.ta;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = """
    Represents a single data trace for a technical indicator to be displayed on a chart.
    Some technical indicators might produce multiple traces (e.g., MACD which has a MACD line, a signal line, and a histogram).
    Each trace corresponds to a specific calculation or component of an indicator.""")
public class TaTraceIndicatorData {
  @Schema(description = "The specific technical indicator this trace belongs to (e.g., SMA, EMA). Defines the type of calculation performed.")
  public TaIndicators taIndicator;

  @Schema(description = """
      Identifies the trace within its indicator. An indicator with one kind of line uses the name of the enum, e.g. SMA;
      the others name their parts, e.g. MACD, MACD_SIGNAL and MACD_HISTOGRAM. The client chooses the appearance by it.""")
  public String traceName;

  @Schema(description = """
      The parameters this trace was calculated with, as shown in brackets behind its name. For example "20" for an
      SMA(20) or "12, 26" for a MACD line. Null for a trace without parameters of its own, such as the MACD histogram.""")
  public String parameters;

  @Schema(description = """
      An array of individual data points for this indicator trace.
      Each entry typically contains a date and the calculated indicator value for that date.""")
  public TaIndicatorData[] taIndicatorData;

  public TaTraceIndicatorData(TaIndicators taIndicator, String traceName, String parameters,
      TaIndicatorData[] taIndicatorData) {
    this.taIndicator = taIndicator;
    this.traceName = traceName;
    this.parameters = parameters;
    this.taIndicatorData = taIndicatorData;
  }

}
