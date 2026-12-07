package grafioschtrader.types;

/** Document order of the selectable PDF sections and whether each needs a performance period. */
public enum PerformanceReportSection {
  COVER(false), PERFORMANCE_SUMMARY(true), PERFORMANCE_CHARTS(true), ANNUAL_RETURNS(true), PERIOD_WINDOWS(true),
  RISK_COST_METRICS(true), BENCHMARK_COMPARISON(true), HOLDINGS(false), ALLOCATION(false), INCOME_COSTS(true),
  TRANSACTIONS(true), GLOSSARY(false);

  private final boolean period;

  PerformanceReportSection(boolean period) {
    this.period = period;
  }

  public boolean needsPeriod() {
    return period;
  }

  public boolean isContent() {
    return this != COVER && this != GLOSSARY;
  }
}
