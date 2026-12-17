/** Analysis of an uploaded Portfolio Performance snapshot for the current tenant. */
export interface PpAnalysisResult {
  /** Container and encoding detected by the reader. */
  format: string;
  zone: string | null;
  /** PP file schema version. */
  version: number;
  /** Reporting currency suggested for new portfolios. */
  baseCurrency: string;
  /** Valid editor options and dependencies for the current grouping. */
  options: {
    /** Trading plans visible to the user. */
    plans: PpOption[];
    /** Cost basis overrides. An empty choice inherits the tenant setting. */
    methods: PpOption[];
    /** Share bases for historical splits. */
    splits: PpOption[];
    /** Supported interpretations of PP bond quantities. */
    bonds: PpOption[];
    /** Server-calculated controls after applying portfolio merges. */
    layout: {
      /** One row per original component, in proposal order. */
      groups: {
        /** Stable key independent of table sorting. */
        id: string;
        /** All original account identifiers in canonical order. */
        members: string[];
        /** Destination group or null for an independent portfolio. */
        merge: string | null;
        /** Permitted roots excluding this group. */
        targets: PpOption[];
      }[];
      /** Securities accounts and their eligible settlement accounts. */
      depots: {
        /** PP depot UUID. */
        id: string;
        /** Display name within the source portfolio. */
        name: string;
        /** Retained selection or required PP reference. */
        settlement: string | null;
        /** Cash accounts allowed by the server. */
        accounts: PpOption[];
      }[];
      /** Ambiguities requiring a choice between cash accounts of the same currency. */
      connections: {
        /** PP depot UUID. */
        depot: string;
        /** Depot label for the connection. */
        name: string;
        /** Currency shared by the alternatives. */
        currency: string;
        /** Retained choice if still valid. */
        cash: string | null;
        /** Available cash accounts in the merged portfolio. */
        accounts: PpOption[];
      }[];
    };
  };
  /** Linked PP entries counted once per operation. */
  counts: {
    /** PP booking category. */
    type: string;
    /** Number of grouped entries. */
    count: number;
    /** GT booking legs produced by one source operation. */
    operations: string;
  }[];
  /** Connected components before optional merges. */
  portfolios: PpProposal[];
  /** Securities used by bookings or watchlists. */
  securities: PpInstrumentMatch[];
  /** Exchange rates requiring a new shared currency pair. */
  missingPairs: string[];
  /** Source records deliberately excluded from import. */
  ignored: {
    /** Localized exclusion category. */
    label: string;
    /** Excluded source rows. */
    count: number;
  }[];
  /** Entity limits exceeded by the proposed new rows. */
  shortfalls: {
    /** Entity subject to the limit. */
    entity: string;
    /** Additional rows needed. */
    required: number;
    /** Remaining capacity for the current user. */
    available: number;
  }[];
  /** Localized diagnostics for the proposed choices. */
  findings: {
    /** True for blocking errors. */
    error: boolean;
    /** Source identifier or context. */
    source: string;
    /** Translated detail for the user. */
    message: string;
    /** Diagnostic category when supplied by the analyser. */
    code: string | null;
  }[];
}

/** Accounts that must remain together because of references or trades. */
export interface PpProposal {
  /** Suggested unique portfolio name. */
  name: string;
  /** Suggested portfolio currency. */
  currency: string;
  /** Most frequent cash account currency, absent for a standalone depot. */
  frequentCurrency: string | null;
  /** Original account balances and diagnostic flags. */
  accounts: {
    /** Stable source account identifier. */
    uuid: string;
    /** Account label disambiguated within its group. */
    name: string;
    /** Distinguishes securities accounts from cash accounts. */
    depot: boolean;
    /** Cash account denomination. */
    currency: string | null;
    /** Closing balance in major currency units for cash accounts. */
    balance: number | null;
    /** Whether the balance fell below zero at any time. */
    negative: boolean;
    /** Account was retired in PP. */
    retired: boolean;
    /** Reference cash account of a depot. */
    reference: string | null;
    platform: string | null;
    completion: PpCashCompletion | null;
  }[];
}

