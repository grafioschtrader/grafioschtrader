import { describe, expect, it } from 'vitest';
import {
  changedFields,
  chooseTax,
  completeChains,
  deliveredBy,
  eventKey,
  HintPrefill,
  hostOf,
  SecurityActionStep,
  splitHintOf,
  statedRatios,
  taxesOf
} from './security-action-hint';

describe('changedFields', () => {
  const proposed = { actionDate: '2024-11-07', isinNew: 'CH0000000001', fromFactor: 5, toFactor: 1, cashAmount: null };

  it('names nothing while the proposal is unchanged, whatever stands for an empty value', () => {
    expect(changedFields(proposed, { ...proposed, cashAmount: undefined, fractionPrice: '' })).toEqual([]);
  });

  it('names changed, added and removed values in the order of the form', () => {
    expect(changedFields(proposed, { ...proposed, toFactor: null, cashAmount: 2.5, actionDate: '2024-11-08' })).toEqual(
      ['ACTION_DATE', 'CASH_AMOUNT', 'TO_FACTOR']
    );
  });
});

describe('completeChains', () => {
  const rows = [
    { idHint: 1, position: 0 },
    { idHint: 1, position: 1 },
    { idHint: 1, position: 2 },
    { idHint: 2, position: 0 }
  ];
  const [first, second, third, other] = rows;

  it('takes the earlier steps of the same chain along', () => {
    expect(completeChains(rows, [other], [other, second])).toEqual([first, second, other]);
  });

  it('clears the later steps with an earlier one and leaves other chains alone', () => {
    expect(completeChains(rows, rows, [first, third, other])).toEqual([first, other]);
    expect(completeChains(rows, [first, second], [second])).toEqual([]);
  });

  it('keeps all or nothing', () => {
    expect(completeChains(rows, [first], rows)).toEqual(rows);
    expect(completeChains(rows, rows, [])).toEqual([]);
  });
});

it('eventKey reuses the labels of the actions GT records', () => {
  expect(['MERGER', 'REVERSE_SPLIT'].map(eventKey)).toEqual(['MERGER', 'HINT_STEP_REVERSE_SPLIT']);
});

it('splitHintOf looks at the next step only', () => {
  const hint = (...steps: [string, boolean][]): HintPrefill =>
    ({ detail: { steps: steps.map(([event, next]) => ({ next, step: { event } })) } }) as unknown as HintPrefill;
  const split = hint(['ISIN_CHANGE', false], ['REVERSE_SPLIT', true]);
  expect(splitHintOf(split)).toBe(split);
  expect(splitHintOf(hint(['SPLIT', false], ['ISIN_CHANGE', true]))).toBeNull();
  expect(splitHintOf({ suggestion: {} } as unknown as Parameters<typeof splitHintOf>[0])).toBeNull();
});

it('hostOf names the publisher and survives an address it cannot read', () => {
  expect(hostOf('https://www.proshares.com/press-releases?x=https://other.example')).toBe('www.proshares.com');
  expect(hostOf('no address')).toBe('no address');
});

it('statedRatios gives the ratio of the step or of each target of a spin-off and leaves out unknown ones', () => {
  const target = { currencyNew: 'USD', costAllocation: null };
  expect(statedRatios({ fromFactor: 5, toFactor: 1, allotments: [] })).toEqual([{ isin: null, from: 5, to: 1 }]);
  expect(
    statedRatios({
      fromFactor: null,
      toFactor: null,
      allotments: [
        { ...target, isinNew: 'A', fromFactor: 10, toFactor: 1 },
        { ...target, isinNew: 'B', fromFactor: null, toFactor: null }
      ]
    })
  ).toEqual([{ isin: 'A', from: 10, to: 1 }]);
});

it('chooseTax drops the stated share with the treatment it belongs to and restores it with that treatment', () => {
  const target = { currencyNew: 'USD', fromFactor: 1, toFactor: 1, costAllocation: 0.2 };
  const [stated, open] = taxesOf({
    stepKey: 'k',
    allotments: [
      { ...target, isinNew: 'A', taxTreatmentDe: 'COST_SPLIT', costAllocationDe: 0.25 },
      { ...target, isinNew: 'B', taxTreatmentDe: null, costAllocationDe: null }
    ]
  });
  expect(chooseTax(stated, 'TAXABLE_DISTRIBUTION')).toMatchObject({ isinNew: 'A', costAllocationDe: null });
  expect(chooseTax(stated, 'COST_SPLIT').costAllocationDe).toBe(0.25);
  expect(open).toEqual({
    stepKey: 'k',
    isinNew: 'B',
    currencyNew: 'USD',
    taxTreatmentDe: null,
    costAllocationDe: null
  });
});

it('deliveredBy names every target with its ratio, a successor without an ISIN and the cash amount', () => {
  const step = {
    isinNew: null,
    fromFactor: null,
    toFactor: null,
    cashAmount: null,
    currencyOld: 'EUR',
    allotments: []
  };
  const describeStep = (changes: object): string =>
    deliveredBy({ ...step, ...changes } as unknown as SecurityActionStep, (s) => String(s.cashAmount));
  expect(describeStep({ isinNew: 'X', currencyNew: 'EUR', fromFactor: 8, toFactor: 1 })).toBe('X EUR (8:1)');
  expect(
    describeStep({
      allotments: [
        { isinNew: 'Y', currencyNew: 'EUR', fromFactor: 3, toFactor: 1 },
        { isinNew: 'Z', currencyNew: null, fromFactor: null, toFactor: null }
      ]
    })
  ).toBe('Y EUR (3:1) + Z');
  expect(describeStep({ successorName: 'New Ltd', fromFactor: 2, toFactor: 1, cashAmount: 7.5 })).toBe(
    'New Ltd (2:1) + 7.5 EUR'
  );
  expect(describeStep({ fromFactor: 8, toFactor: 1 })).toBe('(8:1)');
});
