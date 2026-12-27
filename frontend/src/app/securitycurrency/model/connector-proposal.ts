import type { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';

/** A connector that delivered prices or dividends for a security with a defective connector. */
export interface ConnectorOption {
  idConnector: string;
  readableName: string;
  urlExtension: string | null;
  /** First day with a price, "yyyy-MM-dd"; only for a history connector. */
  oldestDate: string | null;
  /** Day of the last price or the last ex-date, "yyyy-MM-dd"; null when an intraday connector states none. */
  lastDate: string | null;
  /** The last price or dividend. */
  lastPrice: number | null;
  /** Trading days of the past year without a price; only for a history connector. */
  missingDays: number | null;
  openHighLow: boolean | null;
  comparedDays: number | null;
  deviationPercent: number | null;
  /** Whether the data in GT or another connector confirm what it delivered. */
  confirmed: boolean;
  /** Why the connector cannot be chosen, null when it can. */
  problem: 'CONNECTOR_OUTDATED' | 'CONNECTOR_DEVIATING' | null;
  /** Domains of the GTNet instances that use this address. */
  sourceDomains: string[];
  /** Number of dividends of the last years; only for a dividend connector. */
  dividendCount: number | null;
  /** Currency of the last dividend; only for a dividend connector. */
  currency: string | null;
}

/** A defective connector of a public security with the connectors that could replace it. */
export interface ConnectorProposalRow {
  idSecuritycurrency: number;
  name: string;
  isin: string;
  currency: string;
  stockexchangeName: string;
  field: 'id_connector_history' | 'id_connector_intra' | 'id_connector_dividend';
  /** Name of a DefectCause constant. */
  cause: string;
  lastSuccessDate: string | null;
  /** UTC time of the search, "yyyy-MM-dd HH:mm"; null when none has been made. */
  checkedAt: string | null;
  /** True when saving creates a change request. */
  changeRequest: boolean;
  /** True when the first option is recommended. */
  recommended: boolean;
  options: ConnectorOption[];
}

/** The defective connectors as `GET /api/securitycurrencydefect/connectors` returns them. */
export interface ConnectorProposals {
  /** Whether the caller may start a search. */
  startable: boolean;
  /** Whether a search is waiting or running. */
  running: boolean;
  rows: ConnectorProposalRow[];
}

/** What the user has set in a row; it survives the results that arrive meanwhile. */
export interface ConnectorChoice {
  optionKey: string;
  chosen: boolean;
}

/** One row of the table: the defective connector with the figures of the connector chosen for it. */
export interface ConnectorCorrectionRow {
  rowKey: string;
  chosen: boolean;
  /** Key of the connector to save, empty without one. */
  connectorOption: string;
  name: string;
  isin: string;
  currency: string;
  stockexchangeName: string;
  connectorField: string;
  defectCause: string;
  lastSuccessDate: string | null;
  connectorRating: string;
  /** Why the last attempt to save the row failed. */
  saveError: string | null;
  lastPrice: number | null;
  lastDate: string | null;
  oldestDate: string | null;
  missingDays: number | null;
  dividendCount: number | null;
  deviationPercent: number | null;
  openHighLow: boolean | null;
  urlExtension: string | null;
  sourceDomains: string;
  checkedAt: string | null;
  changeRequest: boolean;
  /** The connectors to choose from. */
  selectable: ValueKeyHtmlSelectOptions[];
  proposal: ConnectorProposalRow;
}

/** The connectors saved together for one security. */
export interface ConnectorCorrection {
  idSecuritycurrency: number;
  changeRequest: boolean;
  rowKeys: string[];
  history?: ConnectorOption;
  intraday?: ConnectorOption;
  dividend?: ConnectorOption;
}

/** What became of the connectors of one security. */
export interface ConnectorCorrectionResult {
  idSecuritycurrency: number;
  /** Why the security could not be saved, in the language of the user; null when it was. */
  error: string | null;
}

/** Identifies the defective connector of a security. */
export function proposalKey(row: ConnectorProposalRow): string {
  return `${row.idSecuritycurrency}_${row.field}`;
}

/** Identifies a connector with its address, because a security can have several addresses at one provider. */
export function optionKey(option: ConnectorOption): string {
  return `${option.idConnector}|${option.urlExtension ?? ''}`;
}

/** Connectors with outdated or deviating data are never offered. */
function selectableOptions(row: ConnectorProposalRow): ConnectorOption[] {
  return row.options.filter((option) => option.problem == null);
}

/** The key of the text that assesses the chosen connector or says why there is none to choose. */
export function ratingKey(row: ConnectorProposalRow, option: ConnectorOption | undefined): string {
  if (option) {
    return option.confirmed ? 'CONNECTOR_CONFIRMED' : 'CONNECTOR_UNCONFIRMED';
  }
  if (row.checkedAt == null) {
    return 'CONNECTOR_NOT_SEARCHED';
  }
  if (selectableOptions(row).length > 0) {
    return 'CONNECTOR_NOT_CHOSEN';
  }
  const problem = row.options[0]?.problem;
  // An instrument that has stopped paying is outdated at every provider
  if (row.field === 'id_connector_dividend' && problem !== 'CONNECTOR_DEVIATING') {
    return 'CONNECTOR_NO_DISTRIBUTION';
  }
  return problem ?? 'CONNECTOR_NONE_FOUND';
}

/**
 * Builds a row of the table. A recommended connector is preselected; a choice of the user takes precedence as long as
 * the connector is still offered.
 *
 * @param row - The defective connector with its options
 * @param choice - What the user has set in this row, if anything
 * @param translate - Returns the text of a key
 * @param saveError - Why the last attempt to save the row failed, if it did
 */
export function toCorrectionRow(
  row: ConnectorProposalRow,
  choice: ConnectorChoice | undefined,
  translate: (key: string) => string,
  saveError: string | null = null
): ConnectorCorrectionRow {
  const options = selectableOptions(row);
  const preselected = row.recommended ? options[0] : undefined;
  const kept = choice && (choice.optionKey === '' || options.some((o) => optionKey(o) === choice.optionKey));
  const option = kept ? options.find((o) => optionKey(o) === choice.optionKey) : preselected;
  return {
    rowKey: proposalKey(row),
    chosen: !!option && (kept ? choice.chosen : true),
    connectorOption: option ? optionKey(option) : '',
    name: row.name,
    isin: row.isin,
    currency: option?.currency ?? row.currency,
    stockexchangeName: row.stockexchangeName,
    connectorField: translate(row.field.toUpperCase()),
    defectCause: translate(row.cause),
    lastSuccessDate: row.lastSuccessDate,
    connectorRating: translate(ratingKey(row, option)),
    saveError,
    lastPrice: option?.lastPrice ?? null,
    lastDate: option?.lastDate ?? null,
    oldestDate: option?.oldestDate ?? null,
    missingDays: option?.missingDays ?? null,
    dividendCount: option?.dividendCount ?? null,
    deviationPercent: option?.deviationPercent ?? null,
    openHighLow: option?.openHighLow ?? null,
    urlExtension: option?.urlExtension ?? null,
    sourceDomains: option?.sourceDomains.join(', ') ?? '',
    checkedAt: row.checkedAt,
    changeRequest: row.changeRequest,
    selectable: options.map((o) => ({
      key: optionKey(o),
      value: options.some((other) => other !== o && other.idConnector === o.idConnector)
        ? `${o.readableName} (${o.urlExtension ?? '-'})`
        : o.readableName
    })),
    proposal: row
  };
}

/** Choosing a connector selects its row and removing it deselects the row; the checkbox keeps the connector. */
export function changedChoice(row: ConnectorCorrectionRow, field: string, value: unknown): ConnectorChoice {
  return field === 'chosen'
    ? { optionKey: row.connectorOption, chosen: value === true }
    : { optionKey: String(value ?? ''), chosen: !!value };
}

const CORRECTION_FIELDS = {
  id_connector_history: 'history',
  id_connector_intra: 'intraday',
  id_connector_dividend: 'dividend'
} as const;

/** The selected rows by security, so that all connectors of one security are saved at once. */
export function toCorrections(rows: ConnectorCorrectionRow[]): ConnectorCorrection[] {
  const bySecurity = new Map<number, ConnectorCorrection>();
  for (const row of rows) {
    const option = row.proposal.options.find((o) => optionKey(o) === row.connectorOption);
    if (!row.chosen || !option) {
      continue;
    }
    const id = row.proposal.idSecuritycurrency;
    const correction = bySecurity.get(id) ?? {
      idSecuritycurrency: id,
      changeRequest: row.changeRequest,
      rowKeys: []
    };
    correction.rowKeys.push(row.rowKey);
    correction[CORRECTION_FIELDS[row.proposal.field]] = option;
    bySecurity.set(id, correction);
  }
  return [...bySecurity.values()];
}

/** The securities the server has not reached; they are sent with the next request. */
export function remainingCorrections(
  corrections: ConnectorCorrection[],
  results: ConnectorCorrectionResult[]
): ConnectorCorrection[] {
  const reached = new Set(results.map((result) => result.idSecuritycurrency));
  return corrections.filter((correction) => !reached.has(correction.idSecuritycurrency));
}
