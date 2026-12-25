package grafioschtrader.repository;

import java.lang.reflect.InvocationTargetException;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;

import grafiosch.entities.User;
import grafioschtrader.dto.InstrumentStatisticsResult;
import grafioschtrader.dto.SeasonalReturnsResult;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.reportviews.historyquotequality.HistoryquoteQualityGrouped;
import grafioschtrader.reportviews.historyquotequality.HistoryquoteQualityHead;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.reportviews.securitycurrency.ISecurityDataProviderUrls;
import grafioschtrader.reportviews.securitycurrency.SecurityDataProviderUrls;
import grafioschtrader.reportviews.securitycurrency.SecuritycurrencyPosition;
import grafioschtrader.repository.SecurityJpaRepository.SplitAdjustedHistoryquotesResult;
import grafioschtrader.search.AdvancedSearchResult;
import grafioschtrader.search.SecuritycurrencySearch;
import grafioschtrader.types.SeasonalPeriodType;

public interface SecurityJpaRepositoryCustom extends ISecuritycurrencyService<Security> {

  /**
   * Batch query to find securities by ISIN+currency tuples in a single database query. Used by GTNet lastprice exchange
   * to efficiently query multiple securities.
   *
   * @param isinCurrencyPairs list of [isin, currency] pairs to query
   * @return list of matching Security entities
   */
  List<Security> findByIsinCurrencyTuples(List<String[]> isinCurrencyPairs);

  /**
   * Completes the history for all securities or currency pairs associated with the given stock exchanges until
   * yesterday's date.
   *
   * @param idsStockexchange A list of stock exchange IDs for which to update the security history.
   * @return A list of securities for which the history was updated.
   */
  List<Security> catchAllUpSecurityHistoryquote(List<Integer> idsStockexchange);

  /**
   * Updates the last intraday price for all securities.
   */
  void updateAllLastPrices();

  /**
   * Updates the last price for a given list of securities.
   *
   * @param securities A list of securities for which to update the last price.
   * @return The list of securities with updated last prices.
   */
  List<Security> updateLastPriceByList(List<Security> securyties);

  /**
   * Updates the last price for a given list of securities after the caller has already refreshed some instruments.
   * Every derived security is calculated after the instruments it links to: linked instruments that are neither in the
   * list nor among the refreshed ones are updated first, without becoming part of the result, and derived securities
   * built on derived securities are calculated in their dependency order.
   *
   * @param securities           the securities to update
   * @param refreshedInstruments securities and currency pairs updated earlier in the same price update, for example the
   *                             currency pairs of a watchlist or the instruments filled by a GTNet peer. They are not
   *                             requested again, and the derived calculation uses these instances instead of the
   *                             database copy, because a GTNet price is not persisted.
   * @return the securities of the list with updated last prices, the non-derived ones first
   */
  List<Security> updateLastPriceByList(List<Security> securities,
      Collection<? extends Securitycurrency<?>> refreshedInstruments);

  /**
   * Finds securities that are active on or after the specified date, also includes the private instruments. They are
   * sorted by name.
   *
   * @param dateString The date string (YYYY-MM-DD) to filter active securities.
   * @return A list of active securities.
   */
  List<Security> findByActiveToDateGreaterThanEqualOrderByName(String dateString);

  /**
   * Retrieves tradable securities for a given tenant and watchlist ID.
   *
   * @param idWatchlist The ID of the watchlist.
   * @return A list of tradable securities.
   */
  List<Security> getTradableSecuritiesByTenantAndIdWatschlist(Integer idWatchlist);

  /**
   * Attempts to update the intraday data for securities in a specific watchlist, whereby the number of failed intraday
   * loads must be greater than 0. The user could trigger this action to force an intraday update of a previously
   * unsuccessful update.
   *
   * @param idTenant    The tenant's ID, for security reasons.
   * @param idWatchlist The ID of the watchlist.
   * @return A list of securities for which intraday data update was attempted.
   */
  List<Security> tryUpToIntradayDataWhenRetryIntraLoadGreaterThan0(Integer idTenant, Integer idWatchlist);

  /**
   * Attempts to update the historical price data for securities in a specific watchlist, where the number of failed
   * historical loads must be greater than 0. The user could trigger this action to force a historical price data update
   * of a previously unsuccessful update.
   *
   * @param idTenant    The tenant's ID, for security reasons.
   * @param idWatchlist The ID of the watchlist.
   * @return A list of securities for which historical data update was attempted.
   */
  List<Security> tryUpToDateHistoricalDataWhenRetryHistoryLoadGreaterThan0(Integer idTenant, Integer idWatchlist);

