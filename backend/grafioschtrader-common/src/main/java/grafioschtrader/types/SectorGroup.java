package grafioschtrader.types;

import java.util.Map;

/** Dominant sector of a position. Declaration order is the sort order of the grouped position report. */
public enum SectorGroup {
  ENERGY, MATERIALS, INDUSTRIALS, CONSUMER_CYCLICAL, CONSUMER_DEFENSIVE, HEALTH_CARE, FINANCIALS, TECHNOLOGY,
  COMMUNICATION, UTILITIES, REAL_ESTATE, DIVERSIFIED,
  /** Direct obligations of a state, including those held through a fund. */
  SOVEREIGN, GOVERNMENT_RELATED, CORPORATE_UNSPECIFIED,
  /** Includes cash held inside a fund and other non-equity constituents. */
  NON_EQUITY,
  /** No sector could be assigned to this part of the position. */
  UNCLASSIFIED;

  /**
   * Groups a position by the unique largest absolute sector weight. Short exposure counts towards the size of a sector
   * just like long exposure.
   *
   * @param weights      signed weights from the profile, null or empty for an unclassified position
   * @param minimumShare minimum fraction of gross exposure required for a dominant sector
   * @return the dominant sector including residuals, or DIVERSIFIED when there is no unique qualifying sector
   */
  public static SectorGroup dominant(Map<EconomicSector, Double> weights, double minimumShare) {
    if (weights == null || weights.isEmpty()) {
      return UNCLASSIFIED;
    }
    EconomicSector largest = null;
    double maximum = 0.0;
    double gross = 0.0;
    for (var entry : weights.entrySet()) {
      double size = Math.abs(entry.getValue());
      gross += size;
      if (size > maximum) {
        maximum = size;
        largest = entry.getKey();
      } else if (size == maximum) {
        largest = null;
      }
    }
    return largest != null && maximum / gross >= minimumShare ? valueOf(largest.name()) : DIVERSIFIED;
  }
}
