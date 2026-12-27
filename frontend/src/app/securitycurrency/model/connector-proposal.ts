import type { ValueKeyHtmlSelectOptions } from '../../lib/dynamic-form/models/value.key.html.select.options';

/** A connector that delivered prices or dividends for an instrument with a defective connector. */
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
  /** Other currency the prices stored in GT are presumably in; only for a history connector. */
  storedCurrency: string | null;
}

/** A defective connector of a public security or of a currency pair with the connectors that could replace it. */
export interface ConnectorProposalRow {
  idSecuritycurrency: number;
  /** S for a security, C for a currency pair. */
  dtype: 'S' | 'C';
  name: string;
  /** Null for a currency pair. */
  isin: string | null;
  currency: string;
  /** Null for a currency pair. */
  stockexchangeName: string | null;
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
  /** What repairs the security instead of a connector; null when nothing is known. Only an administrator gets it. */
  preferred: 'SECURITY_ACTION' | 'END' | null;
  options: ConnectorOption[];
}

/** A possible end of a security that is no longer traded. */
export interface EndOption {
  /** "yyyy-MM-dd" */
  activeToDate: string;
  /** True when a security action recorded in this installation has replaced the security. */
  local: boolean;
  /** Domains of the GTNet instances that have ended the security. */
  sourceDomains: string[];
  /** What speaks against this end, null when nothing does. */
  problem: 'END_LATER_PRICES' | 'END_DIFFERENT_DATES' | 'END_OPEN_HINT' | null;
}

/** A defective security that can end. */
export interface EndProposalRow {
  idSecuritycurrency: number;
  name: string;
  isin: string;
  currency: string;
  stockexchangeName: string;
  lastSuccessDate: string | null;
  /** UTC time at which the other instances were asked, "yyyy-MM-dd HH:mm"; null for an end of this installation. */
  checkedAt: string | null;
  /** True when the only option is recommended. */
  recommended: boolean;
  options: EndOption[];
}

/** The defective connectors as `GET /api/securitycurrencydefect/connectors` returns them. */
export interface ConnectorProposals {
  /** Whether the caller may start a search. */
  startable: boolean;
  /** Whether a search is waiting or running. */
  running: boolean;
  rows: ConnectorProposalRow[];
  /** The securities among them that can end; empty for a caller who is no administrator. */
  ends: EndProposalRow[];
}

/** What the user has set in a row; it survives the results that arrive meanwhile. */
export interface ConnectorChoice {
  optionKey: string;
  chosen: boolean;
}

/** One row of the table: a defective connector with the figures of the one chosen for it, or the end of a security. */
export interface ConnectorCorrectionRow {
  rowKey: string;
  idSecuritycurrency: number;
  dtype: 'S' | 'C';
  chosen: boolean;
  /** Key of the connector or the end to save, empty without one. */
  connectorOption: string;
  name: string;
  isin: string | null;
  currency: string;
  stockexchangeName: string | null;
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
  /** The connectors or ends to choose from. */
  selectable: ValueKeyHtmlSelectOptions[];
  /** What the row adds to the correction of its security. */
  correction: CorrectedFields;
}

/** The new values of a security. */
export interface CorrectedFields {
  history?: ConnectorOption;
  intraday?: ConnectorOption;
  dividend?: ConnectorOption;
  /** "yyyy-MM-dd" */
  activeToDate?: string;
}

/** What is saved together for one security or currency pair. */
export interface ConnectorCorrection extends CorrectedFields {
  idSecuritycurrency: number;
  dtype: 'S' | 'C';
  changeRequest: boolean;
  rowKeys: string[];
}

/** What became of the correction of one security. */
export interface ConnectorCorrectionResult {
  idSecuritycurrency: number;
  /** Why the security could not be saved, in the language of the user; null when it was. */
  error: string | null;
}

const CORRECTION_FIELDS = {
  id_connector_history: 'history',
  id_connector_intra: 'intraday',
  id_connector_dividend: 'dividend'
} as const;

/** Identifies the defective connector of a security. */
export function proposalKey(row: ConnectorProposalRow): string {
  return `${row.idSecuritycurrency}_${row.field}`;
}

/** Identifies the end of a security among the rows. */
export function endKey(row: EndProposalRow): string {
  return `${row.idSecuritycurrency}_active_to_date`;
}

