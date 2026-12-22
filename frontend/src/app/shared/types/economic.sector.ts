/**
 * Economic sectors, debt issuer categories and the two residual weights of a portfolio.
 *
 * Corresponds to backend: grafioschtrader-common/src/main/java/grafioschtrader/types/EconomicSector.java
 */
export enum EconomicSector {
  ENERGY = 1,
  MATERIALS = 2,
  INDUSTRIALS = 3,
  CONSUMER_CYCLICAL = 4,
  CONSUMER_DEFENSIVE = 5,
  HEALTH_CARE = 6,
  FINANCIALS = 7,
  TECHNOLOGY = 8,
  COMMUNICATION = 9,
  UTILITIES = 10,
  REAL_ESTATE = 11,
  SOVEREIGN = 80,
  GOVERNMENT_RELATED = 81,
  CORPORATE_UNSPECIFIED = 82,
  NON_EQUITY = 90,
  UNCLASSIFIED = 99
}

export type EconomicSectorName = keyof typeof EconomicSector;

/** Categories available only for debt, independent of the eleven business sectors. */
export const DEBT_ONLY_SECTORS: readonly EconomicSectorName[] = [
  'SOVEREIGN',
  'GOVERNMENT_RELATED',
  'CORPORATE_UNSPECIFIED'
];
