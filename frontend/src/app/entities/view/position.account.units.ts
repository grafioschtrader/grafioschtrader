/**
 * The part of a position over several portfolios that lies in one security account.
 *
 * Corresponds to the backend record grafioschtrader.reportviews.securityaccount.PositionAccountUnits.
 */
export interface PositionAccountUnits {
  idPortfolio: number;
  portfolioName: string;
  idSecurityaccount: number;
  securityaccountName: string;
  /** Split adjusted units, 0 when the security account no longer holds any. */
  units: number;
}
