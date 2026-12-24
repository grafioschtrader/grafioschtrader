package grafioschtrader.research;

import java.util.Collection;
import java.util.Map;

import grafioschtrader.research.SecurityActionWebSearch.Hit;

/**
 * What a run has collected when it asks the model.
 *
 * @param hits      the search results by their source id
 * @param documents the sources that were read by their source id
 * @param failed    ids of the sources that could not be read
 * @param terms     identifiers and names that select the lines of a long source
 * @param note      what became of the last request, empty without one
 */
public record ResearchMaterial(Map<String, Hit> hits, Map<String, SourceDocument> documents, Collection<String> failed,
    Collection<String> terms, String note) {

  private static final String LAST_ROUND = """
      This is the last round. Answer with the result, a request is no longer possible.
      """;

  /**
   * Appends the search results, the numbered lines of the sources and the notes to the message of a round.
   *
   * @param text      the message, which describes the case so far
   * @param lastRound true when the model has to give the result
   */
  public void appendTo(StringBuilder text, boolean lastRound) {
    appendHits(text);
    documents.values().forEach(
        document -> text.append("\nSOURCE ").append(document.id()).append(' ').append(document.url()).append('\n')
            .append(document.numberedLines(terms)).append("END OF SOURCE ").append(document.id()).append('\n'));
    if (!note.isEmpty()) {
      text.append('\n').append(note).append('\n');
    }
    if (lastRound) {
      text.append('\n').append(LAST_ROUND);
    }
  }

  private void appendHits(StringBuilder text) {
    text.append("\nSEARCH RESULTS\n");
    if (hits.isEmpty()) {
      text.append("none\n");
    }
    hits.forEach((id, hit) -> {
      String state = documents.containsKey(id) ? " [read, text below]" : failed.contains(id) ? " [cannot be read]" : "";
      text.append(id).append(state).append(' ').append(hit.url()).append("\n   ").append(oneLine(hit.title()))
          .append("\n   ").append(oneLine(hit.description())).append('\n');
    });
  }

  private static String oneLine(String text) {
    return text.replaceAll("\\s+", " ").strip();
  }
}
