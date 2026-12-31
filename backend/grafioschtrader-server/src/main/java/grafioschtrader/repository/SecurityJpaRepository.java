package grafioschtrader.repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.hibernate.jpa.HibernateHints;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.EntityGraph.EntityGraphType;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.jpa.repository.query.Procedure;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.rest.UpdateCreateJpaRepository;
import grafioschtrader.dto.IHistoryquoteQualityFlat;
import grafioschtrader.dto.IOutsideActiveRangeDetail;
import grafioschtrader.dto.ISecurityOutsideActiveRange;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.projection.IFormulaSecurityLoad;
import grafioschtrader.entities.projection.IdSecurityCurrencyPairInfo;
import grafioschtrader.entities.projection.SecurityPeriodClose;
import grafioschtrader.entities.projection.SecurityYearClose;
import grafioschtrader.priceupdate.historyquote.SecurityCurrencyMaxHistoryquoteData;
import grafioschtrader.reportviews.historyquotequality.IHistoryquoteQualityWithSecurityProp;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;

/**
 * Spring Data JPA repository for managing Security entities
 */
public interface SecurityJpaRepository extends SecurityCurrencypairJpaRepository<Security>,
    JpaSpecificationExecutor<Security>, SecurityJpaRepositoryCustom, UpdateCreateJpaRepository<Security> {

  /**
   * Security.findByConnectorSymbol joins the security with its feed settings.
   *
   * @param connectorId full history or intraday connector ID
   * @param symbol      case-insensitive symbol on that connector
   * @param currency    required listing currency
   * @param idTenant    tenant allowed to see its own private listings
   * @return matching visible listings in ID order
   */
  @Query(nativeQuery = true)
  List<Security> findByConnectorSymbol(String connectorId, String symbol, String currency, Integer idTenant);

  /**
   * Securities that may take part in the GTNet price exchange, active ones only. A private security belongs to a single
   * tenant and is never exchanged with a peer, so it is left out here as everywhere else in GTNet.
   *
   * @param date securities whose activeToDate lies after this date are returned
   * @return the active, non-private securities carrying an ISIN
   */
  List<Security> findByActiveToDateAfterAndIsinIsNotNullAndIdTenantPrivateIsNull(LocalDate date);

  /**
   * Securities that may take part in the GTNet price exchange, inactive ones included.
   *
   * @return the non-private securities carrying an ISIN
   */
  List<Security> findByIsinIsNotNullAndIdTenantPrivateIsNull();

  /**
   * Returns IDs of securities configured to receive intraday prices via GTNet. Private securities are excluded: asking
   * a peer for the price of an instrument one tenant keeps to itself would disclose that instrument.
   */
  @Query("SELECT s.idSecuritycurrency FROM Security s WHERE s.gtNetLastpriceRecv = true AND s.idTenantPrivate IS NULL")
  Set<Integer> findIdsWithGtNetLastpriceRecv();

  /**
   * Returns IDs of securities configured to send intraday prices via GTNet. Private securities are excluded: they
   * belong to a single tenant and are never offered to a peer.
   */
  @Query("SELECT s.idSecuritycurrency FROM Security s WHERE s.gtNetLastpriceSend = true AND s.idTenantPrivate IS NULL")
  Set<Integer> findIdsWithGtNetLastpriceSend();

  /**
   * Returns IDs of securities configured to receive historical prices via GTNet. Private securities are excluded, for
   * the reason given on {@link #findIdsWithGtNetLastpriceRecv()}.
   */
  @Query("SELECT s.idSecuritycurrency FROM Security s WHERE s.gtNetHistoricalRecv = true AND s.idTenantPrivate IS NULL")
  Set<Integer> findIdsWithGtNetHistoricalRecv();

  /**
   * Returns IDs of securities configured to send historical prices via GTNet. Private securities are excluded, for the
   * reason given on {@link #findIdsWithGtNetLastpriceSend()}.
   */
  @Query("SELECT s.idSecuritycurrency FROM Security s WHERE s.gtNetHistoricalSend = true AND s.idTenantPrivate IS NULL")
  Set<Integer> findIdsWithGtNetHistoricalSend();

  /**
   * Finds securities modified after the given timestamp for GTNet sync. Also includes securities where
   * gtNetLastModifiedTime is NULL (never synced before). Private securities are excluded, because their exchange
   * configuration is never published to a peer.
   */
  @Query("SELECT s FROM Security s WHERE (s.gtNetLastModifiedTime > ?1 OR s.gtNetLastModifiedTime IS NULL) AND s.isin IS NOT NULL AND s.idTenantPrivate IS NULL")
  List<Security> findByGtNetLastModifiedTimeAfterAndIsinIsNotNull(LocalDateTime timestamp);

  /**
   * Finds all securities with GTNet send flags enabled (lastprice or historical). Used for full recreation mode where
   * all eligible instruments are synchronized. Private securities are excluded.
   */
  @Query("SELECT s FROM Security s WHERE s.isin IS NOT NULL AND s.idTenantPrivate IS NULL AND (s.gtNetLastpriceSend = true OR s.gtNetHistoricalSend = true)")
  List<Security> findAllWithGtNetSendEnabled();

  /**
   * Executes the `deleteUpdateHistoryQuality` stored procedure to refresh the historyquote_quality metrics for all
   * securities.
   * <p>
   * This procedure clears existing quality records and regenerates completeness and creation‐type statistics (missing
   * days, connectorCreated, manualImported, etc.) along with quality percentages based on current historyquote data.
   * :contentReference[oaicite:0]{index=0}:contentReference[oaicite:1]{index=1}
   */
  @Procedure(procedureName = "deleteUpdateHistoryQuality")
  void deleteUpdateHistoryQuality();

  Security findByName(String name);

  List<Security> findByIdSecuritycurrencyInOrderByName(Set<Integer> idSecuritycurrencyIds);

  /**
   * Lists every security that a main tenant traded outside its active range or still holds after its end. A transaction
   * counts when the day of its {@code transaction_time} (local wall-clock time) lies before {@code active_from_date} or
   * after {@code active_to_date}, whatever its type; a holding counts when its period is still open, its units are not
   * zero and {@code active_to_date} lies before today. Only tenants of kind {@code TenantKindType.MAIN} are considered,
   * because a simulation copy repeats the data of its source tenant.
   *
   * Named query: Security.getSecuritiesOutsideActiveRange
   *
   * @param today the client's today, the reference for an open position after the end
   * @return one row per security, unordered; the first and last outside dates span only the transactions outside the
   *         range and are null for a security with open positions only
   */
  @Query(nativeQuery = true)
  List<ISecurityOutsideActiveRange> getSecuritiesOutsideActiveRange(LocalDate today);

  /**
   * Counts the references to a security that forbid deleting it, everything except watchlists and the data the security
   * owns (prices, dividends, splits, periods and the rows deleted with it by cascade): transactions, security
   * transfers, standing orders, security actions and spin-off targets, algorithmic trading, correlation sets, derived
   * instruments and their links, risk-free rate mappings, benchmarks of portfolios, tenants and indicator columns, the
   * sector configuration and compositions of other securities, and the tax corrections and settings of a tenant.
   *
   * Named query: Security.countUsagesOutsideWatchlists
   *
   * @param idSecuritycurrency the security
   * @return the number of such references, 0 when only watchlists refer to it
   */
  @Query(nativeQuery = true)
  int countUsagesOutsideWatchlists(Integer idSecuritycurrency);

  /**
   * Lists the transactions of main tenants outside the active range of one security and their positions still open
   * after its end, with tenant, portfolio and securities account. A dividend or fee may carry no securities account, so
   * portfolio and account of a transaction row can be null.
   *
   * Named query: Security.getOutsideActiveRangeDetail
   *
   * @param idSecuritycurrency the security
   * @param today              the client's today, the reference for an open position after the end
   * @return transaction rows (kind {@code T}) and open position rows (kind {@code O}), ordered by tenant name, then by
   *         transaction time or start of the holding period
   */
  @Query(nativeQuery = true)
  List<IOutsideActiveRangeDetail> getOutsideActiveRangeDetail(Integer idSecuritycurrency, LocalDate today);

  Security findByIsinAndCurrency(String isin, String currencySecurity);

  /**
   * Locks a security until the end of the transaction and reads its present state. A security the session already
   * manages is refreshed: with open-in-view it may have been read long before the transaction, and Hibernate would
   * otherwise return that state with its old version, so that the next update of the row fails.
   *
   * @param id the security
   * @return the locked security in its present state, empty when it does not exist
   */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @QueryHints(@QueryHint(name = HibernateHints.HINT_CACHE_MODE, value = "REFRESH_SESSION"))
  @Query("SELECT s FROM Security s WHERE s.idSecuritycurrency = :id")
  Optional<Security> findByIdForSecurityAction(Integer id);

  List<Security> findByIsin(String isin);

  /** Public instruments of several ISINs. One ISIN can occur in several currencies. */
  List<Security> findByIsinInAndIdTenantPrivateIsNull(Collection<String> isins);

  /** Like {@link #findByIsinInAndIdTenantPrivateIsNull}, with exchange and asset class read by the same statement. */
  @Query("""
      SELECT s FROM Security s JOIN FETCH s.stockexchange JOIN FETCH s.assetClass
      WHERE s.isin IN ?1 AND s.idTenantPrivate IS NULL""")
  List<Security> findPublicWithExchangeByIsinIn(Collection<String> isins);

  List<Security> findAllByIsinIn(Set<String> isinSet);

  boolean existsByIdInstrumentLogo(Integer idInstrumentLogo);

  /** A ticker is not unique, for example a security keeps the one of the security it has replaced. */
  List<Security> findByTickerSymbolAndCurrency(String tickerSymbol, String currencySecurity);

  List<Security> findByTickerSymbol(String tickerSymbol);

  List<Security> findByActiveToDateGreaterThanEqualAndIdTenantPrivateIsNullOrIdTenantPrivateOrderByName(LocalDate date,
      Integer idTenantPrivate);

  List<Security> findByTickerSymbolInOrderByIdSecuritycurrency(Set<String> tickers);

  List<Security> findByAssetClass_CategoryTypeInAndAssetClass_SpecialInvestmentInstrumentInAndActiveToDateAfterAndIdTenantPrivateIsNull(
      Set<Byte> categoryTypes, Set<Byte> specialInvestmentInstruments, LocalDate date);

  // Catch history quotes as well for this Security
  @Override
  @EntityGraph(value = "graph.security.historyquote", type = EntityGraphType.FETCH)
  Security findByIdSecuritycurrency(Integer idSecuritycurrency);

  //@formatter:off
  /**
   * Retrieves a Security by its ID only if it is publicly accessible or belongs to the specified tenant.
   * <p>
   * The query selects a Security where:
   * <ul>
   *   <li><code>idSecuritycurrency</code> matches the given ID, and</li>
   *   <li><code>idTenantPrivate</code> is null (public) or equals the provided tenantPrivate ID.</li>
   * </ul>
   *
   * @param idSecuritycurrency the identifier of the Security to retrieve
   * @param idTenantPrivate    the tenant ID for private securities (ignored for public securities)
   * @return the matching Security entity, or null if no accessible security is found
   */
  //@formatter:on
  @Query(value = "SELECT s FROM Security s WHERE s.idSecuritycurrency = ?1 AND (s.idTenantPrivate IS NULL OR s.idTenantPrivate = ?2)")
  Security findByIdTenantPrivateIsNullOrIdTenantPrivateAndIdSecuritycurrency(Integer idSecuritycurrency,
      Integer idTenantPrivate);

  //@formatter:off
  /**
   * Finds active securities in the given watchlist that have experienced failed intraday price loads
   * and still have a configured intraday connector (e.g., Yahoo Finance).
   * <p>
   * Filters for:
   * <ul>
   *   <li>retryIntraLoad > 0: one or more previous failures to fetch intraday prices</li>
   *   <li>activeToDate ≥ today: security is still active</li>
   *   <li>idConnectorIntra is not null: a valid external intraday price connector is configured</li>
   * </ul>
   *
   * @param idTenant    the tenant ID owning the watchlist
   * @param idWatchlist the watchlist ID
   * @return a list of Security entities that need intraday price reload attempts
   */
  //@formatter:on
  @Query(value = """
      SELECT s FROM Watchlist w JOIN w.securitycurrencyList s
      WHERE w.idTenant = ?1 AND w.idWatchlist = ?2 AND s.retryIntraLoad > 0 AND s.activeToDate >= CURDATE()
      AND s.idConnectorIntra IS NOT NULL""")
  List<Security> findWithConnectorByIdTenantAndIdWatchlistWhenRetryIntraGreaterThan0(Integer idTenant,
      Integer idWatchlist);

  //@formatter:off
  /**
   * Finds derived securities (those linked via idLinkSecuritycurrency) in the specified watchlist
   * that have experienced failed intraday price loads and are still active.
   * <p>
   * A “derived” security is one whose price is computed from another security via a formula
   * (idLinkSecuritycurrency not null).  This query selects only those entries where:
   * <ul>
   *   <li>retryIntraLoad > 0: at least one previous failure to fetch intraday prices</li>
   *   <li>activeToDate ≥ today: the security is not yet deactivated</li>
   * </ul>
   * These derived securities will need recalculation once their base security prices are available.
   *
   * @param idTenant    the tenant ID owning the watchlist
   * @param idWatchlist the watchlist ID
   * @return a list of derived Security entities pending intraday price recalculation
   */
  //@formatter:on
  @Query(value = """
      SELECT s FROM Watchlist w JOIN w.securitycurrencyList s
      WHERE w.idTenant = ?1 AND w.idWatchlist = ?2 AND s.retryIntraLoad > 0
      AND s.activeToDate >= CURDATE() AND s.idLinkSecuritycurrency IS NOT NULL""")
  List<Security> findDerivedByIdTenantAndIdWatchlistWhenRetryIntraGreaterThan0(Integer idTenant, Integer idWatchlist);

  //@formatter:off
  /**
   * Retrieves all derived securities (i.e., those whose prices are computed from another security)
   * that have not yet loaded any historical quotes and have retryHistoryLoad below the specified threshold.
   * <p>
   * Filters for:
   * <ul>
   *   <li>`idLinkSecuritycurrency` is not null: security is derived from another security</li>
   *   <li>`retryHistoryLoad < retryHistoryLoad`: has remaining retry attempts</li>
   *   <li>no entries in `historyquoteList`: history quotes have not been loaded</li>
   * </ul>
   *
   * @param retryHistoryLoad the maximum retryHistoryLoad value; only securities with a lower count are returned
   * @return a list of derived Security entities pending their first history quote load
   */
  //@formatter:on
  @Query(value = """
      SELECT s FROM Security s WHERE s.idLinkSecuritycurrency IS NOT NULL
      AND s.retryHistoryLoad < ?1 AND NOT EXISTS (SELECT h FROM s.historyquoteList h)""")
  List<Security> findDerivedEmptyHistoryquoteByMaxRetryHistoryLoad(short retryHistoryLoad);

  //@formatter:off
  /**
   * Retrieves the most recent history quote date for each security in the specified watchlist
   * that has pending historical-reload failures and an active history connector.
   * <p>
   * Filters for:
   * <ul>
   *   <li>retryHistoryLoad > 0: one or more failed history-load attempts</li>
   *   <li>activeToDate ≥ quote date: security still active at the time of its latest quote</li>
   *   <li>idConnectorHistory not null: a configured external history connector</li>
   * </ul>
   * Results are grouped by security and include only those with at least one quote.
   *
   * @param idTenant    the tenant ID owning the watchlist
   * @param idWatchlist the watchlist ID
   * @return a list of SecurityCurrencyMaxHistoryquoteData projections containing each Security
   *         and its latest history-quote date
   */
  //@formatter:on
  @Query(value = """
      SELECT s as securityCurrency, MAX(h.date) AS date FROM Watchlist w JOIN w.securitycurrencyList s JOIN s.historyquoteList h
      WHERE w.idTenant = ?1 AND w.idWatchlist = ?2 AND s.retryHistoryLoad > 0 AND s.activeToDate >= h.date
      AND s.idConnectorHistory IS NOT NULL GROUP BY s.idSecuritycurrency HAVING s.activeToDate > MAX(h.date)""")
  List<SecurityCurrencyMaxHistoryquoteData<Security>> findByIdTenantAndIdWatchlistWhenRetryHistroyGreaterThan0(
      Integer idTenant, Integer idWatchlist);

  //@formatter:off
  /**
   * Retrieves all tradable securities in the specified watchlist for a tenant.
   * <p>
   * Filters for:
   * <ul>
   *   <li>Watchlist belonging to the given tenant (idTenant) and watchlist ID (idWatchlist).</li>
   *   <li>Securities whose special investment instrument is not NON_INVESTABLE_INDICES (10).</li>
   * </ul>
   * Results are ordered by the security name.
   *
   * @param idTenant    the tenant ID owning the watchlist
   * @param idWatchlist the watchlist ID
   * @return a list of Security entities that are tradable within the watchlist
   */
  //@formatter:on
  @Query(value = """
      SELECT s FROM Watchlist w JOIN w.securitycurrencyList s
      WHERE w.idTenant = ?1 AND w.idWatchlist = ?2 AND s.assetClass.specialInvestmentInstrument <> 10 ORDER BY s.name""")
  List<Security> getTradableSecuritiesByTenantAndIdWatschlist(Integer idTenant, Integer idWatchlist);

  //@formatter:off
  /**
   * Retrieves the most recent history-quote date for each active Security that has a configured history connector
   * and remaining retry attempts below the specified threshold.
   * <p>
   * - Filters for Security entities where retryHistoryLoad &lt; maxHistoryRetry and idConnectorHistory is not null.
   * - Joins to historyquoteList to find the maximum quote date per security.
   * - Includes only securities still active at their latest quote date (activeToDate ≥ MAX(h.date)).
   * - Orders results by security ID.
   *
   * With or without this clause "ORDER BY s.idSecuritycurrency" we get more rows than without it. Why?
   *
   * @param maxHistoryRetry the upper limit for retryHistoryLoad; securities with lower values are included
   * @return a list of SecurityCurrencyMaxHistoryquoteData projections, each containing a Security and its latest quote date
   */
  //@formatter:on
  @Query(value = """
      SELECT s as securityCurrency, MAX(h.date) AS date FROM Security s JOIN s.historyquoteList h
      WHERE s.retryHistoryLoad < ?1 AND s.idConnectorHistory IS NOT NULL GROUP BY h.idSecuritycurrency
      HAVING s.activeToDate > MAX(h.date) ORDER BY s.idSecuritycurrency""")
  List<SecurityCurrencyMaxHistoryquoteData<Security>> getMaxHistoryquoteWithConnector(short maxHistoryRetry);

  /**
   * Finds active, GTNet-opted-in securities currently in the GTNet fallback band — connector retry counter at or above
   * its configured cap (gt.history.retry) but below the absolute exhaustion cap (gt.history.retry +
   * gt.gtnet.quote.retry). Returns the security and its most recent historyquote date (null if none yet), so the GTNet
   * service knows where to start the requested range.
   *
   * Named query: Security.findRetryExhaustedGTNetEnabled
   *
   * @param connectorCap the connector retry cap (gt.history.retry); inclusive lower bound
   * @param absoluteCap  the absolute exhaustion cap (gt.history.retry + gt.gtnet.quote.retry); exclusive upper bound
   * @return projections pairing each eligible Security with its latest historyquote date (or null if empty history)
   */
  @Query(nativeQuery = false)
  List<SecurityCurrencyMaxHistoryquoteData<Security>> findRetryExhaustedGTNetEnabled(short connectorCap,
      short absoluteCap);

  /**
   * Retrieves the latest history-quote date for each formula-derived security (where idLinkSecuritycurrency is not
   * null) that still has retry attempts remaining.
   *
   * @param maxHistoryRetry maximum retryHistoryLoad value allowed
   * @return list of projections pairing each derived security with its most recent quote date
   */
  @Query(value = """
      SELECT s as securityCurrency, MAX(h.date) AS date FROM Security s JOIN s.historyquoteList h
      WHERE s.retryHistoryLoad < ?1 AND s.idLinkSecuritycurrency IS NOT NULL GROUP BY h.idSecuritycurrency
      HAVING s.activeToDate > MAX(h.date) ORDER BY s.idSecuritycurrency""")
  List<SecurityCurrencyMaxHistoryquoteData<Security>> getMaxHistoryquoteWithCalculation(short maxHistoryRetry);

  /**
   * Checks whether any transactions exist for the specified security.
   * <p>
   * Executes a native SQL EXISTS query to determine if at least one transaction references the given security ID.
   *
   * @param idSecuritycurrency the ID of the security to check
   * @return true if one or more transactions exist for the security; false otherwise
   */
  @Query(value = "SELECT IF(EXISTS(SELECT * FROM transaction t WHERE t.id_securitycurrency=?1) = 1, 'true', 'false' ); ", nativeQuery = true)
  boolean hasSecurityTransaction(Integer idSecuritycurency);

  /**
   * Finds the latest history quote date for each active Security in the given exchanges that has a configured history
   * connector and whose retryHistoryLoad is below the threshold.
   * <p>
   * Uses JPQL to select Security entities with retryHistoryLoad < maxHistoryRetry, idConnectorHistory not null, and
   * stockexchange ID in idsStockexchange, grouping by security.
   *
   * @param maxHistoryRetry  maximum allowed retryHistoryLoad before exclusion
   * @param idsStockexchange list of stock exchange IDs to include
   * @return a list of projections containing each Security and its most recent quote date
   */
  @Query(nativeQuery = false)
  List<SecurityCurrencyMaxHistoryquoteData<Security>> getMaxHistoryquoteWithConnectorForExchange(short maxHistoryRetry,
      List<Integer> idsStockexchange);

  /**
   * A new payment of interest or dividend is expected: - Last payment with this client plus the addition of days
   * determined based on the frequency of payments. Instruments with entries in the Dividend entity that have a payment
   * date are ignored.<br>
   * This check anchors on the most recent income transaction, so it can only detect a missing second-or-later payment.
   * The overdue very first coupon of a freshly bought bond is handled by
   * {@link #getPossibleMissingFirstInterestByFrequency()}.
   *
   * Named query: Security.getPossibleMissingDivInterestByFrequency
   *
   * @return a list of CheckSecurityTransIntegrity projections, one per held position with an overdue subsequent payment
   */
  @Query(nativeQuery = true)
  List<CheckSecurityTransIntegrity> getPossibleMissingDivInterestByFrequency();

  /**
   * Reads the stored values of one user-defined security field for the advanced search. Only securities whose asset
   * class and instrument type are within the current scope of the field are returned, so a value that remains from an
   * earlier scope of the field is not found. The text is the result of {@code JSON_VALUE}: a string, number or boolean
   * as stored. Rows without a value for the field are not returned. The visibility of private securities is not decided
   * here.
   *
   * Named query: Security.findUdfValuesOfField Parameters in SQL: - ?1 - the owner of the stored values: the user for
   * an own field, 0 for a system-wide field - ?2 - the id of the field (udf_metadata)
   *
   * @param idUser        the owner of the stored values
   * @param idUDFMetadata the id of the field
   * @return rows of security id (Number) and stored text (String), in no particular order
   */
  @Query(nativeQuery = true)
  List<Object[]> findUdfValuesOfField(int idUser, int idUDFMetadata);

  /**
   * Detects the overdue very first interest payment (coupon) of a held bond.
   * <p>
   * Complements {@link #getPossibleMissingDivInterestByFrequency()}: that query anchors on an existing income
   * transaction and therefore cannot flag a bond that has never paid a coupon yet. This query instead anchors on the
   * earliest buy (ACCUMULATE, transaction type 4) trade date and expects the first payment after one distribution
   * interval ({@code 360 / dist_frequency} days plus a 10-day tolerance).
   * <p>
   * Restricted to bonds (assetclass category type FIXED_INCOME = 1 or CONVERTIBLE_BOND = 6) that are currently held,
   * have a regular distribution frequency ({@code 0 < dist_frequency < 99}), have no income transaction (type 6) yet
   * for that holding, and have no Dividend entity with a payment date (those are covered by
   * {@link #getPossibleMissingDividentsByDividendTable(int, int)}). The reported mark date is the bond's first trade
   * date, which keeps the mail_entity notification de-duplication distinct from the subsequent-payment check.
   *
   * Named query: Security.getPossibleMissingFirstInterestByFrequency
   *
   * @return a list of CheckSecurityTransIntegrity projections, one per held bond with an overdue first coupon
   */
  @Query(nativeQuery = true)
  List<CheckSecurityTransIntegrity> getPossibleMissingFirstInterestByFrequency();

  /**
   * If an instrument was held during the period of a dividend payment, the dividend entity is used to determine whether
   * there is a corresponding dividend transaction. The payment date of the dividend is used.
   *
   *
   * @param daysLookBack            Number of days in the past that are checked from the current date.
   * @param acceptDaysAroundPayDate There may be certain differences between the transaction date and the official
   *                                dividend payment date. This indicates the number of days for this tolerance.
   */
  @Query(nativeQuery = true)
  List<CheckSecurityTransIntegrity> getPossibleMissingDividentsByDividendTable(int daysLookBack,
      int acceptDaysAroundPayDate);

  /**
   * Retrieves securities that are still held by tenants but have become inactive (active_to_date before today) and have
   * not yet triggered a notification.
   *
   * @return a list of CheckSecurityTransIntegrity projection
   */
  @Query(nativeQuery = true)
  List<CheckSecurityTransIntegrity> getHoldingsOfInactiveSecurties();

  /**
   * Lists securities eligible for assignment to an algorithmic asset‐class that are not yet part of the specified
   * algo_assetclass_security and match the tenant’s private flag.
   *
   * @param idTenantPrivate          tenant-private ID filter (nullable)
   * @param idAlgoAssetclassSecurity the algorithmic asset‐class ID
   * @return a list of Securities available for the given algo_assetclass
   */
  @Query(nativeQuery = true)
  List<Security> getUnusedSecurityForAlgo(Integer idTenantPrivate, Integer idAlgoAssetclassSecurity);

  /**
   * Lists securities from a watchlist that are not yet assigned under a custom category AlgoAssetclass. Used when the
   * parent AlgoAssetclass is a custom category (name IS NOT NULL), allowing any watchlist security regardless of asset
   * class.
   *
   * Named query: Security.getUnusedSecurityForAlgoCustom
   *
   * @param idWatchlist              the watchlist ID from the parent AlgoTop
   * @param idTenantPrivate          tenant-private ID filter (nullable)
   * @param idAlgoAssetclassSecurity the custom category AlgoAssetclass ID
   * @return a list of Securities from the watchlist not yet assigned to this custom category
   */
  @Query(nativeQuery = true)
  List<Security> getUnusedSecurityForAlgoCustom(Integer idWatchlist, Integer idTenantPrivate,
      Integer idAlgoAssetclassSecurity);

  /**
   * Streams flat projections of historyquote quality metrics grouped by connector. Each projection includes connector
   * ID, stockexchange name and ID, category type, special investment instrument, counts of securities, active
   * securities, and aggregated create_type counts, plus average qualityPercentage.
   *
   * @return a stream of IHistoryquoteQualityFlat projections for connector-level quality
   */
  @Query(nativeQuery = true)
  Stream<IHistoryquoteQualityFlat> getHistoryquoteQualityConnectorFlat();

  /**
   * Streams flat projections of historyquote quality metrics grouped by stockexchange. Each projection includes
   * stockexchange ID and name, connector ID, category type, special investment instrument, counts of securities, active
   * securities, aggregated create_type counts, plus average qualityPercentage.
   *
   * @return a stream of IHistoryquoteQualityFlat projections for exchange-level quality
   */
  @Query(nativeQuery = true)
  Stream<IHistoryquoteQualityFlat> getHistoryquoteQualityStockexchangeFlat();

  /**
   * Streams security‐currency tooltip data for pending task_data_change entries. Each projection contains the
   * securitycurrency ID and a display tooltip (name, ticker, ISIN or from/to pair).
   *
   * @return a stream of IdSecurityCurrencyPairInfo projections for task notifications
   */
  @Query(nativeQuery = true)
  Stream<IdSecurityCurrencyPairInfo> getAllTaskDataChangeSecurityCurrencyPairInfoWithId();

  /**
   * Retrieves detailed historyquote quality entries for securities matching the given connector, exchange, assetclass
   * category, and special investment instrument.
   *
   * @param idConnectorHistory          connector identifier
   * @param idStockexchange             stock exchange ID
   * @param categoryType                asset class category type
   * @param specialInvestmentInstrument special investment instrument code
   * @return a list of IHistoryquoteQualityWithSecurityProp projections with security properties
   */
  @Query(nativeQuery = true)
  List<IHistoryquoteQualityWithSecurityProp> getHistoryquoteQualityByIds(String idConnectorHistory,
      Integer idStockexchange, Byte categoryType, Byte specialInvestmentInstrument);

  /**
   * Retrieves load formulas and link IDs for derived securities based on a parent security link.
   *
   * @param idLinkSecuritycurrency the parent securitycurrency ID
   * @return a list of IFormulaSecurityLoad projections with split/formula data
   */
  @Query(nativeQuery = true)
  List<IFormulaSecurityLoad> getBySecurityDerivedLinkByIdSecurityLink(Integer idLinkSecuritycurrency);

  /**
   * Retrieves year-end close price and annual dividend sum per year for the given security.
   *
   * @param idSecurity the securitycurrency ID
   * @return a list of SecurityYearClose projections with date (year-end), securityClose, and yearDiv
   */
  @Query(nativeQuery = true)
  List<SecurityYearClose> getSecurityYearCloseDivSum(Integer idSecurity);

  /**
   * Retrieves year-end close price, annual dividend sum, and corresponding currency-pair close for the given security
   * and currency pair.
   *
   * @param idSecurity     the securitycurrency ID for dividends
   * @param idCurrencypair the currency-pair ID for currencyClose
   * @return a list of SecurityYearClose projections with date, securityClose, yearDiv, and currencyClose
   */
  @Query(nativeQuery = true)
  List<SecurityYearClose> getSecurityYearDivSumCurrencyClose(Integer idSecurity, Integer idCurrencypair);

  /**
   * Retrieves the month-end close price and the dividend sum per calendar month for the given security. One row is
   * returned per month that has at least one quote, holding the close of the last available trading day of that month
   * and the sum of dividends whose ex-date falls in the same month. Used by the seasonality heat map, which aggregates
   * these rows into monthly, quarterly and annual returns.
   *
   * Named query: Security.getSecurityMonthCloseDivSum
   *
   * @param idSecurity the securitycurrency ID
   * @return a list of SecurityPeriodClose projections (date = month-end, securityClose, periodDiv), ordered by date
   *         descending
   */
  @Query(nativeQuery = true)
  List<SecurityPeriodClose> getSecurityMonthCloseDivSum(Integer idSecurity);

  /**
   * Like {@link #getSecurityMonthCloseDivSum(Integer)} but additionally returns, for every month-end date, the close of
   * the supplied currency pair on the same date so the seasonality report can convert the returns into the tenant main
   * currency. Months for which the currency pair has no quote on the exact month-end date are omitted.
   *
   * Named query: Security.getSecurityMonthDivSumCurrencyClose
   *
   * @param idSecurity     the securitycurrency ID for closes and dividends
   * @param idCurrencypair the currency-pair ID supplying currencyClose
   * @return a list of SecurityPeriodClose projections (date, securityClose, periodDiv, currencyClose), ordered by date
   *         descending
   */
  @Query(nativeQuery = true)
  List<SecurityPeriodClose> getSecurityMonthDivSumCurrencyClose(Integer idSecurity, Integer idCurrencypair);

  /**
   * Counts all working and non-functioning historical price data connectors, grouped by connector. Security and
   * currency pair connectors are taken into account. Only securities after a certain date are taken into account when
   * counting non-functioning ones.
   *
   * @param dateBackAfter    Securities are taken into account for the count of non-functioning ones if their most
   *                         recent historical price data is younger than this date.
   * @param retry            Instruments are included in the count of non-functioning instruments if the repetition
   *                         counter is equal to or greater than this value.
   * @param percentageFailed The result set contains the connector if this percentage value of non-functioning
   *                         connectors exceeds this value.
   * @return a list of MonitorFailedConnector
   */
  @Query(nativeQuery = true)
  List<MonitorFailedConnector> getFailedHistoryConnector(LocalDate dateBackAfter, int retry, int percentageFailed);

  /**
   * Returns the securities in the personal-data export scope of a tenant that are still active and have a historical
   * price-data connector configured. These are the candidates that may have a broken (retry-exhausted or unregistered)
   * EOD connector; the runtime connector-registry check that decides "broken" cannot be expressed in SQL and is applied
   * by the caller.
   *
   * The export scope mirrors the securities exported for a tenant: privately owned securities, securities referenced by
   * the tenant's transactions, securities on the tenant's watchlists, the underlying securities of derived instruments
   * in those scopes, and securities used in the tenant's correlation sets.
   *
   * Named query: Security.findHistoryConnectorExportCandidates
   *
   * @param idTenant   the tenant whose export scope is examined (bound to ?1)
   * @param activeDate securities with {@code active_to_date >= activeDate} are considered active (bound to ?2; pass
   *                   today's date)
   * @return active export-scope securities with a non-null history connector
   */
  @Query(nativeQuery = true)
  List<HistoryConnectorExportCandidate> findHistoryConnectorExportCandidates(Integer idTenant, LocalDate activeDate);

  /**
   * Counts all working and non-functioning intraday connectors. Both securities and currency pairs are taken into
   * account.
   *
   * @param dateBackOrRetry  In addition to checking the repeat counter overrun, the date of the most recent update can
   *                         also be checked. The date given here must be older than that of the instrument, otherwise
   *                         it will be evaluated as non-functioning.
   * @param retry            Instruments are included in the count of non-functioning instruments if the repetition
   *                         counter is equal to or greater than this value.
   * @param percentageFailed The result set contains the connector if this percentage value of non-functioning
   *                         connectors exceeds this value.
   */
  @Query(nativeQuery = true)
  List<MonitorFailedConnector> getFailedIntradayConnector(LocalDate dateBackOrRetry, int retry, int percentageFailed);

  /**
   * Resets retry_history_load counter to zero for securities active on the given date, optionally filtered by
   * connector. Only affects securities where a history connector is configured and retry counter is greater than zero.
   *
   * Named query: Security.resetRetryHistoryByConnector
   *
   * @param activeOnDate the date used to filter active securities (active_to_date >= this date)
   * @param connectorId  the full connector ID (e.g., "gt.datafeed.yahoo") to filter, or null to reset all connectors
   */
  @Transactional
  @Modifying
  @Query(nativeQuery = true)
  void resetRetryHistoryByConnector(LocalDate activeOnDate, String connectorId);

  /**
   * Resets retry_intra_load counter to zero for securities active on the given date, optionally filtered by connector.
   * Only affects securities where an intraday connector is configured and retry counter is greater than zero.
   *
   * Named query: Security.resetRetryIntraByConnector
   *
   * @param activeOnDate the date used to filter active securities (active_to_date >= this date)
   * @param connectorId  the full connector ID (e.g., "gt.datafeed.yahoo") to filter, or null to reset all connectors
   */
  @Transactional
  @Modifying
  @Query(nativeQuery = true)
  void resetRetryIntraByConnector(LocalDate activeOnDate, String connectorId);

  /**
   * Finds public, active securities loaded through a connector without a failure since the last success: first those
   * that use it for the history and the last price, then for the history only, then for the last price only.
   *
   * @param idConnector the full connector ID (e.g., "gt.datafeed.myconnector")
   * @param today       the day the security must be active
   * @param limit       the number of securities
   */
  @Query("""
      SELECT s FROM Security s WHERE s.idTenantPrivate IS NULL AND s.idLinkSecuritycurrency IS NULL AND s.isin IS NOT NULL
        AND s.activeFromDate <= ?2 AND s.activeToDate >= ?2
        AND (s.idConnectorHistory = ?1 AND s.retryHistoryLoad = 0 OR s.idConnectorIntra = ?1 AND s.retryIntraLoad = 0)
      ORDER BY CASE WHEN s.idConnectorHistory = ?1 AND s.retryHistoryLoad = 0 AND s.idConnectorIntra = ?1 AND s.retryIntraLoad = 0 THEN 0
        WHEN s.idConnectorHistory = ?1 AND s.retryHistoryLoad = 0 THEN 1 ELSE 2 END, s.idSecuritycurrency""")
  List<Security> findExampleOfConnector(String idConnector, LocalDate today, Limit limit);

  /**
   * Counts securities where any of the four connector fields matches the given connector ID.
   *
   * @param connectorId the full connector ID (e.g., "gt.datafeed.myconnector")
   * @return the number of securities referencing this connector
   */
  @Query("SELECT COUNT(s) FROM Security s WHERE s.idConnectorHistory = ?1 OR s.idConnectorIntra = ?1 OR s.idConnectorDividend = ?1 OR s.idConnectorSplit = ?1")
  long countByAnyConnectorId(String connectorId);

  @Override
  void calcGainLossBasedOnDateOrNewestPrice(List<SecurityPositionSummary> securitycurrencyPositionSummary,
      LocalDate untilDate);

  public static class SplitAdjustedHistoryquotesResult {
    public SplitAdjustedHistoryquotes sah;
    public Integer addDaysForNextAttempt;

    public SplitAdjustedHistoryquotesResult(SplitAdjustedHistoryquotes sah, Integer addDaysForNextAttempt) {
      this.sah = sah;
      this.addDaysForNextAttempt = addDaysForNextAttempt;
    }

  }

  public enum SplitAdjustedHistoryquotes {
    // It cannot be determined whether the historical data have been adjusted.
    NOT_DETCTABLE,
    // Probably, the historical data of the last split is correctly mapped in the
    // persistence.
    ADJUSTED_WITH_CONNECTOR,
    // The connector provides adjusted data in the persistence they were not
    // adjusted. All historical data must be reloaded.
    ADJUSTED_NOT_LOADED
  }

  //@formatter:off
  /**
   * Projection interface representing security transaction integrity alerts for notification purposes.
   * <p>
   * Instances are returned by queries that identify:
   * <ul>
   *   <li>Securities with missing dividend or interest transactions beyond expected frequency,</li>
   *   <li>Dividend records without corresponding transaction entries within a tolerance window,</li>
   *   <li>Active holdings of securities that have become inactive.</li>
   * </ul>
   * Each projection includes the user to notify, locale preferences, security details, and the date on which
   * the alert should be marked.
   */
  //@formatter:on
  public static interface CheckSecurityTransIntegrity {

    /**
     * The user ID to whom the integrity alert applies.
     *
     * @return the identifier of the user
     */
    int getIdUser();

    /**
     * The user’s locale string, used for formatting messages or dates.
     *
     * @return the locale code (e.g., "en_US")
     */
    String getLocaleStr();

    /**
     * The currency code of the security in question.
     *
     * @return the ISO currency code (e.g., "USD")
     */
    String getCurrency();

    /**
     * The identifier of the securitycurrency entity being checked.
     *
     * @return the securitycurrency ID
     */
    int getIdSecuritycurrency();

    /**
     * The human-readable name of the security.
     *
     * @return the security name
     */
    String getName();

    /**
     * The date on which the integrity alert should be marked or triggered.
     *
     * @return the notification date
     */
    LocalDate getMarkDate();
  }

  /**
   * Projection interface for monitoring the performance of historical data connectors.
   * <p>
   * Instances represent aggregated statistics per connector, including total requests, failures, and computed failure
   * percentage.
   */
  public static interface MonitorFailedConnector {

    /**
     * The identifier (name or key) of the data connector.
     *
     * @return the connector name
     */
    String getConnector();

    /**
     * The total number of connector attempts (currency-pair + security) considered.
     *
     * @return the total attempt count
     */
    int getTotal();

    /**
     * The number of attempts that failed (retry threshold exceeded).
     *
     * @return the count of failed attempts
     */
    int getFailed();

    /**
     * The percentage of failed attempts, rounded to the nearest whole number.
     *
     * @return the failure rate as a percentage (0–100)
     */
    int getPercentageFailed();
  }

  /**
   * Projection for an active security in a tenant's export scope that has a historical price-data connector configured.
   * Returned by {@link #findHistoryConnectorExportCandidates(Integer, LocalDate)} and used to decide, and report,
   * whether the connector is broken (retry-exhausted or no longer registered).
   */
  public static interface HistoryConnectorExportCandidate {

    /**
     * @return the securitycurrency ID of the security
     */
    Integer getIdSecuritycurrency();

    /**
     * @return the human-readable security name
     */
    String getName();

    /**
     * @return the ISIN, or null when the security has none
     */
    String getIsin();

    /**
     * @return the configured historical price-data connector ID (e.g. "gt.datafeed.yahoo"); never null for candidates
     */
    String getIdConnectorHistory();

    /**
     * @return the current retry counter for failed history loads; compared against the configured maximum to detect a
     *         retry-exhausted connector
     */
    Short getRetryHistoryLoad();

    /**
     * @return the date until which the security is active
     */
    LocalDate getActiveToDate();
  }

  @Query(nativeQuery = true)
  List<Object[]> findSharedUdfValuesOfField(Integer idUDFMetadata);
}
