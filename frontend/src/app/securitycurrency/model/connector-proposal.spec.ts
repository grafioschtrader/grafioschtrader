import { describe, expect, it } from 'vitest';
import {
  changedChoice,
  ConnectorOption,
  ConnectorProposalRow,
  optionKey,
  ratingKey,
  remainingCorrections,
  toCorrectionRow,
  toCorrections
} from './connector-proposal';

const translate = (key: string) => key;

function option(idConnector: string, overrides: Partial<ConnectorOption> = {}): ConnectorOption {
  return {
    idConnector,
    readableName: idConnector,
    urlExtension: 'X',
    oldestDate: '2010-01-04',
    lastDate: '2026-12-23',
    lastPrice: 10,
    missingDays: 0,
    openHighLow: true,
    comparedDays: 60,
    deviationPercent: 0,
    confirmed: true,
    problem: null,
    sourceDomains: [],
    dividendCount: null,
    currency: null,
    ...overrides
  };
}

function proposal(overrides: Partial<ConnectorProposalRow> = {}): ConnectorProposalRow {
  return {
    idSecuritycurrency: 1,
    name: 'A',
    isin: 'CH0012032048',
    currency: 'CHF',
    stockexchangeName: 'SIX',
    field: 'id_connector_history',
    cause: 'CONNECTOR_MISSING',
    lastSuccessDate: null,
    checkedAt: '2026-12-26 08:00',
    changeRequest: false,
    recommended: true,
    options: [option('six'), option('yahoo')],
    ...overrides
  };
}

describe('toCorrectionRow', () => {
  it('preselects a recommended connector only', () => {
    expect(toCorrectionRow(proposal(), undefined, translate)).toMatchObject({ chosen: true, connectorOption: 'six|X' });
    expect(toCorrectionRow(proposal({ recommended: false }), undefined, translate)).toMatchObject({
      chosen: false,
      connectorOption: '',
      lastPrice: null,
      connectorRating: 'CONNECTOR_NOT_CHOSEN'
    });
  });

  it('keeps the choice of the user until its connector is no longer offered', () => {
    const choice = { optionKey: 'yahoo|X', chosen: false };
    expect(toCorrectionRow(proposal(), choice, translate)).toMatchObject({ chosen: false, connectorOption: 'yahoo|X' });
    expect(toCorrectionRow(proposal(), { optionKey: '', chosen: false }, translate).connectorOption).toBe('');
    expect(toCorrectionRow(proposal({ options: [option('six')] }), choice, translate).connectorOption).toBe('six|X');
  });

  it('shows a dividend in its own currency', () => {
    const dividend = option('divvydiary', { dividendCount: 24, currency: 'USD' });
    const row = proposal({ field: 'id_connector_dividend', options: [dividend] });
    expect(toCorrectionRow(row, undefined, translate)).toMatchObject({ currency: 'USD', dividendCount: 24 });
    expect(toCorrectionRow({ ...row, recommended: false }, undefined, translate).currency).toBe('CHF');
  });

  it('offers no connector with a problem and names two addresses of one provider apart', () => {
    const row = toCorrectionRow(
      proposal({
        options: [
          option('six', { urlExtension: 'A' }),
          option('six', { urlExtension: 'B' }),
          option('eod', { problem: 'CONNECTOR_DEVIATING', confirmed: false })
        ]
      }),
      undefined,
      translate
    );
    expect(row.selectable).toEqual([
      { key: 'six|A', value: 'six (A)' },
      { key: 'six|B', value: 'six (B)' }
    ]);
  });
});

describe('ratingKey', () => {
  it('says why there is nothing to choose', () => {
    expect(ratingKey(proposal({ checkedAt: null, options: [] }), undefined)).toBe('CONNECTOR_NOT_SEARCHED');
    expect(ratingKey(proposal({ options: [] }), undefined)).toBe('CONNECTOR_NONE_FOUND');
    const dividend = (problem: ConnectorOption['problem']) =>
      proposal({ field: 'id_connector_dividend', options: problem ? [option('eod', { problem })] : [] });
    expect(ratingKey(dividend(null), undefined)).toBe('CONNECTOR_NO_DISTRIBUTION');
    expect(ratingKey(dividend('CONNECTOR_OUTDATED'), undefined)).toBe('CONNECTOR_NO_DISTRIBUTION');
    expect(ratingKey(dividend('CONNECTOR_DEVIATING'), undefined)).toBe('CONNECTOR_DEVIATING');
    expect(ratingKey(proposal({ options: [option('eod', { problem: 'CONNECTOR_OUTDATED' })] }), undefined)).toBe(
      'CONNECTOR_OUTDATED'
    );
  });
});

describe('changedChoice', () => {
  it('selects the row with a connector and deselects it without', () => {
    const row = toCorrectionRow(proposal({ recommended: false }), undefined, translate);
    expect(changedChoice(row, 'connectorOption', 'yahoo|X')).toEqual({ optionKey: 'yahoo|X', chosen: true });
    expect(changedChoice(row, 'connectorOption', '')).toEqual({ optionKey: '', chosen: false });
  });
});

describe('toCorrections', () => {
  it('saves all connectors of a security together and leaves out deselected rows', () => {
    const rows = [
      proposal(),
      proposal({ field: 'id_connector_intra', options: [option('yahoo')] }),
      proposal({ field: 'id_connector_dividend', options: [option('eod')] }),
      proposal({ idSecuritycurrency: 2, recommended: false })
    ].map((row) => toCorrectionRow(row, undefined, translate));
    const corrections = toCorrections(rows);
    expect(corrections).toHaveLength(1);
    expect(corrections[0].rowKeys).toEqual([
      '1_id_connector_history',
      '1_id_connector_intra',
      '1_id_connector_dividend'
    ]);
    expect(optionKey(corrections[0].history!)).toBe('six|X');
    expect(optionKey(corrections[0].intraday!)).toBe('yahoo|X');
    expect(optionKey(corrections[0].dividend!)).toBe('eod|X');
  });
});

describe('remainingCorrections', () => {
  it('sends the securities again that the server has not reached, but not a failed one', () => {
    const corrections = toCorrections(
      [1, 2, 3].map((id) => toCorrectionRow(proposal({ idSecuritycurrency: id }), undefined, translate))
    );
    const results = [
      { idSecuritycurrency: 1, error: null },
      { idSecuritycurrency: 2, error: 'refused' }
    ];
    expect(remainingCorrections(corrections, results).map((c) => c.idSecuritycurrency)).toEqual([3]);
    expect(remainingCorrections(corrections, [])).toHaveLength(3);
  });
});
