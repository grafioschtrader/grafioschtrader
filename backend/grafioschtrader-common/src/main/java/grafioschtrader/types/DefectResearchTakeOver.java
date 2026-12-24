package grafioschtrader.types;

/** The dialog in which an administrator takes over a proved {@link DefectResearchEvent}. */
public enum DefectResearchTakeOver {
  /** The security ends: its editor with the active until date. */
  ACTIVE_TO_DATE,
  /** The security stays because a tenant needs it, or because it may be traded again: instrument without price data. */
  NO_PRICE_DATA,
  /** The editor of the security without a changed value, to choose another exchange and connector. */
  EDIT
}