/** Identifies a connector with its address, because a security can have several addresses at one provider. */
export function optionKey(option: ConnectorOption): string {
  return `${option.idConnector}|${option.urlExtension ?? ''}`;
}

/** Returns the text of a key with its parameters. */
type Translate = (key: string, params?: Record<string, unknown>) => string;

/** Connectors with outdated or deviating data are never offered. */
function selectableOptions(row: ConnectorProposalRow): ConnectorOption[] {
  return row.options.filter((option) => option.problem == null);
}

/** The other currency the prices in GT are presumably in, also as long as no connector is chosen. */
function storedCurrencyOf(row: ConnectorProposalRow, option: ConnectorOption | undefined): string | null {
  return (option ?? (row.preferred ? undefined : selectableOptions(row)[0]))?.storedCurrency ?? null;
}

/** The key of the text that assesses the chosen connector or says why there is none to choose. */
export function ratingKey(row: ConnectorProposalRow, option: ConnectorOption | undefined): string {
  if (storedCurrencyOf(row, option)) {
    return 'CONNECTOR_STORED_CURRENCY';
  }
  if (option) {
    return option.confirmed ? 'CONNECTOR_CONFIRMED' : 'CONNECTOR_UNCONFIRMED';
  }
  if (row.preferred === 'SECURITY_ACTION') {
    return 'CONNECTOR_ACTION_FIRST';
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
  translate: Translate,
  saveError: string | null = null
): ConnectorCorrectionRow {
  const options = selectableOptions(row);
  const preselected = row.recommended ? options[0] : undefined;
  const kept = choice && (choice.optionKey === '' || options.some((o) => optionKey(o) === choice.optionKey));
  const option = kept ? options.find((o) => optionKey(o) === choice.optionKey) : preselected;
  return {
    rowKey: proposalKey(row),
    idSecuritycurrency: row.idSecuritycurrency,
    dtype: row.dtype,
    chosen: !!option && (kept ? choice.chosen : true),
    connectorOption: option ? optionKey(option) : '',
    name: row.name,
    isin: row.isin,
    currency: option?.currency ?? row.currency,
    stockexchangeName: row.stockexchangeName,
    connectorField: translate(row.field.toUpperCase()),
    defectCause: translate(row.cause),
    lastSuccessDate: row.lastSuccessDate,
    connectorRating: translate(ratingKey(row, option), { currency: storedCurrencyOf(row, option) }),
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
    correction: option ? { [CORRECTION_FIELDS[row.field]]: option } : {}
  };
}

/**
 * Builds the row for the end of a security. A recommended end is preselected.
 *
 * @param row - The security with its possible ends
 * @param choice - What the user has set in this row, if anything
 * @param translate - Returns the text of a key
 * @param formatDate - Returns a day in the format of the user
 * @param saveError - Why the last attempt to save the row failed, if it did
 */
export function toEndRow(
  row: EndProposalRow,
  choice: ConnectorChoice | undefined,
  translate: (key: string) => string,
  formatDate: (day: string) => string,
  saveError: string | null = null
): ConnectorCorrectionRow {
  const find = (key: string) => row.options.find((option) => option.activeToDate === key);
  const kept = choice && (choice.optionKey === '' || find(choice.optionKey) != null);
  const option = kept ? find(choice.optionKey) : row.recommended ? row.options[0] : undefined;
  const rated = option ?? row.options[0];
  return {
    rowKey: endKey(row),
    idSecuritycurrency: row.idSecuritycurrency,
    dtype: 'S',
    chosen: !!option && (kept ? choice.chosen : true),
    connectorOption: option?.activeToDate ?? '',
    name: row.name,
    isin: row.isin,
    currency: row.currency,
    stockexchangeName: row.stockexchangeName,
    connectorField: translate('ACTIVE_TO_DATE'),
    defectCause: '',
    lastSuccessDate: row.lastSuccessDate,
    connectorRating: translate(rated.problem ?? (rated.local ? 'END_BY_ACTION' : 'END_CONFIRMED')),
    saveError,
    lastPrice: null,
    lastDate: null,
    oldestDate: null,
    missingDays: null,
    dividendCount: null,
    deviationPercent: null,
    openHighLow: null,
    urlExtension: null,
    sourceDomains: rated.sourceDomains.join(', '),
    checkedAt: row.checkedAt,
    changeRequest: false,
    selectable: row.options.map(({ activeToDate }) => ({ key: activeToDate, value: formatDate(activeToDate) })),
    correction: option ? { activeToDate: option.activeToDate } : {}
  };
}

/** A connector is of no use to a security that ends; the row stays visible as long as the end is not saved. */
function withoutConnector(row: ConnectorCorrectionRow, translate: (key: string) => string): ConnectorCorrectionRow {
  return {
    ...row,
    chosen: false,
    connectorOption: '',
    connectorRating: translate('CONNECTOR_NOT_NEEDED'),
    lastPrice: null,
    lastDate: null,
    oldestDate: null,
    missingDays: null,
    dividendCount: null,
    deviationPercent: null,
    openHighLow: null,
    urlExtension: null,
    sourceDomains: '',
    selectable: [],
    correction: {}
  };
}

/** What the user has done in the dialog so far. */
export interface CorrectionState {
  choices: Record<string, ConnectorChoice>;
  saveErrors: Record<string, string>;
  /** Keys of the rows saved already, which are not offered again. */
  savedKeys: ReadonlySet<string>;
}

/**
 * Builds the rows of the table: for each security its end, if it can end, followed by its defective connectors. Once
 * its end is chosen, no connector of the security can be chosen any more.
 *
 * @param proposals - The answer of the server
 * @param state - What the user has done so far
 * @param translate - Returns the text of a key
 * @param formatDate - Returns a day in the format of the user
 */
export function toCorrectionRows(
  proposals: ConnectorProposals,
  { choices, saveErrors, savedKeys }: CorrectionState,
  translate: Translate,
  formatDate: (day: string) => string
): ConnectorCorrectionRow[] {
  const ends = new Map(proposals.ends.map((end) => [end.idSecuritycurrency, end]));
  const rows: ConnectorCorrectionRow[] = [];
  let endRow: ConnectorCorrectionRow | undefined;
  let previousId: number | undefined;
  for (const row of proposals.rows) {
    const end = ends.get(row.idSecuritycurrency);
    if (end && savedKeys.has(endKey(end))) {
      continue;
    }
    if (row.idSecuritycurrency !== previousId) {
      previousId = row.idSecuritycurrency;
      endRow = end && toEndRow(end, choices[endKey(end)], translate, formatDate, saveErrors[endKey(end)]);
      if (endRow) {
        rows.push(endRow);
      }
    }
    const key = proposalKey(row);
    if (!savedKeys.has(key)) {
      const connectorRow = toCorrectionRow(row, choices[key], translate, saveErrors[key]);
      rows.push(endRow?.chosen ? withoutConnector(connectorRow, translate) : connectorRow);
    }
  }
  return rows;
}

/** Choosing a correction selects its row and removing it deselects the row; the checkbox keeps the correction. */
export function changedChoice(row: ConnectorCorrectionRow, field: string, value: unknown): ConnectorChoice {
  return field === 'chosen'
    ? { optionKey: row.connectorOption, chosen: value === true }
    : { optionKey: String(value ?? ''), chosen: !!value };
}

/** The selected rows by instrument, so that all corrections of one instrument are saved at once. */
export function toCorrections(rows: ConnectorCorrectionRow[]): ConnectorCorrection[] {
  const bySecurity = new Map<number, ConnectorCorrection>();
  for (const row of rows) {
    if (!row.chosen || !row.connectorOption) {
      continue;
    }
    const id = row.idSecuritycurrency;
    const correction = bySecurity.get(id) ?? {
      idSecuritycurrency: id,
      dtype: row.dtype,
      changeRequest: row.changeRequest,
      rowKeys: []
    };
    bySecurity.set(id, { ...correction, ...row.correction, rowKeys: [...correction.rowKeys, row.rowKey] });
  }
  return [...bySecurity.values()];
}

/** The instruments the server has not reached; they are sent with the next request. */
export function remainingCorrections(
  corrections: ConnectorCorrection[],
  results: ConnectorCorrectionResult[]
): ConnectorCorrection[] {
  const reached = new Set(results.map((result) => result.idSecuritycurrency));
  return corrections.filter((correction) => !reached.has(correction.idSecuritycurrency));
}
