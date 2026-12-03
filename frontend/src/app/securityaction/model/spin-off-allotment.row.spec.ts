import { describe, expect, it } from 'vitest';
import { Security } from '../../entities/security';
import { savedTarget, type SpinOffAllotment } from './security-action.model';
import {
  allotmentsOfRows,
  remainingShares,
  rowOfAllotment,
  SpinOffAllotmentRow,
  validateAllotmentRows
} from './spin-off-allotment.row';

function row(overrides: Partial<SpinOffAllotmentRow>): SpinOffAllotmentRow {
  return {
    rowKey: -1,
    idSecurityActionAllotment: null,
    securityNew: null,
    name: null,
    isinNew: 'FR0000127771',
    currency: 'EUR',
    fromFactor: 1,
    toFactor: 1,
    costAllocationPercent: 20,
    costAllocationSource: null,
    taxTreatmentDe: 'COST_SPLIT',
    costAllocationDePercent: null,
    ...overrides
  };
}

describe('spin-off allotment rows', () => {
  it('leaves the economic and the German remainder with the parent', () => {
    const rows = [
      row({ costAllocationPercent: 20 }),
      row({ isinNew: 'FR0000121881', costAllocationPercent: 10, taxTreatmentDe: 'TAXABLE_DISTRIBUTION' }),
      row({ isinNew: 'FR001400NLM4', costAllocationPercent: 15, costAllocationDePercent: 5 })
    ];
    const remaining = remainingShares(rows);
    expect(remaining.parent).toBeCloseTo(0.55, 12);
    // The distribution consumes no German cost; the third target counts with its German 5 %
    expect(remaining.tax).toBeCloseTo(0.75, 12);
  });

  it('rejects a sum of 100 %, a duplicate target and a German allocation of a distribution', () => {
    expect(
      validateAllotmentRows([
        row({ costAllocationPercent: 60 }),
        row({ isinNew: 'FR0000121881', costAllocationPercent: 40 })
      ])
    ).toBe('SPIN_OFF_ALLOCATION_SUM');
    expect(validateAllotmentRows([row({}), row({})])).toBe('SPIN_OFF_TARGET_DUPLICATE');
    expect(validateAllotmentRows([row({ taxTreatmentDe: 'ZERO_COST_BASIS', costAllocationDePercent: 5 })])).toBe(
      'SPIN_OFF_ALLOCATION_DE_INVALID'
    );
    expect(validateAllotmentRows([row({ fromFactor: 0 })])).toBe('SPIN_OFF_RATIO_REQUIRED');
    expect(validateAllotmentRows([row({})])).toBeNull();
  });

  it('keeps a stored allocation that was not touched and looks up a target given by ISIN and currency', () => {
    const security = new Security();
    security.idSecuritycurrency = 7;
    security.isin = 'GB00BMWCFG91';
    security.currency = 'GBP';
    const stored: SpinOffAllotment = {
      idSecurityActionAllotment: 3,
      securityNew: security,
      isinNew: 'GB00BMWCFG91',
      fromFactor: 1,
      toFactor: 1,
      costAllocation: 0.1578947368,
      costAllocationSource: null,
      taxTreatmentDe: 'COST_SPLIT',
      costAllocationDe: null
    };
    const [kept, lookedUp] = allotmentsOfRows(
      [rowOfAllotment(stored, 1), row({ isinNew: ' fr0000121881 ', currency: 'EUR' })],
      [stored]
    );
    expect(kept.costAllocation).toBe(0.1578947368);
    expect(savedTarget(kept)?.idSecuritycurrency).toBe(7);
    expect(lookedUp.isinNew).toBe('FR0000121881');
    // Only the currency is sent, so the server can map the target without null primitives
    expect(lookedUp.securityNew).toEqual({ currency: 'EUR' });
    expect(savedTarget(lookedUp)).toBeNull();
    expect(lookedUp.costAllocation).toBe(0.2);
  });
});
