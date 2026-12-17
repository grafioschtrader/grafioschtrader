import { describe, expect, it } from 'vitest';
import { decimalOfRatio, ratioOfDecimal } from './merger-ratio';

describe('Merger exchange ratio', () => {
  it.each([
    [0.0776, 1250, 97],
    [1.5, 2, 3],
    [0.000001, 1000000, 1],
    [2147483647, 1, 2147483647]
  ])('converts %d successor shares per old share in both directions', (value, fromFactor, toFactor) => {
    expect(ratioOfDecimal(value)).toEqual({ fromFactor, toFactor });
    expect(decimalOfRatio(fromFactor, toFactor)).toBe(value);
  });

  it('uses six decimal places and checks the reduced factors', () => {
    expect(decimalOfRatio(3, 2)).toBe(0.666667);
    expect(ratioOfDecimal(1 / 3)).toEqual({ fromFactor: 1000000, toFactor: 333333 });
    expect(ratioOfDecimal(2147.483648)).toEqual({ fromFactor: 15625, toFactor: 33554432 });
    expect(ratioOfDecimal(2147.483649)).toBeNull();
  });

  it('rejects missing, invalid or unrepresentable ratios', () => {
    for (const value of [NaN, Infinity, -1, 0, 0.0000001, 2147483648]) expect(ratioOfDecimal(value)).toBeNull();
    expect(decimalOfRatio(0, 1)).toBeNull();
    expect(decimalOfRatio(null, null)).toBeNull();
  });
});
