import type { PositionAccountUnits } from '../../entities/view/position.account.units';
import type { SecurityPositionGrandSummary } from '../../entities/view/security.position.grand.summary';
import type { SecurityPositionSummary } from '../../entities/view/security.position.summary';

/** One row of a split position: the row its portfolio or security account shows in its own holdings report. */
export type PositionSplitRow = SecurityPositionSummary & {
  idSplit: number;
  portfolioName: string;
  securityaccountName: string;
};

/**
 * The security accounts to name for a position: those which hold it, or for a closed position all which once held it.
 *
 * @param position - Position of a holdings report
 * @returns The accounts; empty for a cash account and in a report that does not join portfolios
 */
export function getHolders(position: SecurityPositionSummary): PositionAccountUnits[] {
  const accountUnits = position.accountUnits ?? [];
  const holders = accountUnits.filter((account) => account.units !== 0);
  return holders.length > 0 ? holders : accountUnits;
}

/** Number of different portfolios among the given security accounts. */
export function countPortfolios(accounts: PositionAccountUnits[]): number {
  return new Set(accounts.map((account) => account.idPortfolio)).size;
}

/** The first security account of each portfolio, in the given order. */
export function onePerPortfolio(accounts: PositionAccountUnits[]): PositionAccountUnits[] {
  return accounts.filter(
    (account, index) => accounts.findIndex((other) => other.idPortfolio === account.idPortfolio) === index
  );
}

/** Finds the row of a security in a holdings report, whatever its grouping is. */
export function findPosition(
  report: SecurityPositionGrandSummary,
  idSecuritycurrency: number
): SecurityPositionSummary | undefined {
  return report.securityPositionGroupSummaryList
    .flatMap((group) => group.securityPositionSummaryList)
    .find((position) => position.security.idSecuritycurrency === idSecuritycurrency);
}
