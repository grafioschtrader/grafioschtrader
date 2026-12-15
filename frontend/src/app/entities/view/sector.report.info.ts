/** Number of positions affected by one warning of a sector report and their signed value in the main currency. */
export interface SectorAffected {
  count: number;
  amount: number;
}

/** Positions that could not be valued on the requested date. */
export interface SectorPriceMissing {
  count: number;
  names: string[];
}

/**
 * Publication dates and quality warnings of the sector classification used by a report. The server writes these
 * fields at the top level of the dominant-sector grouping and of the sector allocation.
 */
export interface SectorReportInfo {
  /** Oldest as-of date of the profiles used; absent when no used profile carries a date. */
  asOfFrom?: string | null;
  /** Newest as-of date of the profiles used. */
  asOfTo?: string | null;
  undatedOrStale: SectorAffected;
  /** Funds whose holdings are published while their replication method is not confirmed. */
  unconfirmed: SectorAffected;
  needsConfirmation: SectorAffected;
  recomputePending: SectorAffected;
  priceMissing: SectorPriceMissing;
  /** Translated note for a past valuation date: today's classification and composition were used. */
  historyNote?: string | null;
  /** Product hyperlink of every held security that has one, keyed by the id of the security. */
  productLinks: Record<number, string>;
}
