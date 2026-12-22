import { describe, expect, it } from 'vitest';
import { changedFields, eventKey, HintPrefill, hostOf, splitHintOf, statedRatios } from './security-action-hint';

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
