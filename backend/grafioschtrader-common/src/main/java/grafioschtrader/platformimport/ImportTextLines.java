package grafioschtrader.platformimport;

import java.util.ArrayList;
import java.util.List;

/**
 * The lines of a template or document as they are matched: without blank lines and with single spaces. Each line keeps
 * its number in the original text, so that a finding points to the line the user sees.
 *
 * @param lines       the normalized lines
 * @param lineNumbers number of each line in the original text, counted from 1
 */
public record ImportTextLines(String[] lines, int[] lineNumbers) {

  /**
   * Splits a text. CRLF, CR and LF are equal.
   *
   * @param text      the original text
   * @param trimLines whether every line loses its surrounding spaces, as a document does; a template only loses those
   *                  at the start and the end of the whole text
   */
  public static ImportTextLines of(String text, boolean trimLines) {
    List<String> kept = new ArrayList<>();
    List<Integer> numbers = new ArrayList<>();
    String[] original = text.split("\r\n|\r|\n", -1);
    for (int i = 0; i < original.length; i++) {
      if (!original[i].matches("\\s*")) {
        String line = original[i].replaceAll(" +", " ");
        kept.add(trimLines ? line.trim() : line);
        numbers.add(i + 1);
      }
    }
    if (!kept.isEmpty()) {
      kept.set(0, kept.getFirst().stripLeading());
      kept.set(kept.size() - 1, kept.getLast().stripTrailing());
    }
    return new ImportTextLines(kept.toArray(String[]::new), numbers.stream().mapToInt(Integer::intValue).toArray());
  }
}