  /**
   * Calculates gain/loss for a security position based on a specified date or the newest price.
   *
   * @param securitycurrencyPositionSummary The summary of the security position.
   * @param positionCloseOnLatestPrice      Interface for closing position on latest price.
   * @param untilDate                       The date until which to calculate the gain/loss. If null, the newest price
   *                                        is used.
   */
  void calcGainLossBasedOnDateOrNewestPrice(SecurityPositionSummary securitycurrencyPositionSummary,
      IPositionCloseOnLatestPrice<Security, SecurityPositionSummary> positionCloseOnLatestPrice, LocalDate untilDate);

  /**
   * Calculates gain/loss for a list of security positions based on a specified date or the newest price.
   *
   * @param securitycurrencyPositionSummary A list of security position summaries.
   * @param untilDate                       The date until which to calculate the gain/loss. If null, the newest price
   *                                        is used.
   */
  void calcGainLossBasedOnDateOrNewestPrice(List<SecurityPositionSummary> securitycurrencyPositionSummary,
      LocalDate untilDate);

  /**
   * Calculates gain/loss for a list of security positions based on a specified date or the newest price, using a
   * provided interface for position closing.
   *
   * @param securitycurrencyPositionSummary A list of security position summaries.
   * @param positionCloseOnLatestPrice      Interface for closing position on latest price.
   * @param untilDate                       The date until which to calculate the gain/loss. If null, the newest price
   *                                        is used.
   */
  void calcGainLossBasedOnDateOrNewestPrice(List<SecurityPositionSummary> securitycurrencyPositionSummary,
      IPositionCloseOnLatestPrice<Security, SecurityPositionSummary> positionCloseOnLatestPrice, LocalDate untilDate);

  /**
   * Searches for securities based on the provided search criteria.
   *
   * @param securitycurrencySearch The search criteria.
   * @return A list of securities matching the criteria.
   */
  List<Security> searchByCriteria(final SecuritycurrencySearch securitycurrencySearch);

  /**
   * Searches for securities based on criteria, excluding those in a given watchlist or correlation set. It is intended,
   * for example, to expand a correlation set or watch list with additional instruments. Therefore, existing instruments
   * may no longer appear in the selection.
   *
   * @param idWatchlist            ID of the watchlist whose existing instruments are no longer offered
   * @param idCorrelationSet       ID of the correlation set whose existing instruments are no longer offered
   * @param securitycurrencySearch The search criteria.
   * @param idTenant               Securities with an active open position may be selected; this ID is required for this
   *                               purpose
   * @return A list of securities matching the criteria.
   */
  List<Security> searchBuilderWithExclusion(Integer idWatchlist, Integer idCorrelationSet,
      SecuritycurrencySearch securitycurrencySearch, Integer idTenant);

  /**
   * Same search as {@link #searchBuilderWithExclusion}, additionally returning the values that satisfied the criteria
   * on user-defined fields and indicators of {@link SecuritycurrencySearch#getAdvancedCriteria()}. Those criteria are
   * validated against the fields of the logged-in user; they are ignored when the search has an ISIN. Indicator
   * criteria are evaluated only for the securities that remain after all other criteria, and the search fails when
   * there are more of them than the limit of the fields.
   *
   * @param idWatchlist            ID of the watchlist whose existing instruments are no longer offered
   * @param idCorrelationSet       ID of the correlation set whose existing instruments are no longer offered
   * @param securitycurrencySearch The search criteria.
   * @param idTenant               Securities with an active open position may be selected; this ID is required for this
   *                               purpose
   * @return the matching securities, the matched values per security and the number of candidates that could not be
   *         evaluated for an indicator
   */
  AdvancedSearchResult searchWithAdvancedCriteria(Integer idWatchlist, Integer idCorrelationSet,
      SecuritycurrencySearch securitycurrencySearch, Integer idTenant);

  /**
   * Processes open positions and calculates gain/loss as if these positions were closed at the actual price on a given
   * date.
   *
   * @param untilDate          The date to calculate the gain/loss.
   * @param summarySecurityMap A map containing the calculations for each individual security, which will be updated.
   * @return The list of updated security position summaries.
   */
  List<SecurityPositionSummary> processOpenPositionsWithActualPrice(LocalDate untilDate,
      Map<Security, SecurityPositionSummary> summarySecurityMap);

  /**
   * Reloads the full historical price data for a security asynchronously. This is typically used when historical data
   * needs to be completely refreshed, for example, after a stock split.
   *
   * @param securitycurrency The security for which to reload the history.
   */
  void reloadAsyncFullHistoryquote(Security securitycurrency);

