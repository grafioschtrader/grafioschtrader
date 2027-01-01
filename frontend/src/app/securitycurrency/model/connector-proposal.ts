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

/** Another distribution frequency other GTNet instances state for a security. */
export interface FrequencyOption {
  /** Name of a DistributionFrequency constant. */
  frequency: string;
  /** Domains of the GTNet instances that state it. */
  sourceDomains: string[];
  /** True when nothing speaks against it. */
  recommended: boolean;
}

type ConnectorField = 'id_connector_history' | 'id_connector_intra' | 'id_connector_dividend';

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
  field: ConnectorField;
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
  preferred: 'SECURITY_ACTION' | 'END' | 'LISTING' | null;
  options: ConnectorOption[];
  /** Other distribution frequencies; only for a dividend connector. */
  frequencies: FrequencyOption[];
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

/** Another stock exchange with the connectors that deliver the prices there; both are saved together. */
export interface ListingOption {
  mic: string;
  stockexchangeName: string;
  /** Null when the exchange is not recorded here, so that nothing could be tested. */
  history: ConnectorOption | null;
  /** Null when none was found; the present intraday connector is then removed. */
  intraday: ConnectorOption | null;
  /** Domains of the GTNet instances that carry the security there. */
  sourceDomains: string[];
  /** What speaks against this exchange, null when nothing does. The first two exclude it. */
  problem:
    | 'LISTING_UNKNOWN_EXCHANGE'
    | 'LISTING_DEVIATING'
    | 'LISTING_DIFFERENT_MICS'
    | 'LISTING_UNCONFIRMED'
    | 'LISTING_PRESENT_DELIVERS'
    | 'LISTING_SEARCH_INCOMPLETE'
    | null;
}

/** A possible marking of a security as without price data. */
export interface NoPriceOption {
  /** "yyyy-MM-dd" */
  noDataSince: string;
  /** First day without trading that can be saved as well, "yyyy-MM-dd"; null without an agreed one. */
  noTradingSince: string | null;
  /** Domains of the GTNet instances that have marked the security. */
  sourceDomains: string[];
  /** What speaks against this marking, null when nothing does. */
  problem: 'NO_PRICE_LATER_PRICES' | 'NO_PRICE_DIFFERENT_DATES' | 'NO_PRICE_SEARCH_INCOMPLETE' | null;
}

/** A defective security with corrections that concern it as a whole and not a single connector. */
export interface SecurityProposalRow<O> {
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
  /** The connector fields this correction replaces; nothing else that concerns one of them can be saved with it. */
  replacedFields: ConnectorField[];
  options: O[];
}

/** The defective connectors as `GET /api/securitycurrencydefect/connectors` returns them. */
export interface ConnectorProposals {
  /** Whether the caller may start a search. */
  startable: boolean;
  /** Whether a search is waiting or running. */
  running: boolean;
  rows: ConnectorProposalRow[];
  /** The securities among them that can end; this and the next two are empty for a caller who is no administrator. */
  ends: SecurityProposalRow<EndOption>[];
  /** The securities for which connectors were found on another stock exchange. */
  listings: SecurityProposalRow<ListingOption>[];
  /** The securities that can be marked as without price data. */
  noPrices: SecurityProposalRow<NoPriceOption>[];
}

/** What the user has set in a row; it survives the results that arrive meanwhile. */
export interface ConnectorChoice {
  optionKey: string;
  chosen: boolean;
}

