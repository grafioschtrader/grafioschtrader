package grafioschtrader.types;

/** Classification of a constituent before its weight is assigned to a sector. */
public enum HoldingType {
  EQUITY, BOND, CONVERTIBLE_BOND,
  /** Includes cash held inside a fund and other non-equity constituents. */
  NON_EQUITY, FUND;

  /** Bond sector labels have their own provider vocabulary, independent of the equity classifications. */
  public String sectorDataset() {
    return this == BOND || this == CONVERTIBLE_BOND ? "bondSector" : "sector";
  }
}
