import { BaseID } from '../../../lib/entities/base.id';
import { Security } from '../../../entities/security';
import type { GTNetSecurityImpGap } from './gtnet-security-imp-gap';

/**
 * Position entity representing a single security to be imported via GTNet.
 * Each position contains identification data (ISIN, ticker symbol) and currency.
 */
export class GTNetSecurityImpPos implements BaseID {
  idGtNetSecurityImpPos: number | null = null;
  idGtNetSecurityImpHead: number | null = null;
  isin: string | null = null;
  tickerSymbol: string | null = null;
  currency: string | null = null;
  security: Security | null = null;
  /** True when the import created the linked security itself; only then it can be deleted through the position. */
  securityCreatedByImport = false;

  /**
   * List of gaps (mismatches) identified during the last GTNet import attempt.
   * Contains details about what didn't match (asset class, connectors), also when a security was created or
   * linked nevertheless. A connector gap is missing once the security has a connector for this feed.
   */
  gaps: GTNetSecurityImpGap[] | null = null;

  getId(): number | null {
    return this.idGtNetSecurityImpPos;
  }
}
