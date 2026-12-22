import type { CommodityGroupName } from './commodity.group';

/**
 * Individual commodity or group remainder within a CommodityGroup.
 *
 * Corresponds to backend: grafioschtrader-common/src/main/java/grafioschtrader/types/CommodityType.java
 */
export enum CommodityType {
  GOLD = 10,
  SILVER = 11,
  PLATINUM = 12,
  PALLADIUM = 13,
  WTI_CRUDE = 20,
  BRENT_CRUDE = 21,
  CRUDE_OIL = 22,
  NATURAL_GAS = 23,
  HEATING_OIL = 24,
  GAS_OIL = 25,
  GASOLINE = 26,
  COPPER = 30,
  ALUMINUM = 31,
  ZINC = 32,
  NICKEL = 33,
  LEAD = 34,
  TIN = 35,
  CORN = 40,
  WHEAT = 41,
  SOYBEANS = 42,
  SUGAR = 43,
  COFFEE = 44,
  COCOA = 45,
  COTTON = 46,
  CATTLE = 50,
  LEAN_HOGS = 51,
  OTHER = 90
}

export type CommodityTypeName = keyof typeof CommodityType;

/** Valid types per commodity group, with OTHER last for economic groups and sole option for residual groups. */
export const COMMODITY_TYPES_BY_GROUP: Record<CommodityGroupName, readonly CommodityTypeName[]> = {
  PRECIOUS_METALS: ['GOLD', 'SILVER', 'PLATINUM', 'PALLADIUM', 'OTHER'],
  ENERGY: ['WTI_CRUDE', 'BRENT_CRUDE', 'CRUDE_OIL', 'NATURAL_GAS', 'HEATING_OIL', 'GAS_OIL', 'GASOLINE', 'OTHER'],
  INDUSTRIAL_METALS: ['COPPER', 'ALUMINUM', 'ZINC', 'NICKEL', 'LEAD', 'TIN', 'OTHER'],
  AGRICULTURE: ['CORN', 'WHEAT', 'SOYBEANS', 'SUGAR', 'COFFEE', 'COCOA', 'COTTON', 'OTHER'],
  LIVESTOCK: ['CATTLE', 'LEAN_HOGS', 'OTHER'],
  NON_COMMODITY: ['OTHER'],
  UNCLASSIFIED: ['OTHER']
};

/** Returns the valid commodity types for the given group. */
export function commodityTypesForGroup(group: string): readonly CommodityTypeName[] {
  return COMMODITY_TYPES_BY_GROUP[group as CommodityGroupName] ?? ['OTHER'];
}

/**
 * Resolves the translation key of a commodity type row. For an economic group's OTHER remainder, uses the dedicated
 * five-key remainder label (e.g. COMMODITY_OTHER_ENERGY) instead of concatenating words.
 */
export function commodityTypeLabelKey(
  group: CommodityGroupName | string | null | undefined,
  type: CommodityTypeName | string | null | undefined
): string {
  if (type === 'OTHER') {
    switch (group) {
      case 'PRECIOUS_METALS':
      case 'ENERGY':
      case 'INDUSTRIAL_METALS':
      case 'AGRICULTURE':
      case 'LIVESTOCK':
        return `COMMODITY_OTHER_${group}`;
      default:
        return 'OTHER';
    }
  }
  return type ?? 'OTHER';
}