/** A PP instrument, its visible listings and evidence for share and bond choices. */
export interface PpInstrumentMatch {
  feed: string | null;
  excludable: boolean;
  /** The source leaves the listing currency open, so a listing in any currency may be chosen. */
  currencyOpen?: boolean;
  /** Trading venue named by the source, empty when unknown. */
  exchange?: string;
  /** PP security identifier shared by bookings and watchlists. */
  uuid: string;
  /** Source security name. */
  name: string;
  /** Required listing currency. */
  currency: string;
  /** International identifier for matching. */
  isin: string;
  /** Symbol used as a search hint. */
  ticker: string;
  /** German identifier available as a manual search hint. */
  wkn: string;
  /** Whether a bond denomination decision is required. */
  bond: boolean;
  /** Unmapped watchlist-only entries may be skipped. */
  watchOnly: boolean;
  /** Comparison of historical bookings with market prices. */
  ratios: {
    /** Original booking identifier. */
    uuid: string;
    /** ISO booking date. */
    date: string;
    /** Gross amount divided by market value, null when a quote is unavailable. */
    factor: number | null;
  }[];
  /** Counter currency for a PP exchange rate. */
  targetCurrency: string;
  /** Visible securities including cross-currency hints. */
  candidates: {
    /** GT listing key used for selection only. */
    idSecuritycurrency: number;
    /** Display name of the GT listing. */
    name: string;
    /** Listing currency. */
    currency: string;
    /** Eligible exact match or explicitly selected listing. */
    proposed: boolean;
  }[];
  /** Historical evidence for the basis of PP share quantities. */
  split: {
    /** Bookings consistent with the original quantities. */
    original: number;
    /** Bookings consistent with adjusted quantities. */
    adjusted: number;
    /** Bookings without enough evidence to choose a basis. */
    undecided: number;
    /** Suggested basis, null for a tie or missing evidence. */
    proposal: string | null;
  };
}

/** Generated movements in account currency, with positive withdrawal totals. */
export interface PpCashCompletion {
  fundingCount: number;
  fundingSum: number;
  depositCount: number;
  depositSum: number;
  withdrawalCount: number;
  withdrawalSum: number;
}

/** A server-supplied choice for a native GT editor. */
export interface PpOption {
  /** Stable submitted key. */
  key: string;
  /** Localized label. */
  value: string;
}

/** Choices submitted with the original file for a dry run and its matching import. */
export interface PpImportMapping {
  /** Portfolio choices keyed by the original component membership. */
  groups: {
    /** Sorted original account UUIDs. */
    members: string[];
    /** Desired portfolio name. */
    name: string;
    /** Reporting currency. */
    currency: string;
    /** Optional cost basis override. */
    method: string | null;
    /** Membership of the selected destination component. */
    merge: string[] | null;
  }[];
  /** Securities account configuration. */
  depots: {
    /** Source depot identifier. */
    uuid: string;
    /** Selected GT plan. */
    plan: number | null;
    /** Reference or selected cash account. */
    settlement: string | null;
    /** Explicit cash account assignments by currency. */
    connected: string[];
  }[];
  /** Instrument choices for bookings and mapped watchlist members. */
  securities: {
    /** Source instrument identifier. */
    uuid: string;
    /** Selected GT listing. */
    idSecuritycurrency: number | null;
    /** Share basis for historical splits. */
    split: string | null;
    /** Bond quantity interpretation. */
    bond: string | null;
    exclude?: boolean | null;
  }[];
}

/** Outcome of a rolled-back check or a committed import. */
export interface PpImportReport {
  accounts: PpProposal['accounts'];
  /** Whether every operation succeeded. */
  success: boolean;
  /** Whether the transaction was deliberately rolled back. */
  dryRun: boolean;
  /** Single-use receipt for importing the same upload and choices. */
  verification: string | null;
  /** New portfolios after commit. */
  portfolioIds: number[];
  /** New watchlists after commit. */
  watchlistIds: number[];
  /** Prices added or planned by the run. */
  priceCount: number;
  /** Diagnostics for the final choices. */
  findings: PpAnalysisResult['findings'];
  /** One result for each processed source booking. */
  rows: {
    /** PP transaction identifier. */
    uuid: string;
    /** ISO booking date. */
    date: string;
    /** Original PP booking category. */
    type: string;
    /** Listing name for security-related operations. */
    security: string | null;
    /** GT transaction legs. */
    operations: string;
    /** Distinguishes success, a failed booking and a consequential failure. */
    status: 'OK' | 'ERROR' | 'CONSEQUENTIAL' | 'EXCLUDED';
    /** Localized explanation of a failure. */
    message: string | null;
  }[];
}
