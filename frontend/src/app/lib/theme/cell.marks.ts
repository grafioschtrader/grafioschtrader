/**
 * Backgrounds of cells that mark a deviation more strongly the larger it is. They mix the `--gt-*` tokens of
 * `lib/styles.css`, so the strength follows the color scheme without the caller knowing it: the translucent red that
 * stands out on a white page is hardly visible on a dark one.
 */
export class CellMarks {
  /**
   * Red that grows from a light tint to the strongest mark.
   *
   * @param fraction - Strength in [0, 1]; 0 already yields the light tint
   * @returns A CSS color
   */
  static redRampBackground(fraction: number): string {
    return `color-mix(in srgb, var(--gt-ramp-red-to-bg) ${(fraction * 100).toFixed(1)}%, var(--gt-ramp-red-from-bg))`;
  }

  /**
   * Red that fades to no color at all.
   *
   * @param fraction - Strength in [0, 1]; 0 is transparent
   * @returns A CSS color
   */
  static redFadeBackground(fraction: number): string {
    return `color-mix(in srgb, var(--gt-fade-red-bg) ${(fraction * 100).toFixed(1)}%, transparent)`;
  }
}
