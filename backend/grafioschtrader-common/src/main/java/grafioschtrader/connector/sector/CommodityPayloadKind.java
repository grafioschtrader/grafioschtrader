package grafioschtrader.connector.sector;

/** Shape of the raw commodity exposure payload supplied by a commodity connector. */
public enum CommodityPayloadKind {
  /** Individual commodity futures contracts as a percentage of fund NAV (for example Invesco US DBC). */
  FUTURES_POSITIONS,
  /**
   * Complete level-1 commodity group breakdown combined with optional top-N individual commodities (for example L&G).
   */
  GROUP_AND_TOP_TYPES,
  /** Single commodity type or commodity group classification key (for example SIX, justETF, extraETF). */
  SINGLE_CLASSIFICATION
}
