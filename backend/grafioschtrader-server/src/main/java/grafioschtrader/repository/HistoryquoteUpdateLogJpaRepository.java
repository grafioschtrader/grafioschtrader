package grafioschtrader.repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import grafioschtrader.entities.HistoryquoteUpdateLog;

/**
 * Repository for managing historical price update log entries. Provides methods to query the update history per stock
 * exchange and retrieve recent update records for monitoring.
 */
public interface HistoryquoteUpdateLogJpaRepository extends JpaRepository<HistoryquoteUpdateLog, Integer> {

  /**
   * Finds all update log entries for a specific stock exchange, ordered by timestamp descending.
   *
   * @param idStockexchange the stock exchange ID to filter by
   * @return list of update log entries for the specified exchange, most recent first
   */
  List<HistoryquoteUpdateLog> findByIdStockexchangeOrderByUpdateTimestampDesc(Integer idStockexchange);

  /**
   * Retrieves the most recent 100 update log entries across all exchanges. Useful for monitoring overall system
   * activity and recent update history.
   *
   * @return list of the 100 most recent update log entries, ordered by timestamp descending
   */
  List<HistoryquoteUpdateLog> findTop100ByOrderByUpdateTimestampDesc();

  /**
   * Counts the securities that have received at least one price since the start of an update. A successful request to a
   * data source is no proof of that, on a holiday it delivers nothing.
   *
   * @param idsStockexchange the updated stock exchanges
   * @param oldestQuoteDate  prices of earlier days are not considered, which keeps the query on the recent part of the
   *                         history
   * @param since            start of the update (UTC)
   * @return one row per exchange with at least one such security
   */
  @Query(value = """
      SELECT s.id_stockexchange AS idStockexchange, COUNT(DISTINCT s.id_securitycurrency) AS securities
      FROM security s JOIN historyquote h ON h.id_securitycurrency = s.id_securitycurrency
      WHERE s.id_stockexchange IN (?1) AND h.date >= ?2 AND h.create_modify_time >= ?3
      GROUP BY s.id_stockexchange""", nativeQuery = true)
  List<ExchangeNewQuotes> countSecuritiesWithNewQuotes(List<Integer> idsStockexchange, LocalDate oldestQuoteDate,
      LocalDateTime since);

  /** Number of securities of a stock exchange with new prices. */
  interface ExchangeNewQuotes {
    Integer getIdStockexchange();

    Integer getSecurities();
  }
}
