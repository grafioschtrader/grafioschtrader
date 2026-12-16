/** Read-only result of POST /ppimport/analyze. PP identifiers remain stable across uploads. */
export interface PpAnalysisResult {
  format: string;
  version: number;
  baseCurrency: string;
  counts: { type: string; count: number; operations: string }[];
  portfolios: PpProposal[];
  securities: PpInstrumentMatch[];
  missingPairs: string[];
  ignored: { label: string; count: number }[];
  shortfalls: { entity: string; required: number; available: number }[];
  findings: { error: boolean; source: string; message: string }[];
}

export interface PpProposal {
  name: string;
  currency: string;
  frequentCurrency?: string;
  accounts: {
    uuid: string;
    name: string;
    depot: boolean;
    currency?: string;
    balance?: number;
    negative: boolean;
    retired: boolean;
  }[];
}

export interface PpInstrumentMatch {
  uuid: string;
  name: string;
  currency: string;
  isin: string;
  ticker: string;
  wkn: string;
  targetCurrency: string;
  candidates: { idSecuritycurrency: number; name: string; currency: string; proposed: boolean }[];
  split: { original: number; adjusted: number; undecided: number; proposal?: string };
}
