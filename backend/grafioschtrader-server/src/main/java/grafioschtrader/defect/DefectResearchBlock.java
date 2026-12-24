package grafioschtrader.defect;

/** Why an administrator cannot have the cause of an instrument's defects researched. */
public enum DefectResearchBlock {
  /** A currency pair, a private security or one without a valid ISIN. */
  NOT_PUBLIC_ISIN,
  /** A recorded ISIN change or merger already explains the defects. */
  ACTION_RECORDED,
  /** An open hint to a security action has to be settled first. */
  OPEN_HINT,
  /** No connector is defective, only the product link for example. */
  NO_CONNECTOR_DEFECT
}
