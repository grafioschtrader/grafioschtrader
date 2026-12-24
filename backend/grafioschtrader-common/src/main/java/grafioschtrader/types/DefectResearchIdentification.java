package grafioschtrader.types;

/** By what a source names the security. */
public enum DefectResearchIdentification {
  ISIN, CUSIP,
  /** A newer number of the same issuer, beside the name and the ticker of the security. */
  NEW_NUMBER, TICKER, NAME
}
