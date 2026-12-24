package grafioschtrader.types;

/** What the date of a {@link DefectResearchEvent} means. */
public enum DefectResearchDateKind {
  /** The last day on which the instrument was traded. */
  LAST_TRADING_DAY,
  /** The day on which the event took effect. */
  EFFECTIVE,
  /** The source states the day only approximately. */
  APPROXIMATE
}
