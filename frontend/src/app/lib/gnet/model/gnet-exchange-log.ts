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
