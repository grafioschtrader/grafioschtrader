package grafioschtrader.securityaction.research;

import java.io.IOException;
import java.util.List;

/** A web search that finds public sources about a security action. */
public interface SecurityActionWebSearch {

  /**
   * One result of a search.
   *
   * @param url         address of the page
   * @param title       its title
   * @param description short text of the search service, may be empty
   */
  record Hit(String url, String title, String description) {
  }

  /** @return true when the installation has a key for the search service */
  boolean isConfigured();

  /**
   * Searches the web.
   *
   * @param query the search text
   * @return the results, the best first
   * @throws IOException          when the service cannot be reached or refuses the request
   * @throws InterruptedException when the thread is interrupted while it waits
   */
  List<Hit> search(String query) throws IOException, InterruptedException;
}
