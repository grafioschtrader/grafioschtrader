import { describe, expect, it } from 'vitest';
import { historyquoteExportFileName } from './historyquote.export.filename';

describe('historyquoteExportFileName', () => {
  it('names a security by ISIN and currency', () => {
    expect(historyquoteExportFileName({ idSecuritycurrency: 7, isin: 'IE00B3F81409', currency: 'USD' })).toBe(
      'hq_IE00B3F81409_USD.csv'
    );
  });

  it('falls back to the ticker symbol and replaces characters not allowed in file names', () => {
    expect(historyquoteExportFileName({ idSecuritycurrency: 7, tickerSymbol: 'BRK/B', currency: 'USD' })).toBe(
      'hq_BRK-B_USD.csv'
    );
  });

  it('names a currency pair by its two currencies', () => {
    expect(historyquoteExportFileName({ idSecuritycurrency: 3, fromCurrency: 'EUR', toCurrency: 'CHF' })).toBe(
      'hq_EUR_CHF.csv'
    );
  });

  it('marks archived quotes with the legacy prefix', () => {
    expect(historyquoteExportFileName({ isin: 'CH0012032048', currency: 'CHF' }, 'hq_legacy')).toBe(
      'hq_legacy_CH0012032048_CHF.csv'
    );
  });

  it('keeps the prefix alone while the instrument is not loaded', () => {
    expect(historyquoteExportFileName(null)).toBe('hq.csv');
  });
});
