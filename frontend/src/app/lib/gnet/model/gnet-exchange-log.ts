import { GNetExchangeKindType } from './gnet';

/**
 * Period types for GTNet exchange log aggregation.
 */
export enum GNetExchangeLogPeriodType {
  INDIVIDUAL = 0,
  DAILY = 1,
  WEEKLY = 2,
  MONTHLY = 3,
  YEARLY = 4
}

/**
 * Node in the exchange log tree structure.
 */
export interface GNetExchangeLogNode {
  label: string;
  periodType: GNetExchangeLogPeriodType;
  periodStart: string;
  entitiesSent: number;
  entitiesUpdated: number;
  entitiesInResponse: number;
  requestCount: number;
  children?: GNetExchangeLogNode[];
}

/**
 * Tree structure for GTNet exchange log display.
 * Represents log data for one GTNet, containing supplier and consumer statistics.
 */
export interface GNetExchangeLogTree {
  idGNet: number;
  domainRemoteName: string;
  supplierTotal: GNetExchangeLogNode;
  consumerTotal: GNetExchangeLogNode;
}

/**
 * Tab configuration for the exchange log tab menu.
 * Maps GNetExchangeKindType to translation keys.
 */
export const EXCHANGE_LOG_TABS: { entityKind: GNetExchangeKindType; labelKey: string }[] = [
  { entityKind: GNetExchangeKindType.LAST_PRICE, labelKey: 'LAST_PRICE' },
  { entityKind: GNetExchangeKindType.HISTORICAL_PRICES, labelKey: 'HISTORICAL_PRICES' },
  { entityKind: GNetExchangeKindType.SECURITY_METADATA, labelKey: 'SECURITY_METADATA' }
];
