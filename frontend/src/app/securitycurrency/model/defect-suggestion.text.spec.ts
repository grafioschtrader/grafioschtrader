import { describe, expect, it } from 'vitest';
import { rowOfGtnetAllotment } from '../../securityaction/model/spin-off-allotment.row';
import {
  dateOfDefectSuggestion,
  describeDefectSuggestion,
  noteOfAdoptedSecurityAction
} from './defect-suggestion.text';
import {
  DefectSuggestionKind,
  type DefectSuggestion,
  type MergerGtnet,
  type SecurityActionGtnet
} from './instrument-defect';

const translate = (key: string): string =>
  ({ ISIN_CHANGE: 'ISIN change', SPIN_OFF: 'Spin-off', MERGER: 'Cash-and-stock merger' })[key] ?? key;

function suggestion(overrides: Partial<DefectSuggestion>): DefectSuggestion {
  return {
    kind: DefectSuggestionKind.SECURITY_ACTION,
    local: false,
    field: null,
    sourceDomains: ['a.example', 'b.example'],
    connectorId: null,
    urlExtension: null,
    productLink: null,
    securityAction: null,
    merger: null,
    activeToDate: null,
    ...overrides
  };
}

const isinChange: SecurityActionGtnet = {
  actionType: 'ISIN_CHANGE',
  actionDate: '2020-03-02',
  isinOld: 'LU0259321452',
  isinNew: 'LU1111111111',
  currencyNew: 'USD',
  fromFactor: 1,
  toFactor: 1,
  note: ' merged into the broad commodity ETF ',
  allotments: []
};

const spinOff: SecurityActionGtnet = {
  actionType: 'SPIN_OFF',
  actionDate: '2024-04-02',
  isinOld: 'US3696041033',
  isinNew: null,
  currencyNew: null,
  fromFactor: null,
  toFactor: null,
  note: null,
  allotments: [
    {
      isinNew: 'US36828A1016',
      currencyNew: 'USD',
      fromFactor: 4,
      toFactor: 1,
      costAllocation: 0.1234,
      costAllocationSource: 'issuer',
      taxTreatmentDe: 'COST_SPLIT',
      costAllocationDe: null
    }
  ]
};

/** Slack into Salesforce: 26.79 USD and 97 Salesforce shares per 1250 Slack shares. */
const slack: MergerGtnet = {
  actionDate: '2021-07-21',
  isinOld: 'US83088V1026',
  currencyOld: 'USD',
  isinNew: 'US79466L3024',
  currencyNew: 'USD',
  fromFactor: 1250,
  toFactor: 97,
  cashAmount: 26.79,
  fractionPrice: 240,
  note: ' Salesforce takeover '
};

describe('describeDefectSuggestion', () => {
  it('names the new ISIN of an ISIN change and leaves out a 1:1 ratio', () => {
    expect(describeDefectSuggestion(suggestion({ securityAction: isinChange }), translate)).toBe(
      'ISIN change: LU0259321452 → LU1111111111'
    );
    expect(
      describeDefectSuggestion(
        suggestion({ securityAction: { ...isinChange, fromFactor: 10, toFactor: 1 } }),
        translate
      )
    ).toBe('ISIN change: LU0259321452 → LU1111111111 (10:1)');
  });

  it('names each delivered security of a spin-off with currency and ratio', () => {
    expect(describeDefectSuggestion(suggestion({ securityAction: spinOff }), translate)).toBe(
      'Spin-off: US3696041033 → US36828A1016 USD (4:1)'
    );
  });

  it('names successor, ratio and cash of each form of a merger, the cash formatted for the locale', () => {
    const german = (value: number): string => value.toFixed(2).replace('.', ',');
    expect(describeDefectSuggestion(suggestion({ merger: slack }), translate, german)).toBe(
      'Cash-and-stock merger: US83088V1026 → US79466L3024 USD (1250:97) + 26,79 USD'
    );
    expect(describeDefectSuggestion(suggestion({ merger: { ...slack, cashAmount: null } }), translate)).toBe(
      'Cash-and-stock merger: US83088V1026 → US79466L3024 USD (1250:97)'
    );
    const cashOnly: MergerGtnet = {
      ...slack,
      isinNew: null,
      currencyNew: null,
      fromFactor: null,
      toFactor: null,
      fractionPrice: null,
      cashAmount: 45
    };
    expect(describeDefectSuggestion(suggestion({ merger: cashOnly }), translate)).toBe(
      'Cash-and-stock merger: US83088V1026 → 45 USD'
    );
  });

  it('has no description for the other kinds, which show their values in own columns', () => {
    expect(
      describeDefectSuggestion(
        suggestion({ kind: DefectSuggestionKind.ACTIVE_TO_DATE, activeToDate: '2019-11-29' }),
        translate
      )
    ).toBeNull();
  });
});

describe('dateOfDefectSuggestion', () => {
  it('is the action date of an action and the end of an active until date suggestion', () => {
    expect(dateOfDefectSuggestion(suggestion({ securityAction: isinChange }))).toBe('2020-03-02');
    expect(
      dateOfDefectSuggestion(suggestion({ kind: DefectSuggestionKind.ACTIVE_TO_DATE, activeToDate: '2019-11-29' }))
    ).toBe('2019-11-29');
    expect(dateOfDefectSuggestion(suggestion({ merger: slack }))).toBe('2021-07-21');
    expect(dateOfDefectSuggestion(suggestion({ kind: DefectSuggestionKind.CONNECTOR }))).toBeNull();
  });
});

describe('noteOfAdoptedSecurityAction', () => {
  it('names the source instances and keeps the trimmed note of the first instance', () => {
    expect(noteOfAdoptedSecurityAction(suggestion({ securityAction: isinChange }))).toBe(
      'GTNet: a.example, b.example\nmerged into the broad commodity ETF'
    );
    expect(noteOfAdoptedSecurityAction(suggestion({ securityAction: spinOff }))).toBe('GTNet: a.example, b.example');
    expect(noteOfAdoptedSecurityAction(suggestion({ merger: slack }))).toBe(
      'GTNet: a.example, b.example\nSalesforce takeover'
    );
  });
});

describe('rowOfGtnetAllotment', () => {
  it('names the target by ISIN and currency and turns the shares into percentages', () => {
    const row = rowOfGtnetAllotment(spinOff.allotments[0], 1);
    expect(row.securityNew).toBeNull();
    expect([row.isinNew, row.currency, row.fromFactor, row.toFactor]).toEqual(['US36828A1016', 'USD', 4, 1]);
    expect(row.costAllocationPercent).toBeCloseTo(12.34, 10);
    expect(row.costAllocationDePercent).toBeNull();
    expect(row.taxTreatmentDe).toBe('COST_SPLIT');
  });
});
