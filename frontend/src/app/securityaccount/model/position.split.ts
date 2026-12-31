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
 * The security accounts to name for a position: those which hold it, and those which sold out only if the report shows
 * closed positions. For a position closed as a whole they are all which once held it.
 *
 * @param position - Position of a holdings report
 * @param includeClosed - Whether the report shows closed positions
 * @returns The accounts; empty for a cash account and in a report that does not join portfolios
 */
export function getHolders(position: SecurityPositionSummary, includeClosed: boolean): PositionAccountUnits[] {
  const accountUnits = position.accountUnits ?? [];
  const holders = accountUnits.filter((account) => includeClosed || account.units !== 0);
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

/**
 * Names of the former holders that a split leaves out although their result is part of the total. Split by portfolio, an
 * account that sold out is not missing as long as another account of its portfolio is shown.
 */
export function getOmittedHolders(
  position: SecurityPositionSummary,
  shown: PositionAccountUnits[],
  perAccount: boolean
): string[] {
  const omitted = (position.accountUnits ?? []).filter(
    (account) =>
      !shown.some((other) =>
        perAccount ? other.idSecurityaccount === account.idSecurityaccount : other.idPortfolio === account.idPortfolio
      )
  );
  return perAccount
    ? omitted.map((account) => `${account.portfolioName} / ${account.securityaccountName}`)
    : onePerPortfolio(omitted).map((account) => account.portfolioName);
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
