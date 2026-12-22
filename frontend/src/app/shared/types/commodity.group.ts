/**
 * First-level commodity category or residual weight of a commodity position.
 *
 * Corresponds to backend: grafioschtrader-common/src/main/java/grafioschtrader/types/CommodityGroup.java
 */
export enum CommodityGroup {
  PRECIOUS_METALS = 1,
  ENERGY = 2,
  INDUSTRIAL_METALS = 3,
  AGRICULTURE = 4,
  LIVESTOCK = 5,
  NON_COMMODITY = 90,
  UNCLASSIFIED = 99
}

export type CommodityGroupName = keyof typeof CommodityGroup;

/** The five economic commodity groups in reporting order. */
export const ECONOMIC_COMMODITY_GROUPS: readonly CommodityGroupName[] = [
  'PRECIOUS_METALS',
  'ENERGY',
  'INDUSTRIAL_METALS',
  'AGRICULTURE',
  'LIVESTOCK'
];

/** All commodity groups in declaration order. */
export const ALL_COMMODITY_GROUPS: readonly CommodityGroupName[] = [
  ...ECONOMIC_COMMODITY_GROUPS,
  'NON_COMMODITY',
  'UNCLASSIFIED'
];

/** Whether a commodity group represents one of the five economic commodity groups. */
export function isEconomicCommodityGroup(group: string | null | undefined): group is CommodityGroupName {
  return group != null && ECONOMIC_COMMODITY_GROUPS.includes(group as CommodityGroupName);
}