  /**
   * Reloads the full historical price data for a security by its ID, using an external trigger. This means that loading
   * was triggered by a user. This is an asynchronous process.
   *
   * @param idSecuritycurrency The ID of the security/currency pair.
   */
  void reloadAsyncFullHistoryquoteExternal(Integer idSecuritycurrency);

  /**
   * The user interface receives a link to check the price data provider of a security. If an API key is required, only
   * the backend can evaluate this link and return the corresponding content. The content of the provider may also be
   * determined in the backend for other reasons.
   *
   * @param idSecuritycurrency The ID of the security.
   * @param isIntraday         True if intraday data is requested, false for historical data.
   * @return The raw response string from the data provider.
   */
  String getDataProviderResponseForUser(final Integer idSecuritycurrency, final boolean isIntraday);

  /**
   * Gets the direct link to the data provider for a security's price data (historical or intraday) for user display.
   *
   * @param idSecuritycurrency The ID of the security.
   * @param isIntraday         True if intraday data is requested, false for historical data.
   * @return The URL string for the data provider.
   */
  String getDataProviderLinkForUser(final Integer idSecuritycurrency, final boolean isIntraday);

  /**
   * Retrieves the raw response from the data provider for a security's dividend or split information.
   *
   * @param idSecuritycurrency The ID of the security.
   * @param isDiv              True if dividend data is requested, false for split data.
   * @return The raw response string from the data provider.
   */
  String getDivSplitProviderResponseForUser(final Integer idSecuritycurrency, final boolean isDiv);

  HistoryquoteQualityHead getHistoryquoteQualityHead(HistoryquoteQualityGrouped groupedBy);

  /**
   * Checks if a user has the permission to change derived fields of a security. These properties include the basic
   * instrument, the formula and the additional instruments.
   *
   * @param user             The user attempting the change.
   * @param security         The security being modified.
   * @param existingSecurity The existing state of the security before modification.
   * @return True if the user can change derived fields, false otherwise.
   */
  boolean checkUserCanChangeDerivedFields(User user, Security security, Security existingSecurity);

  /**
   * Sets the appropriate download link for dividend data on the {@code securitycurrencyPosition}. If a dividend data
   * connector is configured for the security and requires an API key that the current context may not provide directly
   * to the frontend, this method sets a backend-redirect URL. Otherwise, it attempts to set a direct URL to the
   * dividend data provider. The link is set on the {@code dividendUrl} property of the
   * {@code securitycurrencyPosition}.
   *
   * @param securitycurrencyPosition The security position object on which the dividend download URL should be set.
   */
  void setDividendDownloadLink(SecuritycurrencyPosition<Security> securitycurrencyPosition);

  /**
   * Sets the appropriate download link for stock split data on the {@code securitycurrencyPosition}. If a split data
   * connector is configured for the security and requires an API key that the current context may not provide directly
   * to the frontend, this method sets a backend-redirect URL. Otherwise, it attempts to set a direct URL to the split
   * data provider. The link is set on the {@code splitUrl} property of the {@code securitycurrencyPosition}.
   *
   * @param securitycurrencyPosition The security position object on which the split download URL should be set.
   */
  void setSplitDownloadLink(SecuritycurrencyPosition<Security> securitycurrencyPosition);

  /**
   * Sets the dividend download link on the provided URL holder object.
   *
   * @param security  The security for which to generate the dividend download link.
   * @param urlHolder The object implementing ISecurityDataProviderUrls to receive the URL.
   */
  void setDividendDownloadLink(Security security, ISecurityDataProviderUrls urlHolder);

  /**
   * Sets the split download link on the provided URL holder object.
   *
   * @param security  The security for which to generate the split download link.
   * @param urlHolder The object implementing ISecurityDataProviderUrls to receive the URL.
   */
  void setSplitDownloadLink(Security security, ISecurityDataProviderUrls urlHolder);

  /**
   * Retrieves all data provider URLs for a security. This includes intraday, historical, dividend, and split URLs.
   *
   * @param idSecuritycurrency The ID of the security.
   * @return A SecurityDataProviderUrls object containing all available URLs.
   */
  SecurityDataProviderUrls getDataProviderUrls(Integer idSecuritycurrency);

  /**
   * Retrieves statistical results for a security within a given date range.
   *
   * @param idSecuritycurrency The ID of the security.
   * @param dateFrom           The start date of the period.
   * @param dateTo             The end date of the period.
   * @return An InstrumentStatisticsResult object containing the statistics.
   */
  InstrumentStatisticsResult getSecurityStatisticsReturnResult(Integer idSecuritycurrency, LocalDate dateFrom,
      LocalDate dateTo) throws IllegalAccessException, InvocationTargetException, NoSuchMethodException;

