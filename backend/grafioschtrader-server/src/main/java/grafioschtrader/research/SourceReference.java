package grafioschtrader.research;

import java.util.List;

/**
 * The lines of a source that prove a claim of the model, each as the first and last line number.
 *
 * @param source id of the source
 * @param ids    lines that name the security
 * @param date   lines that state the date
 * @param terms  lines that state what happened
 */
public record SourceReference(String source, List<Integer> ids, List<Integer> date, List<Integer> terms) {
}
