/**
 * Response DTO for listing simulation tenants.
 */
export interface SimulationTenantInfo {
  idTenant: number;
  tenantName: string;
  idAlgoTop: number;
  algoTopName: string;
  hasTransactions: boolean;
  simulationStartDate?: string | null;
  initializationMode?: SimulationInitializationMode | null;
  requiresRecreation: boolean;
  /** True while a replay is queued or executing; the environment can then neither be entered nor deleted. */
  active: boolean;
  /** Why a replay would be refused, already translated; null when the strategy of the environment is ready. */
  replayBlockedReason?: string | null;
  /** True once a replay was run; from then on only the name of the environment can be changed. */
  replayed: boolean;
}

/**
 * Request DTO for creating a simulation tenant from an AlgoTop strategy.
 */
export interface SimulationTenantCreateDTO {
  idAlgoTop: number;
  tenantName: string;
  simulationStartDate: string;
  initializationMode: SimulationInitializationMode;
  liquidationAssignments?: { [positionKey: string]: number };
  cashBalances?: { [idCashAccount: number]: number };
}

/**
 * Opening ledger policy shared with the backend enum.
 *
 * Corresponds to backend: grafioschtrader-common/src/main/java/grafioschtrader/types/SimulationInitializationMode.java
 */
export enum SimulationInitializationMode {
  COPY_PORTFOLIO = 'COPY_PORTFOLIO',
  MANUAL_CASH = 'MANUAL_CASH',
  LIQUIDATE_TO_CASH = 'LIQUIDATE_TO_CASH'
}

/**
 * What limits the opening date of an environment. All of it is informational: an earlier opening date stays allowed,
 * because opening with cash alone before any price data is a legitimate starting point.
 */
export interface SimulationDateBounds {
  universeFromDate?: string;
  instrumentsWithoutHistory: string[];
  firstTransactionDate?: string;
  unpricedAtOpeningDate: string[];
}

/** Read-only valuation response; creation repeats the server calculation. */
export interface SimulationPreviewDto {
  /**
   * The cash accounts of the environment. `settlesCustodyOf` names the securities account whose custody fees an
   * account settles when the server added it with a zero balance for that reason; it is null for a chosen account.
   */
  accounts: {
    idCashaccount: number;
    name: string;
    currency: string;
    balance: number;
    settlesCustodyOf: string | null;
  }[];
  unresolvedPositions: {
    positionKey: string;
    securityName: string;
    securityaccountName: string;
    currency: string;
    units: number;
    proceeds: number;
  }[];
  /** Problems that prevent the creation. */
  errors: string[];
  /** Translated findings shown before creating; they do not prevent it. */
  warnings: string[];
}
