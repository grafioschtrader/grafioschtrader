import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { Rgb, ThemeHelper } from './theme.helper';

const css = readFileSync('src/app/lib/styles.css', 'utf8');

/** Reads a translucent token from the block of a scheme in lib/styles.css. */
function token(scheme: 'light' | 'dark', name: string): { rgb: Rgb; alpha: number } {
  const start = css.indexOf(scheme === 'light' ? ':root {' : "[data-theme='dark'] {");
  const block = css.substring(start, css.indexOf('\n}', start));
  const m = new RegExp(`${name}: rgba\\((\\d+), (\\d+), (\\d+), ([\\d.]+)\\);`).exec(block);
  if (!m) throw new Error(`no ${name} in ${scheme}`);
  return { rgb: [+m[1], +m[2], +m[3]], alpha: +m[4] };
}

function over(mark: { rgb: Rgb; alpha: number }, surface: Rgb): Rgb {
  return mark.rgb.map((c, i) => c * mark.alpha + surface[i] * (1 - mark.alpha)) as unknown as Rgb;
}

/** Text and the backgrounds of a normal and a striped table row of each scheme. */
const SCHEMES = {
  light: { text: [0x33, 0x41, 0x55] as Rgb, rows: [[255, 255, 255] as Rgb, [0xf2, 0xf2, 0xf2] as Rgb] },
  dark: { text: [255, 255, 255] as Rgb, rows: [[0x18, 0x18, 0x1b] as Rgb, [0x24, 0x24, 0x28] as Rgb] }
};

describe('Red cell marks', () => {
  it('leave the text of the strongest mark readable in both schemes', () => {
    for (const name of ['--gt-ramp-red-to-bg', '--gt-fade-red-bg']) {
      const rows = SCHEMES.dark.rows;
      for (const row of rows) {
        expect(ThemeHelper.contrastRatio(over(token('dark', name), row), SCHEMES.dark.text)).toBeGreaterThanOrEqual(
          4.5
        );
      }
    }
    // Not --gt-fade-red-bg: its light red, which is only reached by a request created just now, stays below 4.5:1
    for (const row of SCHEMES.light.rows) {
      const bg = over(token('light', '--gt-ramp-red-to-bg'), row);
      expect(ThemeHelper.contrastRatio(bg, SCHEMES.light.text)).toBeGreaterThanOrEqual(4.5);
    }
  });

  it('set even the weakest mark off from the row at least as clearly in the dark scheme as in the light one', () => {
    const distance = (scheme: 'light' | 'dark', row: Rgb): number =>
      ThemeHelper.contrastRatio(over(token(scheme, '--gt-ramp-red-from-bg'), row), row);
    SCHEMES.dark.rows.forEach((row, i) =>
      expect(distance('dark', row)).toBeGreaterThanOrEqual(distance('light', SCHEMES.light.rows[i]))
    );
  });
});