/** One row of the table: a defective connector with the figures of the one chosen for it, or a correction of a security. */
export interface ConnectorCorrectionRow {
  rowKey: string;
  idSecuritycurrency: number;
  dtype: 'S' | 'C';
  chosen: boolean;
  /** Key of the correction to save, empty without one. */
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
  /** The connector fields the row concerns. */
  fields: ConnectorField[];
  /** The corrections to choose from. */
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
  listing?: ListingOption;
  noPriceData?: { noDataSince: string; noTradingSince: string | null };
  /** Name of a DistributionFrequency constant. */
  distributionFrequency?: string;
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

/** What can be saved for a defective connector: a connector, a distribution frequency, or both together. */
interface ConnectorSelection {
  key: string;
  text: string;
  option?: ConnectorOption;
  frequency?: FrequencyOption;
}

/** A security that distributes nothing has no dividend connector, so DF_NONE is never combined with one. */
function selectionsOf(row: ConnectorProposalRow, translate: Translate): ConnectorSelection[] {
  const options = selectableOptions(row);
  const connectors = options.map((option) => ({
    key: optionKey(option),
    text: options.some((other) => other !== option && other.idConnector === option.idConnector)
      ? `${option.readableName} (${option.urlExtension ?? '-'})`
      : option.readableName,
    option
  }));
  const frequencies = row.frequencies.map((frequency) => ({
    key: frequency.frequency,
    text: translate('FREQUENCY_OPTION', { frequency: translate(frequency.frequency) }),
    frequency
  }));
  const both = connectors.flatMap((connector) =>
    frequencies
      .filter(({ frequency }) => frequency.frequency !== 'DF_NONE')
      .map(({ key, text, frequency }) => ({
        key: `${connector.key}|${key}`,
        text: `${connector.text}, ${text}`,
        option: connector.option,
        frequency
      }))
  );
  return [...connectors, ...frequencies, ...both];
}

/**
 * The selected correction of a row and whether it is to be saved. A choice of the user takes precedence as long as it
 * is still offered.
 */
function selected<T extends { key: string }>(
  selections: T[],
  preselected: T | undefined,
  choice: ConnectorChoice | undefined
): { selection: T | undefined; chosen: boolean } {
  const kept = choice && (choice.optionKey === '' || selections.some(({ key }) => key === choice.optionKey));
  const selection = kept ? selections.find(({ key }) => key === choice.optionKey) : preselected;
  return { selection, chosen: !!selection && (kept ? choice.chosen : true) };
}

/** The figures the search measured for a connector, all empty without one. */
function figuresOf(option: ConnectorOption | undefined) {
  return {
    lastPrice: option?.lastPrice ?? null,
    lastDate: option?.lastDate ?? null,
    oldestDate: option?.oldestDate ?? null,
    missingDays: option?.missingDays ?? null,
    dividendCount: option?.dividendCount ?? null,
    deviationPercent: option?.deviationPercent ?? null,
    openHighLow: option?.openHighLow ?? null,
    urlExtension: option?.urlExtension ?? null
  };
}

/**
 * Builds a row of the table. A recommended connector or distribution frequency is preselected; a choice of the user
 * takes precedence as long as it is still offered.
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
  const selections = selectionsOf(row, translate);
  const preselected = row.recommended
    ? selections[0]
    : selections.find(({ option, frequency }) => !option && frequency?.recommended);
  const { selection, chosen } = selected(selections, preselected, choice);
  const { option, frequency } = selection ?? {};
  const rating =
    frequency && !option
      ? frequency.recommended
        ? 'FREQUENCY_CONFIRMED'
        : 'FREQUENCY_STATED'
      : !option && !selectableOptions(row).length && row.frequencies.length
        ? 'CONNECTOR_NOT_CHOSEN'
        : ratingKey(row, option);
  return {
    rowKey: proposalKey(row),
    idSecuritycurrency: row.idSecuritycurrency,
    dtype: row.dtype,
    chosen,
    connectorOption: selection?.key ?? '',
    name: row.name,
    isin: row.isin,
    currency: option?.currency ?? row.currency,
    stockexchangeName: row.stockexchangeName,
    connectorField: translate(row.field.toUpperCase()),
    defectCause: translate(row.cause),
    lastSuccessDate: row.lastSuccessDate,
    connectorRating: translate(rating, { currency: storedCurrencyOf(row, option) }),
    saveError,
    ...figuresOf(option),
    sourceDomains: [...new Set([...(option?.sourceDomains ?? []), ...(frequency?.sourceDomains ?? [])])].join(', '),
    checkedAt: row.checkedAt,
    changeRequest: row.changeRequest,
    fields: [row.field],
    selectable: selections.map(({ key, text }) => ({ key, value: text })),
    correction: {
      ...(option && { [CORRECTION_FIELDS[row.field]]: option }),
      ...(frequency && { distributionFrequency: frequency.frequency })
    }
  };
}

/** One correction of a security as a whole. */
interface SecuritySelection {
  key: string;
  text: string;
  rating: string;
  sourceDomains: string[];
  /** The connector whose figures are shown. */
  option?: ConnectorOption;
  correction: CorrectedFields;
}

/** The kind of a correction of a security as a whole. */
interface SecurityRowKind {
  /** Distinguishes the row from the others of the security. */
  suffix: string;
  /** Text key of the kind. */
  fieldKey: string;
}

/**
 * Builds the row for corrections of a security as a whole. A recommended one is preselected.
 *
 * @param row - The security with its possible corrections
 * @param kind - The kind of these corrections
 * @param selections - The corrections to choose from, the first of a recommended row first
 * @param unselectable - Shown when there is nothing to choose from
 * @param state - What the user has done so far
 * @param translate - Returns the text of a key
 */
function toSecurityRow<O>(
  row: SecurityProposalRow<O>,
  { suffix, fieldKey }: SecurityRowKind,
  selections: SecuritySelection[],
  unselectable: SecuritySelection | undefined,
  { choices, saveErrors }: CorrectionState,
  translate: Translate
): ConnectorCorrectionRow {
  const rowKey = `${row.idSecuritycurrency}_${suffix}`;
  const { selection, chosen } = selected(selections, row.recommended ? selections[0] : undefined, choices[rowKey]);
  const rated = selection ?? selections[0] ?? unselectable;
  return {
    rowKey,
    idSecuritycurrency: row.idSecuritycurrency,
    dtype: 'S',
    chosen,
    connectorOption: selection?.key ?? '',
    name: row.name,
    isin: row.isin,
    currency: row.currency,
    stockexchangeName: row.stockexchangeName,
    connectorField: translate(fieldKey),
    defectCause: '',
    lastSuccessDate: row.lastSuccessDate,
    connectorRating: rated?.rating ?? '',
    saveError: saveErrors[rowKey] ?? null,
    ...figuresOf(rated?.option),
    sourceDomains: rated?.sourceDomains.join(', ') ?? '',
    checkedAt: row.checkedAt,
    changeRequest: false,
    fields: row.replacedFields,
    selectable: selections.map(({ key, text }) => ({ key, value: text })),
    correction: selection?.correction ?? {}
  };
}

type FormatDate = (day: string) => string;

function toEndRow(
  row: SecurityProposalRow<EndOption>,
  state: CorrectionState,
  translate: Translate,
  formatDate: FormatDate
): ConnectorCorrectionRow {
  const selections = row.options.map(({ activeToDate, local, problem, sourceDomains }) => ({
    key: activeToDate,
    text: formatDate(activeToDate),
    rating: translate(problem ?? (local ? 'END_BY_ACTION' : 'END_CONFIRMED')),
    sourceDomains,
    correction: { activeToDate }
  }));
  return toSecurityRow(
    row,
    { suffix: 'active_to_date', fieldKey: 'ACTIVE_TO_DATE' },
    selections,
    undefined,
    state,
    translate
  );
}

/** An exchange with deviating prices or one that is not recorded here cannot be chosen; the reason is shown. */
function toListingRow(
  row: SecurityProposalRow<ListingOption>,
  state: CorrectionState,
  translate: Translate
): ConnectorCorrectionRow {
  const all = row.options.map((listing) => ({
    key: listing.mic,
    text: `${listing.stockexchangeName}: ${listing.history?.readableName ?? '-'}`,
    rating: translate(listing.problem ?? 'LISTING_CONFIRMED', {
      mic: listing.mic,
      name: listing.stockexchangeName,
      percent: listing.history?.deviationPercent?.toFixed(1) ?? '?'
    }),
    sourceDomains: listing.sourceDomains,
    option: listing.history ?? undefined,
    correction: { listing },
    selectable: listing.problem !== 'LISTING_DEVIATING' && listing.problem !== 'LISTING_UNKNOWN_EXCHANGE'
  }));
  return toSecurityRow(
    row,
    { suffix: 'listing', fieldKey: 'LISTING_CORRECTION' },
    all.filter(({ selectable }) => selectable),
    all[0],
    state,
    translate
  );
}

/** The day without trading changes simulations of the past, so it is offered as a choice of its own. */
function toNoPriceRow(
  row: SecurityProposalRow<NoPriceOption>,
  state: CorrectionState,
  translate: Translate,
  formatDate: FormatDate
): ConnectorCorrectionRow {
  const selections = row.options.flatMap(({ noDataSince, noTradingSince, problem, sourceDomains }) => {
    const date = formatDate(noDataSince);
    const common = { rating: translate(problem ?? 'NO_PRICE_CONFIRMED'), sourceDomains };
    const withoutTrading = {
      ...common,
      key: noDataSince,
      text: translate('NO_PRICE_OPTION', { date }),
      correction: { noPriceData: { noDataSince, noTradingSince: null } }
    };
    return noTradingSince
      ? [
          withoutTrading,
          {
            ...common,
            key: `${noDataSince}|${noTradingSince}`,
            text: translate('NO_PRICE_TRADING_OPTION', { date, tradingDate: formatDate(noTradingSince) }),
            correction: { noPriceData: { noDataSince, noTradingSince } }
          }
        ]
      : [withoutTrading];
  });
  return toSecurityRow(
    row,
    { suffix: 'no_price_data', fieldKey: 'NO_PRICE_DATA' },
    selections,
    undefined,
    state,
    translate
  );
}

/** A correction another chosen one replaces; the row stays visible as long as the other one is not saved. */
function notNeeded(row: ConnectorCorrectionRow, translate: Translate): ConnectorCorrectionRow {
  return {
    ...row,
    chosen: false,
    connectorOption: '',
    connectorRating: translate('CONNECTOR_NOT_NEEDED'),
    ...figuresOf(undefined),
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
 * Builds the rows of the table: for each security the corrections that concern it as a whole, followed by its defective
 * connectors. A chosen correction excludes the later ones of the security that concern a field it replaces, and a saved
 * one removes them.
 *
 * @param proposals - The answer of the server
 * @param state - What the user has done so far
 * @param translate - Returns the text of a key
 * @param formatDate - Returns a day in the format of the user
 */
export function toCorrectionRows(
  proposals: ConnectorProposals,
  state: CorrectionState,
  translate: Translate,
  formatDate: FormatDate
): ConnectorCorrectionRow[] {
  const securityRows = [
    ...proposals.ends.map((row) => toEndRow(row, state, translate, formatDate)),
    ...proposals.listings.map((row) => toListingRow(row, state, translate)),
    ...proposals.noPrices.map((row) => toNoPriceRow(row, state, translate, formatDate))
  ];
  const connectorRows = proposals.rows.map((row) => {
    const key = proposalKey(row);
    return toCorrectionRow(row, state.choices[key], translate, state.saveErrors[key]);
  });
  const rows: ConnectorCorrectionRow[] = [];
  for (const id of new Set(proposals.rows.map((row) => row.idSecuritycurrency))) {
    const saved = new Set<ConnectorField>();
    const chosen = new Set<ConnectorField>();
    for (const row of [...securityRows, ...connectorRows].filter((r) => r.idSecuritycurrency === id)) {
      if (state.savedKeys.has(row.rowKey)) {
        row.fields.forEach((field) => saved.add(field));
      } else if (!row.fields.some((field) => saved.has(field))) {
        const excluded = row.fields.some((field) => chosen.has(field));
        rows.push(excluded ? notNeeded(row, translate) : row);
        if (row.chosen && !excluded) {
          row.fields.forEach((field) => chosen.add(field));
        }
      }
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
