package grafioschtrader.repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Set;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.UpdateQuery;
import grafiosch.rest.UpdateCreateDeleteWithTenantJpaRepository;
import grafioschtrader.dto.WatchlistSecurityStatus;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Watchlist;
import grafioschtrader.reportviews.securitycurrency.SecuritycurrencyUDFGroup.IUDFEntityValues;

public interface WatchlistJpaRepository extends JpaRepository<Watchlist, Integer>, WatchlistJpaRepositoryCustom,
    UpdateCreateDeleteWithTenantJpaRepository<Watchlist> {

  Watchlist findByName(String name);

  /**
   * The tenant of every watchlist that contains an instrument, once per watchlist.
   *
   * @param idSecuritycurrency the security or currency pair
   * @return one tenant id per watchlist containing the instrument
   */
  @Query(value = """
      SELECT w.id_tenant FROM watchlist_sec_cur s JOIN watchlist w ON w.id_watchlist = s.id_watchlist
      WHERE s.id_securitycurrency = ?1""", nativeQuery = true)
  List<Integer> findTenantsOfWatchlistsContaining(Integer idSecuritycurrency);

  /**
   * Removes an instrument from every watchlist of every tenant, before the instrument itself is deleted.
   *
   * @param idSecuritycurrency the security or currency pair
   * @return the number of watchlists it was removed from
   */
  @UpdateQuery(value = "DELETE FROM watchlist_sec_cur WHERE id_securitycurrency = ?1", nativeQuery = true)
  int removeFromAllWatchlists(Integer idSecuritycurrency);

  List<Watchlist> findByIdTenantOrderByName(Integer idTenant);

  Watchlist findByIdWatchlistAndIdTenant(Integer idWatchlist, Integer idTenant);

  @Query(value = "SELECT count(s) FROM Watchlist w JOIN w.securitycurrencyList s WHERE w.idTenant = ?1 AND w.idWatchlist= ?2")
  Long countPostionsInWatchlist(Integer idTenant, Integer idWatchlist);

  @Query(value = "SELECT count(s) FROM Watchlist w JOIN w.securitycurrencyList s WHERE w.idTenant = ?1")
  Long countPostionsInAllWatchlistByIdTenant(Integer idTenant);

  @Query(value = "SELECT w.idWatchlist FROM Watchlist w JOIN w.securitycurrencyList s WHERE w.idTenant = ?1 AND s.idSecuritycurrency = ?2")
  List<Integer> getAllWatchlistsWithSecurityByIdSecuritycurrency(Integer idTenant, Integer idSecuritycurrency);

  /**
   * Returns the securities of one watchlist, without its currency pairs.
   *
   * <p>
   * {@code Watchlist.securitycurrencyList} is a lazy {@code @ManyToMany}, so walking it from a detached watchlist
   * throws {@code LazyInitializationException}. The scheduled alert evaluation resolves its scopes outside any
   * transaction, which is exactly that situation. This query also avoids loading the currency pairs the caller would
   * discard: every alert type measures an instrument price against a holding, a history or an indicator of that
   * instrument.
   * </p>
   *
   * @param idWatchlist the watchlist whose members are read
   * @return its securities, ordered by instrument id so a scope resolution is reproducible
   */
  @Query(value = """
      SELECT s FROM Watchlist w JOIN w.securitycurrencyList s WHERE w.idWatchlist = ?1 AND TYPE(s) = Security
        ORDER BY s.idSecuritycurrency""")
  List<Security> securitiesOfWatchlist(Integer idWatchlist);

  @Query(value = "SELECT count(w) FROM Watchlist w WHERE w.idTenant = ?1 AND w.idWatchlist IN (?2)")
  int getWatchlistByTenantAndWatchlistIds(Integer idTenant, Integer[] watchlistsIds);

  @UpdateQuery(value = "UPDATE watchlist_sec_cur wsc SET wsc.id_watchlist = ?2 WHERE wsc.id_watchlist = ?1 AND wsc.id_securitycurrency = ?3", nativeQuery = true)
  void moveUpdateSecuritycurrency(Integer idWatchlistSource, Integer idWatchlistTarget, Integer idSecuritycurrency);

  /**
   * Adds an instrument to a watchlist by inserting its row into the join table directly, so the target watchlist and
   * its lazy instrument collection need not be loaded. The caller must have checked tenant ownership, the entity limits
   * and that the instrument is not yet in the target watchlist, otherwise the primary key is violated.
   *
   * @param idWatchlistTarget  watchlist that receives the instrument
   * @param idSecuritycurrency security or currency pair to add
   */
  @UpdateQuery(value = "INSERT INTO watchlist_sec_cur (id_watchlist, id_securitycurrency) VALUES (?1, ?2)", nativeQuery = true)
  void copyInsertSecuritycurrency(Integer idWatchlistTarget, Integer idSecuritycurrency);

  /**
   * Atomically updates the last_timestamp for a watchlist only if it is null or older than the given threshold. Returns
   * the number of affected rows (0 or 1). Used to avoid race conditions when multiple concurrent requests check whether
   * an intraday price update is needed — only the first request succeeds and triggers the update.
   *
   * @param now         the new timestamp to set
   * @param idWatchlist the watchlist ID to update
   * @param threshold   the threshold time; only updates if the current last_timestamp is before this value
   * @return 1 if the row was updated (caller should trigger price update), 0 if already up-to-date
   */
  @Transactional
  @Modifying
  @Query(value = "UPDATE watchlist SET last_timestamp = ?1 WHERE id_watchlist = ?2"
      + " AND (last_timestamp IS NULL OR last_timestamp < ?3)", nativeQuery = true)
  int updateLastTimestampIfStale(LocalDateTime now, Integer idWatchlist, LocalDateTime threshold);

  /**
   * Lets the next report load intraday prices although the update interval has not passed, provided the watchlist holds
   * no instrument yet. Opening an empty watchlist reserves an update as well, because the performance watchlist also
   * refreshes the currency pairs of the tenant. Without this release, the instruments added right after creating a
   * watchlist would show their last closing price until the interval is over. Must be called before the first
   * instrument is added.
   *
   * @param idWatchlist the watchlist that is about to receive an instrument
   */
  @UpdateQuery(value = "UPDATE watchlist w SET w.last_timestamp = NULL WHERE w.id_watchlist = ?1"
      + " AND NOT EXISTS (SELECT 1 FROM watchlist_sec_cur wsc WHERE wsc.id_watchlist = w.id_watchlist)", nativeQuery = true)
  void releasePriceUpdateWhenEmpty(Integer idWatchlist);

  /**
   * Reads the stored timestamp after claiming an update, within the same short READ COMMITTED transaction. Returns the
   * winning caller's value even if another caller won between the ownership check and the conditional update. The row
   * stays locked until the reservation commits; this query must not run in the report's older REPEATABLE READ snapshot.
   *
   * @param idWatchlist the watchlist whose timestamp is read
   * @return the stored timestamp of the most recently reserved update attempt
   */
  @Query(value = "SELECT last_timestamp FROM watchlist WHERE id_watchlist = ?1 FOR UPDATE", nativeQuery = true)
  LocalDateTime getCurrentLastTimestamp(Integer idWatchlist);

  @Transactional
  @Modifying
  int deleteByIdWatchlistAndIdTenant(Integer idWatchlist, Integer idTenant);

  /**
   * Counts how many of the given watchlists belong to the tenant. Equal to the number of distinct ids exactly when all
   * of them are watchlists of that tenant.
   *
   * @param idTenant     the tenant that must own the watchlists
   * @param idsWatchlist the watchlist ids to check
   * @return the number of those watchlists owned by the tenant
   */
  long countByIdTenantAndIdWatchlistIn(Integer idTenant, Collection<Integer> idsWatchlist);

  /**
   * Retrieves each watchlist of the given tenant along with a flag indicating whether it contains any securities.
   *
   * @param idTenant the tenant ID whose watchlists are checked
   * @return a list of WatchlistSecurityStatus where each contains:
   *         <ul>
   *         <li>idWatchlist: watchlist ID</li>
   *         <li>hasSecurity: true if watchlist contains securities, false otherwise</li>
   *         </ul>
   */
  @Query(nativeQuery = true)
  List<WatchlistSecurityStatus> watchlistsOfTenantHasSecurity(Integer idTenant);

  /**
   * Adds to the watchlist all securities and currency pairs whose intraday data has not been refreshed within the
   * specified interval and have remaining retry quota.
   *
   * @param idWatchlist       the watchlist ID to insert into
   * @param daysSinceLastWork maximum days since last successful intraday load
   * @param retryIntraCounter minimum retry count threshold for intraday loads
   */
  @Query(nativeQuery = true)
  @Modifying(clearAutomatically = true)
  @Transactional
  void addInstrumentsWithIntradayPriceDataTrouble(Integer idWatchlist, Integer daysSinceLastWork,
      Short retryIntraCounter);

  /**
   * Adds to the watchlist all securities and currency pairs whose historical data has not been refreshed within the
   * specified interval and have remaining retry quota.
   *
   * @param idWatchlist            the watchlist ID to insert into
   * @param daysSinceLastWork      maximum days since last historical load
   * @param retryHistoricalCounter minimum retry count threshold for historical loads
   */
  @Query(nativeQuery = true)
  @Modifying(clearAutomatically = true)
  @Transactional
  void addInstrumentsWithHistoricalPriceDataTrouble(Integer idWatchlist, Integer daysSinceLastWork,
      Short retryHistoricalCounter);

  /**
   * Retrieves user-defined data (UDF) JSON values for the given watchlist, user, and entity types.
   *
   * @param idWatchlist the watchlist ID to query
   * @param idUser      the user ID who owns the UDF entries
   * @param entities    array of entity names to filter by (e.g., security)
   * @return a list of {@link IUDFEntityValues} projections containing entity ID and JSON values
   */
  @Query(nativeQuery = true)
  List<IUDFEntityValues> getUDFByIdWatchlistAndIdUserAndEntity(Integer idWatchlist, Integer idUser, String[] entities);

  /**
   * Returns the security IDs of watchlist entries that are already referenced elsewhere and therefore cannot be safely
   * deleted. A security is considered "used elsewhere" when at least one of the following holds:
   * <ul>
   * <li>it is referenced by a {@code transaction} row,</li>
   * <li>it belongs to another watchlist (excluding the one passed in),</li>
   * <li>it is mapped as the underlying instrument of a {@code risk_free_rate_mapping} entry.</li>
   * </ul>
   * The result is sorted ascending so callers may use binary search.
   *
   * @param idWatchlist the watchlist ID to inspect (this watchlist is excluded from the "other watchlist" branch)
   * @return ascending-sorted array of security-currency IDs that are referenced elsewhere
   */
  @Query(nativeQuery = true)
  int[] watchlistSecuritiesHasTransactionOrOtherWatchlist(Integer idWatchlist);

  /**
   * Deletes specified securities from a watchlist belonging to a tenant.
   *
   * @param idTenant    the tenant ID who owns the watchlist
   * @param idWatchlist the watchlist ID to delete from
   * @param ids         list of security or currency IDs to remove
   * @return the number of rows deleted
   */
  @Transactional
  @Modifying
  @Query(nativeQuery = true)
  int deleteByIdTenantAndWatchlistAndIds(Integer idTenant, Integer idWatchlist, List<Integer> ids);

  /**
   * Retrieves currency-pair security IDs that are referenced by portfolios, cash accounts, transactions, or other
   * watchlists—but not by this watchlist. Such instruments can no longer be permanently deleted. As they are already
   * referenced. A pair of twice the same currency, such as CHF/CHF, is never needed to convert the currency of a
   * portfolio or cash account and does not count as referenced by one.
   *
   * @param idWatchlist the watchlist ID to exclude
   * @return an array of currency-pair security IDs
   */
  @Query(nativeQuery = true)
  int[] watchlistCurrencypairsHasReferencesButThisWatchlist(Integer idWatchlist);

  /**
   * Retrieves security IDs in the watchlist that have at least one split or dividend record.
   *
   * @param idWatchlist the watchlist ID to inspect
   * @return a set of security-currency IDs with splits or dividends
   */
  @Query(nativeQuery = true)
  Set<Integer> hasSplitOrDividendByWatchlist(Integer idWatchlist);

  /**
   * Retrieves security IDs in the watchlist that have open or closed transactions under the specified tenant.
   *
   * @param idWatchlist the watchlist ID to inspect
   * @param idTenant    the tenant ID to filter transactions
   * @return an array of security-currency IDs with any transaction for this tenant
   */
  @Query(nativeQuery = true)
  int[] watchlistSecuritiesHasOpenOrClosedTransactionForThisTenant(Integer idWatchlist, Integer idTenant);

  @Query(nativeQuery = true)
  List<Object[]> getSharedUDFByIdWatchlistAndIdUser(Integer idWatchlist, Integer idUser, String[] entities);
}
