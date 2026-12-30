package grafioschtrader.repository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import grafiosch.common.UpdateQuery;
import grafiosch.rest.UpdateCreateJpaRepository;
import grafioschtrader.dto.HistoryquoteDateClose;
import grafioschtrader.dto.HistoryquoteDateOHLC;
import grafioschtrader.dto.IDateAndClose;
import grafioschtrader.dto.IHistoryquoteQuality;
import grafioschtrader.dto.IMinMaxDateHistoryquote;
import grafioschtrader.dto.ISecuritycurrencyIdDateClose;
import grafioschtrader.dto.ISecuritycurrencyIdDateCloseCreateType;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityDerivedLink;
import jakarta.transaction.Transactional;

public interface HistoryquoteJpaRepository extends JpaRepository<Historyquote, Integer>,
    HistoryquoteJpaRepositoryCustom, UpdateCreateJpaRepository<Historyquote> {

  void deleteByIdSecuritycurrency(Integer idSecuritycurrency);

  void deleteByIdSecuritycurrencyAndDate(Integer idSecuritycurrency, LocalDate date);

  /**
   * Deletes all history quotes of one instrument that carry the given create type and fall into the given period. Both
   * boundary dates belong to the period. Used by the bulk deletion of linear filled and manually imported prices, which
   * is restricted to a period so that only a part of a linear filling has to be withdrawn.
   *
   * @param idSecuritycurrency the security or currency pair whose quotes are deleted
   * @param createType         the create type of the deleted quotes
   * @param dateFrom           first date of the deleted period, inclusive
   * @param dateTo             last date of the deleted period, inclusive
   * @return number of deleted history quotes
   */
  int deleteByIdSecuritycurrencyAndCreateTypeAndDateBetween(Integer idSecuritycurrency, byte createType,
      LocalDate dateFrom, LocalDate dateTo);

  @Transactional
  int deleteByIdSecuritycurrencyAndDateGreaterThanEqual(Integer idSecuritycurrency, LocalDate date);

  Optional<Historyquote> findByIdSecuritycurrencyAndDate(Integer idSecuritycurrency, LocalDate date);

  Optional<Historyquote> findFirstByIdSecuritycurrencyAndDateLessThanEqualOrderByDateDesc(Integer idSecuritycurrency,
      LocalDate date);

  /**
   * The oldest quote of an instrument in a period with a close above the given value. The capture of a replay reads the
   * first valid close of a successor with it, for which the close is compared with 0.
   *
   * @param idSecuritycurrency the security or currency pair
   * @param fromDate           first day of the period, inclusive
   * @param toDate             last day of the period, inclusive
   * @param close              the close must be above this value
   * @return the quote, empty when the period has none
   */
  Optional<Historyquote> findFirstByIdSecuritycurrencyAndDateBetweenAndCloseGreaterThanOrderByDateAsc(
      Integer idSecuritycurrency, LocalDate fromDate, LocalDate toDate, double close);

  /**
   * Whether an instrument has a quote after a date. An ISIN change uses it to tell a price history that ended before
   * the action date from one with a gap on that day.
   *
   * @param idSecuritycurrency the security or currency pair
   * @param date               the date, exclusive
   * @return true when at least one quote is dated after the date
   */
  boolean existsByIdSecuritycurrencyAndDateGreaterThan(Integer idSecuritycurrency, LocalDate date);

  /**
   * The latest quote of one instrument on or before a date among the given creation types. The benchmark comparison
   * uses it as the seed value of a period, restricted to reliable quotes so that a filled row never serves as one.
   *
   * @param idSecuritycurrency the security or currency pair
   * @param createTypes        byte values of the accepted {@code HistoryquoteCreateType}s
   * @param date               last date considered, inclusive
   * @return the quote, empty when the instrument has none of these types up to the date
   */
  Optional<Historyquote> findFirstByIdSecuritycurrencyAndCreateTypeInAndDateLessThanEqualOrderByDateDesc(
      Integer idSecuritycurrency, Collection<Byte> createTypes, LocalDate date);

  List<Historyquote> findByIdSecuritycurrencyOrderByDateAsc(Integer idSecuritycurrency);

  /**
   * The most recent closing prices of one instrument, newest first, at most {@code limit} of them.
   *
   * <p>
   * Indicator warm-up is counted in observations, not in days. Subtracting calendar days instead - which is what the
   * alarm evaluation used to do - loses roughly three of every seven to weekends before public holidays are even
   * considered, so a 200 period moving average asked for over 210 calendar days silently has about 145 observations and
   * is never computed. The caller reverses the list when it needs chronological order.
   * </p>
   *
   * @param idSecuritycurrency the instrument
   * @param limit              how many observations to load at most
   * @return the newest quotes first, fewer than {@code limit} when the instrument has no more
   */
  /** Alert series: newest non-weekend rows through the evaluation day, bounded by the supplied Limit. */
  List<Historyquote> findByIdSecuritycurrencyAndCreateTypeNotAndDateLessThanEqualOrderByDateDesc(
      Integer idSecuritycurrency, byte createType, LocalDate date, Limit limit);

  /**
   * Historyquote.findDateCloseHighLowByIdsAndDateRange: ids (?1), inclusive from/to (?2/?3), chronological rows of id,
   * date, close, high and low; convert each with {@link IndicatorQuote#of(Object[])}.
   */
  @Query(nativeQuery = true)
  List<Object[]> findDateCloseHighLowByIdsAndDateRange(List<Integer> ids, LocalDate from, LocalDate to);

  /**
   * Historyquote.findNewestDateCloseHighLowByIds: ids (?1), inclusive cutoff (?2), newest 1200 non-weekend rows each,
   * oldest first, as rows of id, date, close, high and low; convert each with {@link IndicatorQuote#of(Object[])}.
   */
  @Query(nativeQuery = true)
  List<Object[]> findNewestDateCloseHighLowByIds(List<Integer> ids, LocalDate to);

  /**
   * Daily price of the watchlist indicator series. The indicator functions read every price many times; an interface
   * projection would make each of these reads a proxied, reflective call, which made a watchlist of 115 securities with
   * the default columns take about 13 seconds. The native rows are therefore copied into this record once.
   */
  record IndicatorQuote(Integer idSecuritycurrency, LocalDate date, double close, Double high, Double low)
      implements grafioschtrader.dto.IDateCloseHighLow {

    /** Converts a row of id, date, close, high and low of the two indicator queries. */
    public static IndicatorQuote of(Object[] row) {
      LocalDate date = row[1] instanceof java.sql.Date sqlDate ? sqlDate.toLocalDate() : (LocalDate) row[1];
      return new IndicatorQuote(((Number) row[0]).intValue(), date, ((Number) row[2]).doubleValue(), number(row[3]),
          number(row[4]));
    }

    private static Double number(Object value) {
      return value == null ? null : ((Number) value).doubleValue();
    }

    @Override
    public Integer getIdSecuritycurrency() {
      return idSecuritycurrency;
    }

    @Override
    public LocalDate getDate() {
      return date;
    }

    @Override
    public double getClose() {
      return close;
    }

    @Override
    public Double getHigh() {
      return high;
    }

    @Override
    public Double getLow() {
      return low;
    }
  }

  List<Historyquote> findByIdSecuritycurrencyOrderByDateDesc(Integer idSecuritycurrency, Limit limit);

  List<SecurityCurrencyIdAndDate> findByIdSecuritycurrency(Integer idSecuritycurrency);

  /**
   * Checks whether at least one historical price exists for the given instrument. Used where only the presence of price
   * data matters and neither the rows nor their number are needed, such as the guard which keeps an instrument with
   * recorded prices on a stock exchange of its own kind.
   *
   * @param idSecuritycurrency the security or currency pair to check
   * @return true when the instrument has at least one history quote
   */
  boolean existsByIdSecuritycurrency(Integer idSecuritycurrency);

  List<Historyquote> findByIdSecuritycurrencyAndDateBetweenOrderByDate(Integer idSecuritycurrency, LocalDate fromDate,
      LocalDate toDate);

  /**
   * Batch query for historical quotes across multiple securities/currency pairs. Returns all quotes for the given IDs
   * where the date is greater than or equal to the fromDate. Results are ordered by idSecuritycurrency and date for
   * efficient grouping.
   *
   * @param idSecuritycurrencies list of security/currency pair IDs to query
   * @param fromDate             the minimum date (inclusive) for quotes
   * @return list of historyquotes ordered by idSecuritycurrency and date ascending
   */
  @Query("SELECT h FROM Historyquote h WHERE h.idSecuritycurrency IN :ids AND h.date >= :fromDate ORDER BY h.idSecuritycurrency, h.date")
  List<Historyquote> findByIdSecuritycurrencyInAndDateGreaterThanEqual(@Param("ids") List<Integer> idSecuritycurrencies,
      @Param("fromDate") LocalDate fromDate);

  /**
   * Retrieves a set of dates for which historical quotes already exist for a given security or currency pair within a
   * specified date range (exclusive on both ends).
   * <p>
   * This method is primarily used to prevent duplicate inserts when filling gaps in historical data. By querying only
   * the dates (rather than full Historyquote entities), it provides an efficient way to check which dates already have
   * data before attempting to insert new records.
   * </p>
   *
   * @param idSecuritycurrency The unique identifier of the security or currency pair.
   * @param fromDate           The start date of the range (exclusive - dates after this are included).
   * @param toDate             The end date of the range (exclusive - dates before this are included).
   * @return A set of dates that already have historical quotes within the specified range. Returns an empty set if no
   *         quotes exist in the range.
   */
  @Query("SELECT h.date FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.date > ?2 AND h.date < ?3")
  Set<LocalDate> findDatesByIdSecuritycurrencyAndDateBetweenExclusive(Integer idSecuritycurrency, LocalDate fromDate,
      LocalDate toDate);

  List<Historyquote> findByIdSecuritycurrencyAndDateGreaterThanOrderByDateAsc(Integer idSecuritycurrency,
      LocalDate date, Pageable pageable);

  void removeByIdSecuritycurrencyAndCreateType(Integer idSecuritycurrency, byte createType);

  List<IDateAndClose> getByIdSecuritycurrencyAndCreateTypeNotOrderByDate(Integer idSecuritycurrency, byte createType);

  List<Historyquote> getByIdSecuritycurrencyOrderByDate(Integer idSecuritycurrency);

  /**
   * For user interface, do not show history quotes which fills day holes.
   */
  @Query(value = "SELECT h FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.createType <> 1 ORDER BY h.date ASC", nativeQuery = false)
  List<Historyquote> findByIdSecuritycurrencyAndCreateTypeFalseOrderByDateAsc(Integer idSecuritycurrency);

  @Query(value = "SELECT h FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND DAYOFWEEK(h.date) IN (1, 6, 7) ORDER BY h.date DESC", nativeQuery = false)
  List<Historyquote> findByIdFridayAndWeekend(Integer idSecuritycurrency);

  @Query(value = "SELECT h FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.createType <> 1 ORDER BY h.date DESC", nativeQuery = false)
  List<Historyquote> findByIdSecuritycurrencyAndCreateTypeFalseOrderByDateDesc(Integer idSecuritycurrency);

  @Query(value = "SELECT h FROM Historyquote h WHERE h.idSecuritycurrency = ?1 AND h.date = ?2 AND h.createType = 1", nativeQuery = false)
  Historyquote findByIdSecuritycurrencyAndDateAndCreateTypeFilled(Integer idSecuritycurrency, LocalDate date);

  @UpdateQuery(value = "DELETE FROM historyquote WHERE id_securitycurrency = ?1", nativeQuery = true)
  void removeAllSecurityHistoryquote(Integer idSecuritycurrency);

  @Query(value = "SELECT MAX(date) FROM Historyquote h WHERE h.idSecuritycurrency = ?1")
  LocalDate getMaxDateByIdSecurity(Integer idSecuritycurrency);

  /**
   * Finds historical quotes for a specific security or currency pair, returning them as a list of date and close price
   * pairs, ordered by date.
   * <p>
   * This method queries Historyquote entities associated with the provided idSecuritycurrency. It specifically excludes
   * quotes that were generated to fill dates which are not official trading days (e.g., weekend quotes for currencies,
   * identified by createType = 1, corresponding to HistoryquoteCreateType.FILLED_NON_TRADE_DAY).
   * </p>
   * <p>
   * The results are projected into HistoryquoteDateClose objects, each containing the date and the closing price. The
   * list is sorted chronologically by the quote date in ascending order. This method is useful for retrieving a clean
   * series of quotes that occurred on actual or assumed trading days, omitting placeholder quotes for non-trading days.
   * </p>
   *
   * @param idSecuritycurrency The unique identifier of the security or currency pair.
   * @return A list of HistoryquoteDateClose objects, each containing a date and the corresponding closing price,
   *         ordered by date. Returns an empty list if no matching quotes are found for the given ID and criteria.
   */
  @Query(nativeQuery = false)
  List<HistoryquoteDateClose> findDateCloseByIdSecuritycurrencyAndCreateTypeFalseOrderByDateAsc(
      Integer idSecuritycurrency);

  /**
   * Checks whether valid OHLC (Open-High-Low-Close) data is available for a given security or currency pair. The check
   * examines both the oldest and youngest historyquote records (excluding filled non-trade day entries) to verify that
   * open, high, and low values are non-null and non-zero.
   * <p>
   * This method is used to determine whether candlestick or OHLC charts can be displayed for the instrument. OHLC data
   * is considered available only if both boundary records contain valid price data.
   * </p>
   *
   * Named query: Historyquote.isOhlcAvailable
   *
   * @param idSecuritycurrency The unique identifier of the security or currency pair to check.
   * @return Integer 1 if OHLC data is available (both oldest and youngest records have valid open/high/low values), 0
   *         otherwise. MariaDB/MySQL returns 1/0 for boolean expressions.
   */
  @Query(nativeQuery = true)
  Integer isOhlcAvailable(Integer idSecuritycurrency);

  /**
   * Retrieves historical OHLC (Open-High-Low-Close) quote data for a specific security or currency pair, ordered by
   * date. Excludes quotes that were generated to fill non-trading day gaps (createType = 1).
   * <p>
   * The results are projected into HistoryquoteDateOHLC objects containing date, open, high, low, and close price
   * values. This data is used for rendering candlestick and OHLC charts in the frontend.
   * </p>
   *
   * Named query: Historyquote.findOhlcByIdSecuritycurrencyOrderByDateAsc
   *
   * @param idSecuritycurrency The unique identifier of the security or currency pair.
   * @return A list of HistoryquoteDateOHLC objects sorted chronologically. Returns an empty list if no OHLC data exists
   *         for the given ID.
   */
  @Query(nativeQuery = false)
  List<HistoryquoteDateOHLC> findOhlcByIdSecuritycurrencyOrderByDateAsc(Integer idSecuritycurrency);

  /**
   * Calculates and retrieves a data quality report for the End-of-Day (EOD) historical quotes of a specific security.
   * <p>
   * This report, returned as an IHistoryquoteQuality object, offers various metrics to evaluate the completeness and
   * integrity of the historical price data for the specified security. The metrics are determined by comparing actual
   * quotes against expected trading days. Expected trading days are derived from the security's active period (between
   * its active_from_date and active_to_date or yesterday, whichever is earlier) and considering the trading calendar of
   * its associated stock exchange (excluding non-trading days like weekends and specific holidays for that exchange).
   * </p>
   * <p>
   * Key metrics in the IHistoryquoteQuality object include the date range of available quotes, counts of missing data
   * points (at the start, end, and overall total), the total number of expected quotes, a data quality percentage,
   * details on any quotes recorded on non-trading days (e.g., Saturdays, Sundays), and a summary of quotes categorized
   * by their creation method (e.g., connector-created, manually imported, linearly filled). For a comprehensive
   * definition of all returned fields, please refer to the schema documentation of the IHistoryquoteQuality interface.
   * </p>
   *
   * @param idSecuritycurrency The unique identifier of the security for which the quality report is to be generated.
   * @return An IHistoryquoteQuality object detailing the historical data quality metrics for the specified security.
   *         May return null or an object with default values if the security is not found or if relevant data for
   *         calculation is absent.
   */
  @Query(nativeQuery = true)
  IHistoryquoteQuality getMissingsDaysCountByIdSecurity(Integer idSecuritycurrency);

  /**
   * Reads the date range and the OHL percentage of many securities at once, without the comparison with the trading
   * calendar that makes {@link #getMissingsDaysCountByIdSecurity} expensive. The range covers the quotes within the
   * active period of the security up to yesterday, also those on a day without trading. The OHL percentage counts all
   * quotes.
   *
   * Named query: Historyquote.getHistoryRangeQuality
   *
   * @param idSecuritycurrencies the ids of the securities, must not be empty
   * @return one row per security that has quotes, in no particular order
   */
  @Query(nativeQuery = true)
  List<HistoryRangeQuality> getHistoryRangeQuality(Collection<Integer> idSecuritycurrencies);

  /**
   * Retrieves a data quality report for the historical quotes of a specific security or currency pair.
   * <p>
   * This report, encapsulated in an IHistoryquoteQuality object, provides various metrics to assess the completeness
   * and integrity of the historical price data. Metrics include details on the date range of available quotes, counts
   * of missing data points against expected trading days, a quality percentage, information on quotes falling on
   * non-trading days, and a breakdown of quotes by their creation/modification type. The calculations are based on data
   * up to the day before the current date. For a detailed description of each metric, refer to the schema documentation
   * of the IHistoryquoteQuality interface.
   * </p>
   *
   * @param idSecuritycurrency The unique identifier of the security or currency pair.
   * @return An IHistoryquoteQuality object containing the detailed quality metrics. This may return null or an object
   *         with default/zero values if no relevant data is found for the specified ID.
   */
  @Query(nativeQuery = true)
  IHistoryquoteQuality getMissingsDaysCountByIdCurrency(Integer idSecuritycurrency);

  /**
   * Retrieves the most recent (youngest) historical quote for each security or currency pair associated with a specific
   * watchlist, together with the create type of that quote.
   * <p>
   * The query identifies all securities/currencies in the given watchlist, finds the maximum (latest) date for each
   * from their historical quotes, and then returns the security/currency ID, that latest date, the corresponding
   * closing price and how that price came into existence.
   * </p>
   * <p>
   * The upper date bound is not a convenience: linear gap filling may reach into the future, up to the maturity of a
   * bond or the horizon of the trading calendar, so without it the youngest quote of an instrument can be a price for a
   * day that has not happened yet.
   * </p>
   *
   * Named query: Historyquote.getYoungestHistorquoteForSecuritycurrencyByWatchlist
   *
   * @param idWatchlist The ID of the watchlist.
   * @param untilDate   The latest date a quote may carry, normally the current day.
   * @return A list of ISecuritycurrencyIdDateCloseCreateType objects, each containing the ID of the security/currency,
   *         the date of its youngest quote, the closing price on that date and the ordinal of its
   *         {@link grafioschtrader.types.HistoryquoteCreateType}. Returns an empty list if the watchlist has no
   *         instruments or no historical quotes are found for them.
   */
  @Query(nativeQuery = true)
  List<ISecuritycurrencyIdDateCloseCreateType> getYoungestHistorquoteForSecuritycurrencyByWatchlist(Integer idWatchlist,
      LocalDate untilDate);

  //@formatter:off
  /**
   * Retrieves the oldest and the newest end-of-day quote date of every instrument of the specified watchlist, scoped to
   * the current tenant to enforce data isolation.
   * - Uses id_tenant to prevent tenants from accessing each other’s data.
   * - Reads each of the two dates as a single entry at either end of the (id_securitycurrency, date) index. Grouping a
   *   join over historyquote instead would scan the whole history of every instrument on the watchlist.
   * - An instrument without any historical price is absent from the result.
   * - Returns results ordered by security ID in ascending order.
   * @param idWatchlist The identifier of the watchlist containing the instruments.
   * @param idTenant The owner of the watchlist.
   */
  //@formatter:on
  @Query(nativeQuery = true)
  List<IMinMaxDateHistoryquote> getMinMaxDateByWatchlist(Integer idWatchlist, Integer idTenant);

  //@formatter:off
  /**
   * Fetches complete quote records for a security and its related links within a given date range,
   * but only on dates where all expected linked entities have quotes.
   * - Unions historyquote entries from security_derived_link and security.id_link_securitycurrency sources
   *   filtered by id_securitycurrency = ?1 and date BETWEEN ?2 AND ?3.
   * - Identifies dates with exactly ?4 linked quotes via a grouped subquery and HAVING clause.
   * - Joins back to include only those dates in the final result set.
   * - Returns all historyquote columns ordered by date and id_securitycurrency.
   */
  //@formatter:on
  @Query(nativeQuery = true)
  List<Historyquote> getHistoryquoteFromDerivedLinksByIdSecurityAndDate(Integer idSecurity, LocalDate fromDate,
      LocalDate toDate, int requiredDayCount);

  /**
   * For a given list of security or currencypair identifiers, this method retrieves the earliest (minimum) and latest
   * (maximum) recorded dates from their historical quote data.
   * <p>
   * This can be useful for understanding the available date range of historical data for multiple instruments at once.
   *
   * @param idsSecuritycurrency A list of integer identifiers for securities or currencypairs.
   * @return A list of IMinMaxDateHistoryquote objects, ordered by security/currencypair identifier. Each object in the
   *         list represents an instrument from the input list for which historical data exists, and contains the
   *         instrument's identifier (idSecuritycurrency), its earliest historical quote date (minDate), and its latest
   *         historical quote date (maxDate). If an identifier from the input list has no historical quotes, it will not
   *         be present in the returned list. Returns an empty list if the input list is empty or no data is found for
   *         any of the provided IDs.
   */
  @Query(nativeQuery = true)
  List<IMinMaxDateHistoryquote> getMinMaxDateByIdSecuritycurrencyIds(List<Integer> idsSecuritycurrency);

  /**
   * Return of historical prices based on the trading calendar of the security. This means that a closed price can be
   * null if it does not exist. The expected trading days run from the active from date of the security up to
   * {@code fillUpToDate}, limited by its active to date. Existing prices after {@code fillUpToDate} are still returned,
   * so a later real price can close a trailing gap, but no further day is reported as missing.
   * <p>
   * The caller decides how far the calendar is trusted.
   * {@link grafioschtrader.entities.Stockexchange#getCalendarKnownUntil()} yields the date up to which the exchange
   * calendar is derived; a date beyond it means the exchange holidays of that period are unknown, so a day that is in
   * fact a holiday may be reported as missing.
   *
   * Named query: Historyquote.getClosedAndMissingHistoryquoteByIdSecurity
   *
   * @param idSecuritycurrency The identifier of the security
   * @param fillUpToDate       Last date for which a missing trading day is reported
   * @return Date with close price, ordered by date ascending
   */
  @Query(nativeQuery = true)
  List<IDateAndClose> getClosedAndMissingHistoryquoteByIdSecurity(Integer idSecuritycurrency, LocalDate fillUpToDate);

  /**
   * For each security or currencypair in a specified watchlist, retrieves the most recent available closing price on or
   * before a given target date.
   * <p>
   * The method first attempts to find a closing price from daily historical quotes (historyquote table) that is on or
   * older than the target date. If the target date falls within a defined period in a separate price period table
   * (historyquote_period), that price is also considered, using the target date as its effective date. Results from
   * both sources are combined to provide the most relevant price.
   *
   * @param idWatchlist The identifier of the watchlist containing the instruments.
   * @param date        The target date for which to find the closing prices.
   * @return A list of ISecuritycurrencyIdDateClose objects. Each object contains the instrument's identifier, the date
   *         of the closing price (this will be the target date if the price is sourced from the period table, or the
   *         actual latest available date if sourced from daily historical quotes), and the closing price itself. An
   *         empty list is returned if the watchlist is empty or no relevant price data can be found for any of the
   *         instruments.
   */
  @Query(nativeQuery = true)
  List<ISecuritycurrencyIdDateClose> getCertainOrOlderDayInHistorquoteForSecuritycurrencyByWatchlist(
      Integer idWatchlist, LocalDate date);

  //@formatter:off
  /**
   * Retrieves a list of security or currency pair closing prices (either daily or period-based) for a specified list of
   * security currency IDs and a given date.
   *
   * This query combines two data sources:
   * - From the "historyquote" table:
   * selects the latest available quote for each security currency ID that is less than or equal to the specified date.
   * The newest date per ID is determined first in a grouped derived table, which the (id_securitycurrency, date) index
   * answers with one entry per ID, and is then joined back for the close. A correlated MAX(date) subquery would visit
   * every quote row of every requested ID instead, which cost around 5 ms per instrument with a long history. This
   * query runs for all open positions of every portfolio summary, watchlist and dashboard holding card.
   * - From the "historyquote_period" table:
   * selects the period-based price if the given date falls within the defined date range (from_date to to_date).
   *
   * The results from both sources are combined using a UNION.
   *
   * @param idSecuritycurrencies the list of security currency IDs for which to fetch the data
   * @param date                 the target date for retrieving the closing prices
   *
   * @return a list of results containing the security or currency ID, the applicable date, and the corresponding closing
   *         price
   */
  //@formatter:on
  @Query(nativeQuery = true)
  List<ISecuritycurrencyIdDateCloseCreateType> getIdDateCloseByIdsAndDate(
      @Param("ids") List<Integer> idSecuritycurrencies, @Param("date") LocalDate date);

  //@formatter:off
  /**
   * Returns the daily closes of the currency pairs from several currencies into one target currency within a period.
   * The period performance per security converts each flow with the close of its day from the security currency into
   * the main currency, the rate the holding valuation of that day uses.
   *
   * Named query: Historyquote.getClosesOfCurrencyPairsInPeriod
   * Parameters in SQL:
   * - :fromCurrencies - the currencies to convert from, must not be empty
   * - :toCurrency - the currency to convert into
   * - :dateFrom, :dateTo - the period, both inclusive
   *
   * Columns of each Object[] in order: from_currency (String), date (LocalDate), close (Double).
   *
   * @param fromCurrencies the currencies to convert from
   * @param toCurrency     the target currency
   * @param dateFrom       first day, inclusive
   * @param dateTo         last day, inclusive
   * @return one row per currency pair and day with a close, unordered
   */
  //@formatter:on
  @Query(nativeQuery = true)
  List<Object[]> getClosesOfCurrencyPairsInPeriod(@Param("fromCurrencies") Collection<String> fromCurrencies,
      @Param("toCurrency") String toCurrency, @Param("dateFrom") LocalDate dateFrom, @Param("dateTo") LocalDate dateTo);

  /**
   * Returns the stored closes of all currency pairs with a currency on either side.
   *
   * Named query: Historyquote.getClosesOfPairsWithCurrency
   *
   * Columns of each Object[] in order: from_currency (String), to_currency (String), date, close (Double).
   *
   * @param currency the currency
   * @param dateFrom first day, inclusive
   * @param dateTo   last day, inclusive
   * @return one row per currency pair and day with a close, unordered
   */
  @Query(nativeQuery = true)
  List<Object[]> getClosesOfPairsWithCurrency(@Param("currency") String currency, @Param("dateFrom") LocalDate dateFrom,
      @Param("dateTo") LocalDate dateTo);

  /**
   * Retrieves all historical year-end closing prices for securities and currency pairs that are relevant to a specified
   * tenant.
   * <p>
   * Relevance is determined by analyzing the tenant's portfolios, including traded securities, currencies of cash
   * accounts, and currency pairs used for various conversions (such as between portfolio currencies and the tenant's
   * main currency, or between security currencies and the tenant's currency). For each relevant instrument (security or
   * currencypair) and for each year it possesses historical data, the method fetches the historical quote corresponding
   * to the last available trading day of that year.
   *
   * @param idTenant The identifier of the tenant for whom year-end historical quotes are required.
   * @return A list of Historyquote objects. Each object encapsulates the complete year-end historical data (including
   *         closing price and date) for a security or currencypair pertinent to the tenant. The list will contain one
   *         entry per instrument for each year that historical data is available. Returns an empty list if no relevant
   *         instruments or their historical year-end data are found.
   */
  @Query(nativeQuery = true)
  List<Historyquote> getSecuritycurrencyHistoryEndOfYearsByIdTenant(Integer idTenant);

  /**
   * Retrieves distinct historical closing prices for currency pairs actively used by a specific tenant, for a given
   * date. These are typically pairs needed to convert amounts to the tenant's main currency or to the currencies of its
   * portfolios.
   * <p>
   * The method determines "used" currency pairs by analyzing transactions, security currencies, and cash account
   * currencies associated with the tenant's portfolios. It then fetches the EOD (End-of-Day) exchange rates for these
   * pairs for the specified date, ensuring the conversion target is either the tenant's primary currency or a
   * portfolio's currency.
   *
   * @param idTenant The identifier of the tenant for whom relevant currency exchange rates are required.
   * @param date     The specific date for which the historical exchange rates are to be fetched.
   * @return A list of object arrays. Each array contains three elements in order: first, a Date object representing the
   *         date of the historical quote (this will be the same as the input 'date'); second, a String indicating the
   *         'from' currency code of the identified currency pair; and third, a Double value for the closing EOD
   *         exchange rate of this pair on the specified date. Returns an empty list if no relevant currency pair data
   *         is found for the tenant and date.
   */
  @Query(nativeQuery = true)
  List<Object[]> getUsedCurrencyHistoryquotesByIdTenantAndDate(Integer idTenant, LocalDate date);

  /**
   * Return exchange rate for dividend transactions depending on tenant and main currency. This include all exchange
   * rates from history quotes with transactions on foreign cash account.
   */
  @Query(nativeQuery = true)
  List<Object[]> getHistoryquoteCurrenciesForDividendsByIdTenantAndMainCurrency(Integer idTenant, String mainCurrency);

  /**
   * For a given tenant and a specified main currency, this method retrieves historical end-of-day (EOD) exchange rates.
   * These rates are specifically for ACCUMULATE (buy) and REDUCE (sell) transactions (as defined in the TransactionType
   * enum) that occurred in cash accounts denominated in a currency different from the specified main currency.
   * <p>
   * A cash account's currency is considered "foreign" if it does not match the provided main currency. The fetched
   * exchange rates represent the conversion from the foreign cash account's currency to the specified main currency,
   * effective as of the date of each relevant ACCUMULATE or REDUCE transaction. This is useful for valuing such
   * transactions in the context of the main currency.
   *
   * @param idTenant     The identifier of the tenant whose transactions are being analyzed.
   * @param mainCurrency The target currency (e.g., tenant's main reporting currency) against which foreign cash account
   *                     currencies are compared and to which they are converted.
   * @return A list of object arrays. Each array corresponds to an ACCUMULATE or REDUCE transaction in a foreign
   *         currency cash account and includes three elements in order: first, a Date object representing the
   *         transaction date (which is also the EOD exchange rate date); second, a String indicating the currency code
   *         of the foreign cash account involved in the transaction; and third, a Double value for the EOD exchange
   *         rate from that cash account's currency to the specified main currency. Returns an empty list if no such
   *         transactions or corresponding exchange rates are found.
   */
  @Query(nativeQuery = true)
  List<Object[]> getHistoryquoteCurrenciesForBuyAndSellByIdTenantAndMainCurrency(Integer idTenant, String mainCurrency);

  /**
   * For a given tenant and a specified main currency, this method retrieves historical end-of-day (EOD) exchange rates.
   * These rates are associated with specific transaction types including INTEREST_CASHACCOUNT, FEE, ACCUMULATE (buy),
   * REDUCE (sell), and DIVIDEND (corresponding to TransactionType enum values 2 through 6), which occurred in cash
   * accounts denominated in a currency different from the specified main currency.
   * <p>
   * A cash account's currency is considered "foreign" if it does not match the provided main currency. The fetched
   * exchange rates represent the conversion from the foreign cash account's currency to the specified main currency,
   * effective as of the date of each relevant transaction. This is useful for valuing these various transaction types
   * in the context of the main currency.
   *
   * @param idTenant     The identifier of the tenant whose transactions are being analyzed.
   * @param mainCurrency The target currency (e.g., tenant's main reporting currency) against which foreign cash account
   *                     currencies are compared and to which they are converted.
   * @return A list of object arrays. Each array corresponds to one of the specified transaction types
   *         (INTEREST_CASHACCOUNT, FEE, ACCUMULATE, REDUCE, DIVIDEND) in a foreign currency cash account and includes
   *         three elements in order: first, a Date object representing the transaction date (which is also the EOD
   *         exchange rate date); second, a String indicating the currency code of the foreign cash account involved in
   *         the transaction; and third, a Double value for the EOD exchange rate from that cash account's currency to
   *         the specified main currency. Returns an empty list if no such transactions or corresponding exchange rates
   *         are found.
   */
  @Query(nativeQuery = true)
  List<Object[]> getHistoryquoteCurrenciesForIntrFeeBuySellDivByIdTenantAndMainCurrency(Integer idTenant,
      String mainCurrency);

  /**
   * Closing rates of every currency other than the main currency that a transaction of a tenant is exposed to, on the
   * day of the transaction. A transaction is exposed to the currency of its cash account and to the currency of its
   * security, whatever its type. The query above covers only the cash account currency of interest, fee, purchase, sale
   * and dividend transactions, so the finance costs of a margin product are missing there.
   *
   * Named query: Historyquote.getHistoryquoteTransactionCurrenciesByIdTenantAndMainCurrency
   *
   * @param idTenant     the tenant whose transactions are examined
   * @param mainCurrency the currency the rates convert to, a transaction in this currency needs no rate
   * @return one row per day and currency: the date of the transaction, the currency and the closing rate of that
   *         currency pair on the day. A day without a stored rate has no row.
   */
  @Query(nativeQuery = true)
  List<Object[]> getHistoryquoteTransactionCurrenciesByIdTenantAndMainCurrency(Integer idTenant, String mainCurrency);

  /**
   * For every transaction occurring in a cash account whose currency differs from the tenant's main currency, this
   * method retrieves the corresponding historical end-of-day (EOD) exchange rate. The fetched rate facilitates the
   * conversion of amounts from the cash account's currency to the tenant's main currency, reflecting values as of each
   * transaction's date.
   * <p>
   * This is primarily used for valuing all transactions from foreign currency cash accounts in the tenant's primary
   * reference currency. It applies to any transaction type within such accounts.
   *
   * @param idTenant The identifier of the tenant for whom these transaction-related exchange rates are required.
   * @return A list of object arrays, where each array corresponds to a transaction in a foreign currency cash account.
   *         Each array contains three elements in order: first, a Date object representing the transaction date (which
   *         is also the EOD exchange rate date); second, a String indicating the currency code of the cash account (the
   *         'from' currency in the conversion); and third, a Double value for the EOD exchange rate from the cash
   *         account's currency to the tenant's main currency. Returns an empty list if no such transactions or
   *         corresponding exchange rates are found.
   */
  @Query(nativeQuery = true)
  List<Object[]> getHistoryquotesForAllForeignTransactionsByIdTenant(Integer idTenant);

  //@formatter:off
  /**
   * For a specified portfolio, this method retrieves historical end-of-day (EOD) exchange rates
   * for all transactions conducted in its associated cash accounts, but only when the cash account's
   * currency differs from the portfolio's main currency.
   * <p>
   * The exchange rates provided are for converting the cash account's currency (the 'from' currency)
   * to the portfolio's main currency (the 'to' currency), effective on the date of each transaction.
   * This helps in valuing transactions from foreign currency cash accounts in the portfolio's reference currency.
   * Retrieves end-of-day exchange rates for cross-currency transactions in the specified portfolio.
   * - Scopes to the portfolio’s security cash accounts and their linked cash accounts.
   * - Filters to only those accounts where the cash account currency differs from the portfolio currency.
   * - Determines the currency pair from the cash account currency to the portfolio currency.
   * - Joins historyquote on the currency pair and transaction date to fetch the closing rate.
   * - Returns one row per transaction containing:
   *     • date (h.date)
   *     • source currency (cp.from_currency)
   *     • exchange rate (h.close)
   * @param idPortfolio The identifier of the portfolio for which to fetch these exchange rates.
   * @return see above
   */
  //@formatter:on
  @Query(nativeQuery = true)
  List<Object[]> getHistoryquotesForAllForeignTransactionsByIdPortfolio(Integer idPortfolio);

  //@formatter:off
  /**
   * For every transaction within a specified cash account, this method retrieves the historical
   * end-of-day (EOD) exchange rate. This rate is used for converting the currency of the
   * security involved in the transaction to the main currency of the portfolio to which the
   * cash account belongs. The exchange rate corresponds to the date of each transaction.
   * <p>
   * This method is typically used to value transactions involving foreign securities in the
   * portfolio's reference currency at the time they occurred.
   * Retrieves the end-of-day exchange rate for every transaction in the specified cash account (?1).
   * - Joins portfolio → cash account → transaction → securitycurrency → security → currencypair
   *   to determine each security’s currency pair relative to the portfolio.
   * - Joins historyquote on transaction date (t.tt_date = h.date) to fetch the closing rate.
   * - Returns one row per transaction with:
   *     • date (h.date)
   *     • source currency code (cp.from_currency)
   *     • exchange rate (h.close)
   * @param idSecurityaccount The identifier of the cash account for which transaction-related exchange rates are being fetched.
   * @return see above
   */
  //@formatter:on
  @Query(nativeQuery = true)
  List<Object[]> getHistoryquotesForAllForeignTransactionsByIdSecuritycashAccount(Integer idSecurityaccount);

  /**
   * For all transactions associated with a specific security across all portfolios of a given tenant, this method
   * retrieves the historical end-of-day (EOD) exchange rate. The rate is for converting the security's currency to the
   * tenant's main currency, as of each transaction's date.
   * <p>
   * This is useful for analyzing transaction values in the tenant's primary reference currency.
   *
   * @param idTenant           The identifier of the tenant whose transactions are being considered.
   * @param idSecuritycurrency The identifier of the security involved in the transactions.
   * @return A list of object arrays, where each array represents a transaction and its corresponding exchange rate.
   *         Each array contains three elements in order: first, a Date object for the transaction date (also the EOD
   *         exchange rate date); second, a String for the security's currency code (the source currency for
   *         conversion); and third, a Double value for the EOD exchange rate from the security's currency to the
   *         tenant's main currency (representing the 'close' price from historical quotes for the relevant currency
   *         pair). An empty list is returned if no matching transactions or exchange rates are found.
   */
  @Query(nativeQuery = true)
  List<Object[]> findByIdTenantAndIdSecurityFoCuHistoryquotes(Integer idTenant, Integer idSecuritycurrency);

  /**
   * For each transaction involving a specific security within a given portfolio, this method retrieves the relevant
   * historical end-of-day (EOD) exchange rate. The rate provided is for converting the security's currency to the main
   * currency of the portfolio, as of the transaction's date.
   * <p>
   * This is typically used to determine the value of security transactions in the portfolio's reference currency at the
   * time they occurred.
   *
   * @param idPortfolio        The identifier of the portfolio containing the transactions.
   * @param idSecuritycurrency The identifier of the security for which the conversion rates for its transactions are
   *                           being sought.
   * @return A list of object arrays. Each array corresponds to a transaction of the specified security within the
   *         portfolio and contains three elements in order: first, a Date object representing the transaction date
   *         (which is also the EOD exchange rate date); second, a String for the security's currency code (the 'from'
   *         currency in the conversion); and third, a Double value for the EOD exchange rate from the security's
   *         currency to the portfolio's main currency (representing the 'close' price from historical quotes for the
   *         relevant currency pair). Returns an empty list if no such transactions or corresponding exchange rates are
   *         found.
   */

  @Query(nativeQuery = true)
  List<Object[]> findByIdPortfolioAndIdSecurityFoCuHistoryquotes(Integer idPortfolio, Integer idSecuritycurrency);

 //@formatter:off
 /**
  * For each transaction of the specified security (?2) in the given cash account (?1),
  * retrieves the end-of-day exchange rate from the security’s currency to the portfolio’s currency.
  * - Joins portfolio → cash account → transaction → securitycurrency → security → currencypair
  *   to identify the correct currency pair.
  * - Joins historyquote on the transaction date (t.tt_date = h.date) to get the close price.
  * - Returns one row per transaction containing:
  *     • date (h.date)
  *     • source currency code (cp.from_currency)
  *     • conversion rate (h.close)
  * @param idSecuritycashAccount The identifier of the cash account where the transactions occurred.
  * @param idSecuritycurrency The identifier of the security involved in the transactions.
  * @return see above
  */
  //@formatter:on
  @Query(nativeQuery = true)
  List<Object[]> findByIdSecurityaccountAndIdSecurityFoCuHistoryquotes(Integer idSecuritycashAccount,
      Integer idSecuritycurrency);

  /**
   * Calculates and returns a list of dates representing End-of-Day (EOD) records that are missing for a given security.
   * These missing dates are identified by comparing the EOD records of the specified security against those of a
   * reference calendar (typically a market index), considering only dates on or after the security's activation date.
   *
   * @param idSecuritycurrencyIndex The unique identifier of the security or currency pair used as the reference
   *                                calendar. EOD dates present for this reference are used to find gaps in the target
   *                                security's data.
   * @param idSecuritycurrency      The unique identifier of the security for which missing EOD dates are being sought.
   * @return A chronologically ordered list of Date objects. Each date in the list signifies an EOD record that exists
   *         for the reference calendar but is missing for the target security, on or after its activation date. Returns
   *         an empty list if no such discrepancies are found.
   */
  @Query(nativeQuery = true)
  List<LocalDate> getMissingEODForSecurityByUpdCalendarIndex(Integer idSecuritycurrencyIndex,
      Integer idSecuritycurrency);

  /**
   * Retrieves missing end-of-day (EOD) historical quotes for a derived security up to a specified date.
   *
   * <p>
   * A derived security calculates its price based on one or more underlying securities (defined by
   * {@link Security#idLinkSecuritycurrency} and {@link SecurityDerivedLink}). This method identifies trading days where
   * all dependent securities have historical data, but the derived security itself is missing a history quote entry.
   * </p>
   *
   * <p>
   * The query uses a CTE-based approach to:
   * </p>
   * <ol>
   * <li>Collect all security dependencies (main link + additional links from security_derived_link)</li>
   * <li>Find dates where ALL dependencies have complete data (up to maxDate)</li>
   * <li>Return historyquote records for those dates where the derived security has no entry</li>
   * </ol>
   *
   * <p>
   * The returned historyquote objects contain the source data needed to calculate the derived security's price using
   * its formula ({@link Security#formulaPrices}).
   * </p>
   *
   * @param idSecuritycurrency the ID of the derived security to check for missing data
   * @param maxDate            the maximum date to check (inclusive), typically yesterday or current date
   * @return list of historyquote records from dependency securities for dates where the derived security is missing
   *         data, ordered by date (descending) and dependency ID
   */
  @Query(nativeQuery = true)
  List<Historyquote> getMissingDerivedSecurityEOD(Integer idSecuritycurrency, LocalDate maxDate);

  /**
   * Inserts a history quote using INSERT IGNORE to silently skip duplicates without throwing exceptions. This is used
   * for filling non-trading day gaps where concurrent processes may attempt to insert the same records. Unlike standard
   * JPA save operations, this native query does not mark the transaction for rollback on duplicate key conflicts.
   *
   * @param idSecuritycurrency The security or currency pair identifier.
   * @param date               The date of the history quote.
   * @param close              The closing price.
   * @param open               The opening price (nullable).
   * @param high               The high price (nullable).
   * @param low                The low price (nullable).
   * @param volume             The trading volume (nullable).
   * @param createType         The creation type (e.g., FILLED_NON_TRADE_DAY = 1).
   * @return The number of rows inserted (1 if inserted, 0 if skipped due to duplicate).
   */
  @Modifying
  @Query(value = "INSERT IGNORE INTO historyquote (id_securitycurrency, date, close, open, high, low, volume, "
      + "create_type, create_modify_time) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, NOW())", nativeQuery = true)
  int insertIgnore(Integer idSecuritycurrency, LocalDate date, double close, Double open, Double high, Double low,
      Long volume, byte createType);

  /**
   * Retrieves the minimum date, maximum date, and total count of historical quotes for a given security or currency
   * pair. Used by GTNet coverage queries to determine which peer has the longest historical data coverage.
   *
   * @param idSecuritycurrency the ID of the security or currency pair
   * @return array of [minDate, maxDate, count], or [null, null, 0] if no data exists
   */
  @Query("SELECT MIN(h.date), MAX(h.date), COUNT(h) FROM Historyquote h WHERE h.idSecuritycurrency = ?1")
  Object[] findMinMaxDateAndCount(Integer idSecuritycurrency);

  /** Returns id, minimum date, maximum date and record count for each requested local instrument. */
  @Query("SELECT h.idSecuritycurrency, MIN(h.date), MAX(h.date), COUNT(h) FROM Historyquote h "
      + "WHERE h.idSecuritycurrency IN ?1 GROUP BY h.idSecuritycurrency")
  List<Object[]> findCoverageBySecuritycurrencyIds(List<Integer> idSecuritycurrencies);

  /** Date range of the quotes of one security and the percentage (0-100) of them with open, high and low. */
  public interface HistoryRangeQuality {
    Integer getIdSecuritycurrency();

    LocalDate getMinDate();

    LocalDate getMaxDate();

    Double getOhlPercentage();
  }

  public interface SecurityCurrencyIdAndDate {
    Integer getIdSecuritycurrency();

    LocalDate getDate();
  }

}
