package grafioschtrader.research;

import java.util.List;

/**
 * What the model still needs before it can give a result. The server resolves the source ids and builds the search text
 * itself.
 *
 * @param search a further search, null when sources are requested
 * @param read   ids of sources of the result lists
 */
public record ResearchRequest(SearchRequest search, List<String> read) {

  /**
   * @param identifiers ISIN, CUSIP, ticker or name, each of which occurs in the case or a source already read
   * @param event       name of a search term the assignment offers
   */
  public record SearchRequest(List<String> identifiers, String event) {
  }
}