  /**
   * Builds a seasonality heat map (period returns by year and month/quarter) for a security or currency pair.
   *
   * @param idSecuritycurrency the security or currency pair to analyse
   * @param periodType         column granularity, monthly or quarterly
   * @param includeDividends   when true, dividends/interest are added to the period return (ignored for instruments
   *                           that pay none)
   * @param inTenantCurrency   when true, returns are converted into the tenant main currency (ignored when no
   *                           conversion is possible, e.g. currency pairs or matching currencies)
   * @return the seasonality result including footer statistics and capability flags
   */
  SeasonalReturnsResult getSeasonalReturns(Integer idSecuritycurrency, SeasonalPeriodType periodType,
      boolean includeDividends, boolean inTenantCurrency);

  /**
   * Rebuilds the historical price data for a security or currency pair. This can be necessary in cases like data
   * corruption or after significant events like splits.
   *
   * @param security The security for which to rebuild history.
   * @return The security with its rebuilt history.
   */
  Security rebuildSecurityCurrencypairHisotry(Security security);

  /**
   * Tries to determine if the supplier's historical price data already reflects the youngest split. The days until the
   * next attempt are only set while this is open: not when the history must be reloaded, and not when the stored
   * history is adjusted already.
   */
  SplitAdjustedHistoryquotesResult isLatestSplitHistoryquotePossibleAdjusted(Security security,
      List<Securitysplit> securitysplits) throws Exception;

  /**
   * Returns the name or text of the currency pair for the ID of the entity for securities and currency pairs.
   *
   * @return Map with the ID of the entity and the name or text as value.
   */
  Map<Integer, String> getSecurityCurrencyPairInfo();

  /**
   * Checks whether the configured intraday, historical, dividend, and split connectors support the security and clears
   * URL extension fields that are not used by the corresponding connector.
   * <p>
   * This method is exposed through the repository interface only for {@code ConnectorUrlExtenstionTest}. Remove this
   * public test hook when that data-verification test is removed or redesigned; the protected save-path implementation
   * must remain.
   *
   * @param security the security whose connector configuration and URL extensions are checked
   */
  void checkAndClearSecuritycurrencyConnectors(final Security security);

  /**
   * Resets retry_history_load and retry_intra_load counters to zero for all securities that are active on the given
   * date and optionally filtered by connector. Securities with retry counters greater than zero and a configured
   * connector will have their counters reset.
   *
   * @param connectorId  the full connector ID (e.g., "gt.datafeed.yahoo") to filter, or null to reset for all
   *                     connectors
   * @param activeOnDate the date to check if security is active (activeToDate >= this date)
   */
  void resetRetryCountersByConnector(String connectorId, LocalDate activeOnDate);

  /**
   * Writes the four GTNet exchange flags of several securities in one go.
   *
   * <p>
   * The flags decide which instruments this instance offers to its GTNet peers and which it wants to receive, so they
   * are shared data rather than tenant data. Every row is therefore checked against the ordinary editing rights of the
   * instrument: an administrator and a user with the extended editing right may change any instrument, everybody else
   * only the instruments they created themselves. A row the caller may not change aborts the whole request with a
   * {@link SecurityException}, because the user interface never offers such a row.
   * </p>
   *
   * <p>
   * Ids without a persisted security are skipped silently; only the four {@code gtNet*} flags and the modification
   * timestamp are written.
   * </p>
   *
   * @param securities the securities carrying the desired flag values, identified by their id
   * @return the persisted securities, in the order they were accepted
   */
  List<Security> batchUpdateGTNetExchange(List<Security> securities);

  /**
   * Checks whether the given instrument is bound to the kind of stock exchange it currently belongs to. That is the
   * case as soon as something depends on where its prices come from: a history quote exists, a period was entered by
   * the user, or the instrument was traded at least once. A traded instrument counts even without any recorded price,
   * because its positions are valued from the price source its kind of exchange implies.
   *
   * <p>
   * The system created period which every instrument on a stock exchange without market value carries does not count on
   * its own, because it is written by {@code adjustHistoryquotePeriod} on every save and would therefore lock such an
   * instrument right after its creation. A wrongly chosen exchange stays correctable as long as nothing was recorded
   * and nothing was traded.
   * </p>
   *
   * @param idSecuritycurrency the security to check
   * @return true when the instrument may only move to a stock exchange of its own kind
   */
  boolean isStockexchangeCategoryLocked(Integer idSecuritycurrency);

}
