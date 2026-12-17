/**
 * The instrument fields that identify the exported history quotes in the file name. A security supplies ISIN,
 * currency and ticker symbol, a currency pair its two currencies. The object may be a plain JSON response, so the
 * fields are read structurally instead of through the entity classes.
 */
export interface HistoryquoteExportInstrument {
  idSecuritycurrency?: number | null;
  isin?: string | null;
  tickerSymbol?: string | null;
  currency?: string | null;
  fromCurrency?: string | null;
  toCurrency?: string | null;
}

/**
 * Builds the file name of a history quote CSV export, so that exports of several instruments can be kept side by
 * side. A security yields `hq_<ISIN>_<currency>.csv`, for example `hq_IE00B3F81409_USD.csv`; a security without ISIN
 * falls back to its ticker symbol and then to its id. A currency pair yields `hq_<from>_<to>.csv`. Characters that
 * are not allowed in file names of common operating systems are replaced by '-'.
 *
 * @param instrument - The security or currency pair whose quotes are exported; absent while it is still loading
 * @param prefix - Leading part of the name, 'hq' for the quotes and 'hq_legacy' for the archived quotes
 * @returns The file name including the extension '.csv'
 */
export function historyquoteExportFileName(
  instrument: HistoryquoteExportInstrument | null | undefined,
  prefix: string = 'hq'
): string {
  const parts = [prefix];
  if (instrument?.fromCurrency || instrument?.toCurrency) {
    parts.push(instrument.fromCurrency ?? '', instrument.toCurrency ?? '');
  } else if (instrument) {
    const identifier = instrument.isin || instrument.tickerSymbol || instrument.idSecuritycurrency?.toString();
    if (identifier) parts.push(identifier);
    if (instrument.currency) parts.push(instrument.currency);
  }
  return (
    parts
      .map((part) => part.trim().replace(/[^A-Za-z0-9._-]+/g, '-'))
      .filter((part) => part.length > 0)
      .join('_') + '.csv'
  );
}
