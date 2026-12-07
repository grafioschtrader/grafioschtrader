import type { Security } from '../../entities/security';

/**
 * A security that at least one main client traded outside its active range or still holds after its end.
 * Response row of `GET /api/securityoutsideactiverange`.
 */
export interface SecurityOutsideActiveRange {
  security: Security;
  idSecuritycurrency: number;
  /** Earliest transaction date outside the range; null when the security has only open positions after the end. */
  firstOutsideDate: string | null;
  /** Latest transaction date outside the range; null when the security has only open positions after the end. */
  lastOutsideDate: string | null;
  countTransactionBefore: number;
  countTransactionAfter: number;
  countOpenPosition: number;
  countTenant: number;
  /** Largest number of days a transaction lies outside the active range; null with open positions only. */
  maxDaysOutside: number | null;
  /** Days the earliest transaction lies before the active from date; null without such a transaction. */
  daysBeforeStart: number | null;
  /** Days the latest transaction lies after the active until date; null without such a transaction. */
  daysAfterEnd: number | null;
}

/**
 * One transaction of a client outside the active range of a security, or one of its positions still open after the
 * end. The kind is the name of the backend enum `ActiveRangeDeviationKind`, which is only translated here.
 */
export interface OutsideActiveRangeDetail {
  kind: 'BEFORE_START' | 'AFTER_END' | 'OPEN_AFTER_END';
  idTransaction: number | null;
  idTenant: number;
  tenantName: string;
  /** Nicknames of the users with write access, the recipients of a notice. */
  nicknames: string;
  date: string;
  transactionType: string | null;
  units: number;
  quotation: number | null;
  portfolioName: string | null;
  securityaccountName: string | null;
  rowKey: string;
}

/** Notice as the first user of a client with write access would receive it, without the note of the administrator. */
export interface OutsideActiveRangeNotice {
  subject: string;
  body: string;
  nicknames: string;
}

/** Clients to notify about one security and the optional note of the administrator. */
export interface OutsideActiveRangeNoticeRequest {
  idTenants: number[];
  note: string | null;
}

/** Outcome of sending the notice. */
export interface OutsideActiveRangeNoticeResult {
  sentUsers: number;
  failedTenantNames: string[];
}

/** Opens the notice dialog for one security and the clients that shall receive the notice. */
export interface OutsideActiveRangeNoticeParam {
  security: Security;
  /** Client id and name with the nicknames of its recipients, one entry per client. */
  recipients: { idTenant: number; tenantName: string; nicknames: string }[];
}

/** Proposal of the server for moving the active until date to the transactions after the end. */
export interface ActiveToExtension {
  currentActiveToDate: string;
  activeToDate: string;
  close: number | null;
}

/** New active until date and close of the prices added up to it. */
export interface ActiveToExtensionRequest {
  activeToDate: string;
  close: number;
}

export interface ActiveToExtensionResult {
  addedQuotes: number;
}

/** Input of the dialog that extends the active until date of one security. */
export interface ActiveToExtensionParam {
  idSecuritycurrency: number;
  proposal: ActiveToExtension;
}
