package grafiosch.gnet;

/**
 * Period types for GTNet exchange log aggregation.
 *
 * Defines the granularity of log entries from individual requests to yearly aggregates. Used to configure how GTNet
 * exchange logs are consolidated for storage and reporting.
 */
public enum GNetExchangeLogPeriodType {
  /** Individual log entry per request/response */
  INDIVIDUAL((byte) 0),
  /** Daily aggregated log entries */
  DAILY((byte) 1),
  /** Weekly aggregated log entries */
  WEEKLY((byte) 2),
  /** Monthly aggregated log entries */
  MONTHLY((byte) 3),
  /** Yearly aggregated log entries */
  YEARLY((byte) 4);

  private final byte value;

  private GNetExchangeLogPeriodType(byte value) {
    this.value = value;
  }

  public byte getValue() {
    return this.value;
  }

  /**
   * Looks up a period type by its byte value.
   *
   * @param value the byte value to look up
   * @return the corresponding GNetExchangeLogPeriodType, or INDIVIDUAL if not found
   */
  public static GNetExchangeLogPeriodType getGNetExchangeLogPeriodType(byte value) {
    for (GNetExchangeLogPeriodType periodType : GNetExchangeLogPeriodType.values()) {
      if (periodType.getValue() == value) {
        return periodType;
      }
    }
    return INDIVIDUAL;
  }
}
