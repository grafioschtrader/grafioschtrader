import { describe, expect, it } from 'vitest';
import {
  changedChoice,
  ConnectorOption,
  ConnectorProposalRow,
  EndProposalRow,
  optionKey,
  ratingKey,
  remainingCorrections,
  toCorrectionRow,
  toCorrectionRows,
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
    storedCurrency: null,
    ...overrides
  };
}

function proposal(overrides: Partial<ConnectorProposalRow> = {}): ConnectorProposalRow {
  return {
    idSecuritycurrency: 1,
    dtype: 'S',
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
    preferred: null,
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
  it('points to a missing security action until a connector is chosen', () => {
    const row = proposal({ preferred: 'SECURITY_ACTION', recommended: false });
    expect(ratingKey(row, undefined)).toBe('CONNECTOR_ACTION_FIRST');
    expect(ratingKey(row, row.options[0])).toBe('CONNECTOR_CONFIRMED');
  });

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

describe('stored prices in another currency', () => {
  const withCurrency = (key: string, params?: Record<string, unknown>) => `${key} ${params?.['currency'] ?? ''}`.trim();

  it('names the currency before and after the choice, but never preselects the connector', () => {
    const row = proposal({
      recommended: false,
      options: [option('yahoo', { confirmed: false, deviationPercent: 12, storedCurrency: 'EUR' })]
    });
    expect(toCorrectionRow(row, undefined, withCurrency)).toMatchObject({
      chosen: false,
      connectorRating: 'CONNECTOR_STORED_CURRENCY EUR'
    });
    expect(toCorrectionRow(row, { optionKey: 'yahoo|X', chosen: true }, withCurrency)).toMatchObject({
      chosen: true,
      connectorRating: 'CONNECTOR_STORED_CURRENCY EUR'
    });
    expect(ratingKey({ ...row, preferred: 'SECURITY_ACTION' }, undefined)).toBe('CONNECTOR_ACTION_FIRST');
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

describe('toCorrectionRows', () => {
  const end = (overrides: Partial<EndProposalRow> = {}): EndProposalRow => ({
    idSecuritycurrency: 1,
    name: 'A',
    isin: 'CH0012032048',
    currency: 'CHF',
    stockexchangeName: 'SIX',
    lastSuccessDate: '2024-03-05',
    checkedAt: '2026-12-26 08:00',
    recommended: true,
    options: [{ activeToDate: '2024-03-05', local: false, sourceDomains: ['one'], problem: null }],
    ...overrides
  });
  const rows = [proposal(), proposal({ field: 'id_connector_intra' }), proposal({ idSecuritycurrency: 2, name: 'B' })];
  const nothingDone = { choices: {}, saveErrors: {}, savedKeys: new Set<string>() };
  const build = (ends: EndProposalRow[], state = nothingDone) =>
    toCorrectionRows({ startable: true, running: false, rows, ends }, state, translate, (day) => `on ${day}`);

  it('saves the end alone and offers no connector for the security', () => {
    const built = build([end()]);
    expect(built.map((row) => [row.rowKey, row.chosen, row.selectable.length])).toEqual([
      ['1_active_to_date', true, 1],
      ['1_id_connector_history', false, 0],
      ['1_id_connector_intra', false, 0],
      ['2_id_connector_history', true, 2]
    ]);
    expect(built[0].selectable[0].value).toBe('on 2024-03-05');
    expect(built[1].connectorRating).toBe('CONNECTOR_NOT_NEEDED');
    expect(toCorrections(built)[0]).toEqual({
      idSecuritycurrency: 1,
      dtype: 'S',
      changeRequest: false,
      rowKeys: ['1_active_to_date'],
      activeToDate: '2024-03-05'
    });
  });

  it('offers the connectors again when the user deselects the end', () => {
    const built = build([end()], {
      ...nothingDone,
      choices: { '1_active_to_date': { optionKey: '2024-03-05', chosen: false } }
    });
    expect(built.map((row) => row.chosen)).toEqual([false, true, true, true]);
  });

  it('does not preselect an end that something speaks against', () => {
    const problem = 'END_LATER_PRICES' as const;
    const [row] = build([end({ recommended: false, options: [{ ...end().options[0], problem }] })]);
    expect(row).toMatchObject({ chosen: false, connectorOption: '', connectorRating: problem });
    expect(row.selectable).toHaveLength(1);
  });

  it('removes all rows of a security whose end was saved', () => {
    const built = build([end()], { ...nothingDone, savedKeys: new Set(['1_active_to_date']) });
    expect(built.map((row) => row.rowKey)).toEqual(['2_id_connector_history']);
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
