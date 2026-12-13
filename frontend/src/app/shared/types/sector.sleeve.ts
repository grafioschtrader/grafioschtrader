/**
 * Asset class portion of a published sector weight.
 *
 * Corresponds to backend: grafioschtrader-common/src/main/java/grafioschtrader/types/SectorSleeve.java
 */
export enum SectorSleeve {
  HELD = 0,
  EQUITIES = 1,
  FIXED_INCOME = 2,
  CONVERTIBLE_BOND = 3
}

export type SectorSleeveName = keyof typeof SectorSleeve;
