import type { Security } from '../../entities/security';

/**
 * A holding of the client that is still open although its security ended before today. The period performance cannot
 * value any later day while it is open, and the calendar of missing prices marks none of these days.
 * Response row of `GET /api/holding/openafteractiveto`.
 */
export interface OpenPositionAfterActiveTo {
  security: Security;
  idPortfolio: number;
  portfolioName: string;
  idSecuritycashAccount: number;
  securityaccountName: string;
  /** Units still held; negative for a short position. */
  holdings: number;
  /** Securities account and security joined by a hyphen. */
  rowKey: string;
}
