import { describe, expect, it } from 'vitest';
import { changedFields, eventKey } from './security-action-hint';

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
