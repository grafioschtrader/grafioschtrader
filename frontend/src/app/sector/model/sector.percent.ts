/**
 * Shares travel as fractions; the views show them as percentages. These helpers only rescale a value for display and
 * keep an absent value absent.
 */
export function fractionToPercent(fraction: number | null | undefined): number | null {
  return fraction == null ? null : fraction * 100;
}
