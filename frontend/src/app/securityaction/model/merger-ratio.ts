/** Largest whole quantity accepted by the action's integer fields. */
export const MAX_FACTOR = 2_147_483_647;

/** Convert new shares per old share into the reduced old-to-new ratio at the input's six-place precision. */
export function ratioOfDecimal(value: number): { fromFactor: number; toFactor: number } | null {
  if (!Number.isFinite(value) || value <= 0 || value > MAX_FACTOR) return null;
  const scale = 1_000_000;
  const units = Math.round(value * scale);
  if (!units) return null;
  let divisor = scale;
  let remainder = units;
  while (remainder) {
    [divisor, remainder] = [remainder, divisor % remainder];
  }
  const toFactor = units / divisor;
  return toFactor > MAX_FACTOR ? null : { fromFactor: scale / divisor, toFactor };
}

/** Decimal display of a saved ratio. The two exact factors remain authoritative when editing. */
export function decimalOfRatio(fromFactor: number | null, toFactor: number | null): number | null {
  if (
    fromFactor == null ||
    toFactor == null ||
    ![fromFactor, toFactor].every((n) => Number.isInteger(n) && n > 0 && n <= MAX_FACTOR)
  )
    return null;
  return Math.round((toFactor / fromFactor) * 1_000_000) / 1_000_000 || null;
}
