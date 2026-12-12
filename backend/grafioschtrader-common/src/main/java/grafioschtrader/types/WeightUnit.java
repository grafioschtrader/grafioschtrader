package grafioschtrader.types;

/** Unit shared by the positions, sector weights and asset split of one composition answer. */
public enum WeightUnit {
  PERCENT, FRACTION;

  /** Converts the provider's figure into a fraction of the stated basis. */
  public double toFraction(double weight) {
    return this == PERCENT ? weight / 100.0 : weight;
  }
}
