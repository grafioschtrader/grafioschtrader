package grafioschtrader.connector.sector;

import java.time.Duration;

import grafioschtrader.types.SectorSource;

/** A single source of observations about the canonical sector of an equity issue. */
public interface IEquitySectorConnector {

  SectorSource getSectorSource();

  /** Whether deployment and source settings permit using this connector. */
  boolean isAvailable();

  /** Whether the source can identify the issue before a network request is budgeted. */
  boolean supports(EquityIssueKey key);

  /**
   * Reads one observation without changing any persistent data.
   *
   * @param key public identifiers of the issue
   * @return provider answer with the original dataset and key
   * @throws Exception when the request cannot be completed
   */
  ClassificationAnswer classify(EquityIssueKey key) throws Exception;

  /** Minimum pause between requests to this source. */
  Duration getPause();

  /** Whether the failure applies to the whole source for the rest of the run. */
  default boolean stopsSource(ClassificationAnswer answer) {
    return answer.httpStatus() == 401 || answer.httpStatus() == 403;
  }
}
