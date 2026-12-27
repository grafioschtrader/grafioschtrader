/*
 * To change this license header, choose License Headers in Project Properties.
 * To change this template file, choose Tools | Templates
 * and open the template in the editor.
 */
package grafioschtrader.repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.ObjectUtils;

import grafiosch.BaseConstants;
import grafiosch.common.DataHelper;
import grafiosch.common.UserAccessHelper;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.GlobalConstants;
import grafioschtrader.GlobalParamKeyDefault;
import grafioschtrader.connector.ConnectorHelper;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.IFeedConnector.FeedSupport;
import grafioschtrader.dto.CrossRateRequest;
import grafioschtrader.dto.CrossRateResponse;
import grafioschtrader.dto.CrossRateResponse.CurrenciesAndClosePrice;
import grafioschtrader.dto.CurrencypairLookupData;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Tenant;
import grafioschtrader.priceupdate.historyquote.BaseHistoryquoteThru;
import grafioschtrader.priceupdate.historyquote.HistoryquoteThruConnector;
import grafioschtrader.priceupdate.historyquote.HistoryquoteThruGTNet;
import grafioschtrader.priceupdate.historyquote.IHistoryquoteLoad;
import grafioschtrader.priceupdate.historyquote.SecurityCurrencyMaxHistoryquoteData;
import grafioschtrader.priceupdate.intraday.IntradayThruConnector;
import grafioschtrader.reportviews.account.CashaccountPositionSummary;
import grafioschtrader.search.CurrencyPairSearchBuilder;
import grafioschtrader.search.SecuritycurrencySearch;
import grafioschtrader.service.GTNetHistoryquoteService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.TaskTypeExtended;
import jakarta.annotation.PostConstruct;

public class CurrencypairJpaRepositoryImpl extends SecuritycurrencyService<Currencypair, CashaccountPositionSummary>
    implements IPositionCloseOnLatestPrice<Currencypair, CashaccountPositionSummary>, CurrencypairJpaRepositoryCustom {

  private final Logger log = LoggerFactory.getLogger(this.getClass());

  @Autowired
  protected CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Autowired
  private TenantJpaRepository tenantJpaRepository;

  @Autowired
  private GTNetHistoryquoteService gtNetHistoryquoteService;

  @Autowired
  private GenericConnectorEndpointJpaRepository genericConnectorEndpointJpaRepository;

  ////////////////////////////////////////////////////////////////
  // Historical prices
  ////////////////////////////////////////////////////////////////

  @PostConstruct
  private void postConstruct() {
    HistoryquoteThruConnector<Currencypair> connectorThru = new HistoryquoteThruConnector<>(entityManager,
        globalparametersService, feedConnectorbeans, this, Currencypair.class, genericConnectorEndpointJpaRepository);
    historyquoteThruConnector = new HistoryquoteThruGTNet<>(connectorThru, gtNetHistoryquoteService,
        globalparametersJpaRepository, globalparametersService, currencypairJpaRepository);
    intradayThruConnector = new IntradayThruConnector<>(currencypairJpaRepository, globalparametersService,
        feedConnectorbeans, this, genericConnectorEndpointJpaRepository);
  }

  @Override
  protected IHistoryquoteLoad<Currencypair> getHistorquoteLoad(Currencypair currencypair) {
    return historyquoteThruConnector;
  }

  @Override
  @Transactional
  @Modifying
  public void fillEmptyCurrencypair(Integer idSecuritycurrency) {
    Optional<Currencypair> currencypairOpt = currencypairJpaRepository.findById(idSecuritycurrency);
    if (currencypairOpt.isPresent()) {
      fillEmptyCurrencypair(currencypairOpt.get());
    } else {
      throw new IllegalArgumentException("The currency pair with ID " + idSecuritycurrency + " was not found!");
    }
  }

  /**
   * Deliberately not annotated with {@code @Transactional}: the connector branch already commits per instrument on
   * ForkJoinPool threads and the GTNet branch saves per instrument, so a caller-thread transaction would only keep the
   * {@code securitycurrency} row locks of every processed instrument open until the last data provider call returned.
   */
  @Override
  public List<Currencypair> catchAllUpCurrencypairHistoryquote() {
    return historyquoteThruConnector.catchAllUpSecuritycurrencyHistoryquote(null);
  }

  /**
   * Deliberately not annotated with {@code @Transactional}. Each currency pair is processed in its own transaction via
   * {@link #fillEmptyDaysInHistoryquoteForCurrencypair(Integer)} on the repository proxy, because the gap filling
   * contacts the data provider over HTTP. A single surrounding transaction would hold the row lock of every
   * already-processed pair until the whole run committed, which made concurrent intraday price updates fail with a lock
   * wait timeout. A failure on one pair must not abort the remaining ones.
   */
  @Override
  public void allCurrenciesFillEmptyDaysInHistoryquote() {
    for (Integer idSecuritycurrency : currencypairJpaRepository.findAllIdSecuritycurrency()) {
      try {
        currencypairJpaRepository.fillEmptyDaysInHistoryquoteForCurrencypair(idSecuritycurrency);
      } catch (Exception ex) {
        log.error("Fill empty days in historyquote failed for currencypair id={}", idSecuritycurrency, ex);
      }
    }
  }

  @Override
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  @Modifying
  public void fillEmptyDaysInHistoryquoteForCurrencypair(Integer idSecuritycurrency) {
    Currencypair currencypair = currencypairJpaRepository.findByIdSecuritycurrency(idSecuritycurrency);
    if (currencypair != null) {
      currencyFillEmptyDaysInHistoryquote(currencypair, globalparametersService.getMaxFillDaysCurrency());
    }
  }

  @Override
  public void currencieyFillEmptyDaysInHistoryquote(Currencypair currencypair) {
    final int maxFillDays = globalparametersService.getMaxFillDaysCurrency();
    currencyFillEmptyDaysInHistoryquote(currencypair, maxFillDays);
  }

  @Override
  public Double getClosePriceForDate(Currencypair currencypair, LocalDate closeDate) {
    if (!closeDate.isBefore(LocalDate.now())) {
      return currencypair.getSLast();
    }
    Double close = getHistoricalClosePriceForDate(currencypair, closeDate);
    if (close != null) {
      return close;
    }
    return closeDate.plusDays(GlobalConstants.EX_CHANGE_RATE_DAYS_LIMIT_LATEST_PRICE).isAfter(LocalDate.now())
        ? currencypair.getSLast()
        : null;
  }

  @Override
  public Double getHistoricalClosePriceForDate(Currencypair currencypair, LocalDate closeDate) {
    return historyquoteJpaRepository.findByIdSecuritycurrencyAndDate(currencypair.getIdSecuritycurrency(), closeDate)
        .map(Historyquote::getClose).orElse(null);
  }

  @Override
  protected Currencypair afterFullLoad(final Currencypair currencypair) throws Exception {
    final int maxFillDays = globalparametersService.getMaxFillDaysCurrency();
    currencypair.getHistoryquoteList().sort((h1, h2) -> h1.getDate().compareTo(h2.getDate()));
    return currencyFillEmptyDaysInHistoryquote(currencypair, maxFillDays);
  }

  /**
   * Fills missing daily historical quotes for a given currency pair.
   * <p>
   * This method iterates through the existing historical quotes of the currency pair to identify gaps (missing days).
   * <ul>
   * <li>If a gap is larger than {@code maxFillDays}, it first attempts to fetch the missing data from an external data
   * provider. If the provider successfully returns data, the new quotes are integrated, and the process continues,
   * potentially re-evaluating the newly filled section for smaller remaining gaps (like holidays). If the provider does
   * not return data for the large gap, the gap is then filled by repeating the closing price of the day immediately
   * preceding the gap.</li>
   * <li>If a gap is smaller than or equal to {@code maxFillDays} but greater than one day (indicating missing
   * weekend/holiday data), it fills these missing days by repeating the closing price of the day immediately preceding
   * the gap.</li>
   * </ul>
   * The history quotes list within the {@code currencypair} object is expected to be sorted by date in ascending order
   * before calling this method, and it will be re-sorted if new data is fetched from a provider.
   *
   * @param currencypair The {@link Currencypair} entity whose historical data needs to be checked and filled. Its
   *                     {@code historyquoteList} will be modified directly if gaps are filled.
   * @param maxFillDays  The maximum number of consecutive missing days that should be filled by repeating the previous
   *                     day's closing price without attempting to fetch from a data provider. For gaps larger than
   *                     this, a data provider fetch is attempted first.
   * @return The {@link Currencypair} entity, potentially updated with filled historical quotes.
   */
  private Currencypair currencyFillEmptyDaysInHistoryquote(Currencypair currencypair, int maxFillDays) {
    if (currencypair.getHistoryquoteList() != null) {
      for (int i = currencypair.getHistoryquoteList().size() - 1; i >= 1; i--) {
        final Historyquote dayBeforHoleHistoryquote = currencypair.getHistoryquoteList().get(i - 1);
        final Historyquote dayAfterHoleHistoryquote = currencypair.getHistoryquoteList().get(i);
        final long datediff = ChronoUnit.DAYS.between(dayBeforHoleHistoryquote.getDate(),
            dayAfterHoleHistoryquote.getDate());

        if (datediff > maxFillDays) {
          // Try to get the missing dates from data provider
          int sizeBefore = currencypair.getHistoryquoteList().size();
          LocalDate fromDate = dayBeforHoleHistoryquote.getDate().plusDays(1);
          LocalDate toDate = dayAfterHoleHistoryquote.getDate().plusDays(-1);
          log.info("Difference: {} for currency pair {}/{}, Date: {} to {}", datediff, currencypair.getFromCurrency(),
              currencypair.getToCurrency(), fromDate, toDate);
          currencypair = historyquoteThruConnector.createHistoryQuotesAndSave(currencypairJpaRepository, currencypair,
              fromDate, toDate);

          int sizeAfter = currencypair.getHistoryquoteList().size();
          if (sizeAfter > sizeBefore) {
            // Some history quotes were added. Now, maybe some holidays still missing ->
            // check again
            currencypair.sortHistoryquoteASC();
            i += sizeAfter - sizeBefore + 1;
            continue;
          } else {
            // Fix the missing with day before the missing
            historyquoteJpaRepository.fillMissingPeriodWithHistoryquotes(dayBeforHoleHistoryquote,
                dayAfterHoleHistoryquote);
          }
        } else if (datediff > 1 && datediff <= maxFillDays) {
          historyquoteJpaRepository.fillMissingPeriodWithHistoryquotes(dayBeforHoleHistoryquote,
              dayAfterHoleHistoryquote);
        }
      }
    }
    return currencypair;
  }

  @Override
  public String getDataProviderResponseForUser(final Integer idSecuritycurrency, final boolean isIntraday) {
    ConnectorData<Currencypair> ct = getConnectorData(idSecuritycurrency, isIntraday, currencypairJpaRepository);
    return ct.feedConnector
        .getContentOfPageRequest(isIntraday ? ct.feedConnector.getCurrencypairIntradayDownloadLink(ct.securitycurrency)
            : ct.feedConnector.getCurrencypairHistoricalDownloadLink(ct.securitycurrency));
  }

  @Override
  public String getDataProviderLinkForUser(final Integer idSecuritycurrency, final boolean isIntraday) {
    ConnectorData<Currencypair> ct = getConnectorData(idSecuritycurrency, isIntraday, currencypairJpaRepository);
    return isIntraday ? intradayThruConnector.createDownloadLink(ct.securitycurrency, ct.feedConnector)
        : historyquoteThruConnector.createDownloadLink(ct.securitycurrency, ct.feedConnector);
  }

  @Override
  public List<Currencypair> tryUpToDateHistoricalDataWhenRetryHistoryLoadGreaterThan0(Integer idTenant,
      Integer idWatchlist) {
    return historyquoteThruConnector.fillHistoryquoteForSecuritiesCurrencies(currencypairJpaRepository
        .findWithConnectorByIdTenantAndIdWatchlistWhenRetryHistoryGreaterThan0(idTenant, idWatchlist), LocalDate.now());
  }

  @Override
  public List<Historyquote> getHistoryQuote(final Currencypair currencypair, final LocalDate fromDate,
      final LocalDate toDate, final IFeedConnector feedConector) throws Exception {
    return feedConector.getEodCurrencyHistory(currencypair, fromDate, toDate);
  }

  @Override
  @Transactional(propagation = Propagation.REQUIRES_NEW)
  @Modifying
  public Currencypair catchUpSecurityCurrencypairHisotry(Currencypair currencypair, final LocalDate fromDate,
      final LocalDate toDate) {
    currencypair = currencypairJpaRepository.findByIdSecuritycurrency(currencypair.getIdSecuritycurrency());
    return historyquoteThruConnector.createHistoryQuotesAndSave(currencypairJpaRepository, currencypair, fromDate,
        toDate);
  }

  @Override
  public List<SecurityCurrencyMaxHistoryquoteData<Currencypair>> getMaxHistoryquoteResult(final short maxHistoryRetry,
      BaseHistoryquoteThru<Currencypair> baseHistoryquoteThru, List<Integer> idsStockexchange) {
    return this.currencypairJpaRepository.getMaxHistoryquote(maxHistoryRetry);
  }

  @Override
  public List<SecurityCurrencyMaxHistoryquoteData<Currencypair>> findGTNetFallbackBandInstruments(short connectorCap,
      short absoluteCap) {
    return currencypairJpaRepository.findRetryExhaustedGTNetEnabled(connectorCap, absoluteCap);
  }

  @Override
  protected boolean isListingChanged(Currencypair changed, Currencypair existing) {
    return !(Objects.equals(changed.getFromCurrency(), existing.getFromCurrency())
        && Objects.equals(changed.getToCurrency(), existing.getToCurrency()));
  }

  @Override
  protected boolean historyNeedToBeReloaded(final Currencypair securityCurrencyChanged,
      final Currencypair securitycurreny2) {
    return !(Objects.equals(securityCurrencyChanged.getIdConnectorHistory(), securitycurreny2.getIdConnectorHistory())
        && ObjectUtils.nullSafeEquals(securityCurrencyChanged.getUrlHistoryExtend(),
            securitycurreny2.getUrlHistoryExtend())
        && securityCurrencyChanged.getFromCurrency().equals(securitycurreny2.getFromCurrency())
        && securityCurrencyChanged.getToCurrency().equals(securitycurreny2.getToCurrency()));
  }

  @Override
  @Transactional
  public Currencypair findOrCreateCurrencypairByFromAndToCurrency(final String fromCurrency, final String toCurrency,
      boolean loadAsync) {
    Currencypair currencypair = currencypairJpaRepository.findByFromCurrencyAndToCurrency(fromCurrency, toCurrency);
    if (currencypair == null) {
      currencypair = createNonExistingCurrencypair(fromCurrency, toCurrency, loadAsync);
    }
    return currencypair;
  }

  @Override
  @Transactional
  public Currencypair findOrCreateCurrencypairByFromAndToCurrency(List<Currencypair> currencypairs,
      final String fromCurrency, final String toCurrency) {
    Optional<Currencypair> currencypairOpt = currencypairs.stream()
        .filter(currencypair -> currencypair.getFromCurrency().equals(fromCurrency)
            && currencypair.getToCurrency().equals(toCurrency))
        .findFirst();
    if (currencypairOpt.isPresent()) {
      return currencypairOpt.get();
    } else {
      return createNonExistingCurrencypair(fromCurrency, toCurrency, true);
    }
  }

  @Override
  public Currencypair createNonExistingCurrencypair(String fromCurrency, String toCurrency, boolean loadAsync) {

    if (fromCurrency.equals(toCurrency)) {
      throw new IllegalArgumentException("Cannot create currency pair with identical currencies: " + fromCurrency);
    }

    Currencypair currencypairNew = new Currencypair(fromCurrency, toCurrency);

    if (currencypairNew.getIsCryptocurrency()) {
      currencypairNew.setIdConnectorIntra(globalparametersJpaRepository
          .getReferenceById(GlobalParamKeyDefault.GLOB_KEY_CRYPTOCURRENCY_INTRA_CONNECTOR).getPropertyString());
      currencypairNew.setIdConnectorHistory(globalparametersJpaRepository
          .getReferenceById(GlobalParamKeyDefault.GLOB_KEY_CRYPTOCURRENCY_HISTORY_CONNECTOR).getPropertyString());
    } else {
      currencypairNew.setIdConnectorIntra(globalparametersJpaRepository
          .getReferenceById(GlobalParamKeyDefault.GLOB_KEY_CURRENCY_INTRA_CONNECTOR).getPropertyString());
      currencypairNew.setIdConnectorHistory(globalparametersJpaRepository
          .getReferenceById(GlobalParamKeyDefault.GLOB_KEY_CURRENCY_HISTORY_CONNECTOR).getPropertyString());
    }
    CurrencypairLookupData lookupData = new CurrencypairLookupData(fromCurrency, toCurrency, List.of());
    currencypairNew.setUrlHistoryExtend(
        deriveUrlExtension(currencypairNew.getIdConnectorHistory(), lookupData, FeedSupport.FS_HISTORY));
    currencypairNew
        .setUrlIntraExtend(deriveUrlExtension(currencypairNew.getIdConnectorIntra(), lookupData, FeedSupport.FS_INTRA));
    Currencypair currencypair = currencypairJpaRepository.save(currencypairNew);
    log.info("Create non existing currencypair from {}, to {}", fromCurrency, toCurrency);
    if (loadAsync) {
      securityServiceAsyncExectuion.asyncLoadHistoryIntraData(this, currencypairNew, false,
          globalparametersService.getMaxIntraRetry(),
          globalparametersService.getSecurityCurrencyIntradayUpdateTimeout());
    } else {
      currencypair = fillEmptyCurrencypair(currencypair);
    }

    return currencypair;
  }

  /**
   * The URL extension the default connector needs for a pair that is created without a user, e.g. CoinMarketCap for a
   * cryptocurrency.
   *
   * @return the extension, or null when the connector needs or knows none
   */
  private String deriveUrlExtension(String idConnector, CurrencypairLookupData lookupData, FeedSupport feedSupport) {
    IFeedConnector connector = ConnectorHelper.getConnectorByConnectorId(feedConnectorbeans, idConnector, feedSupport);
    return connector == null ? null : connector.deriveCurrencyUrlExtension(lookupData, feedSupport).orElse(null);
  }

  public Currencypair fillEmptyCurrencypair(Currencypair currencypair) {
    currencypair = historyquoteThruConnector.createHistoryQuotesAndSave(currencypairJpaRepository, currencypair, null,
        null);
    currencieyFillEmptyDaysInHistoryquote(currencypair);
    updateLastPrice(currencypair);
    return currencypair;
  }

  @Override
  public void createTaskDataChangeOfEmptyHistoryqoute() {
    List<Integer> ids = currencypairJpaRepository.getAllIdOfEmptyHistorqute();
    for (int i = 0; i < ids.size(); i++) {
      taskDataChangeJpaRepository.save(
          new TaskDataChange(TaskTypeExtended.LOAD_EMPTY_CURRENCYPAIR_HISTORYQUOTES, TaskDataExecPriority.PRIO_VERY_LOW,
              LocalDateTime.now().plusMinutes(i), ids.get(i), Currencypair.class.getSimpleName()));
    }
  }

  @Override
  public void updateIntraSecurityCurrency(final Currencypair securitycurrency, final IFeedConnector feedConnector)
      throws Exception {
    feedConnector.updateCurrencyPairLastPrice(securitycurrency);
  }

  @Override
  public List<Currencypair> updateIntraSecurityCurrencies(final List<Currencypair> currencypairs,
      final IFeedConnector feedConnector) throws Exception {
    return feedConnector.updateCurrencyPairsLastPrice(currencypairs);
  }

  @Override
  public SecurityCurrencypairJpaRepository<Currencypair> getJpaRepository() {
    return currencypairJpaRepository;
  }

  @Override
  public void calculatePositionClose(final CashaccountPositionSummary cashaccountPositionSummary, final Double price) {
    // precisionMC rather than a hard-coded 2, which was wrong for a main currency with a different number of decimals,
    // JPY at none and the crypto currencies at more. Every other main currency amount already rounds this way.
    cashaccountPositionSummary.gainLossCurrencyMC = DataHelper
        .round(cashaccountPositionSummary.balanceCurrencyTransaction * price
            - cashaccountPositionSummary.balanceCurrencyTransactionMC, cashaccountPositionSummary.precisionMC);
  }

  @Override
  public void updateAllLastPrices() {
    updateLastPriceByList(
        currencypairJpaRepository.findByRetryIntraLoadLessThan(globalparametersService.getMaxIntraRetry()), true);

  }

  @Override
  public Currencypair updateLastPrice(final Currencypair currencypair) {
    final List<Currencypair> currencypairs = Arrays.asList(currencypair);
    intradayThruConnector.updateLastPriceOfSecuritycurrency(currencypairs, false);
    return currencypairs.getFirst();
  }

  @Override
  public List<Currencypair> updateLastPriceByList(final List<Currencypair> currencypairs) {
    return updateLastPriceByList(currencypairs, false);
  }

  private List<Currencypair> updateLastPriceByList(final List<Currencypair> currencypairs, boolean singleThread) {
    return intradayThruConnector.updateLastPriceOfSecuritycurrency(currencypairs, singleThread);
  }

  @Override
  public void calcGainLossBasedOnDateOrNewestPrice(
      final List<CashaccountPositionSummary> securitycurrencyPositionSummary, final LocalDate untilDate) {
    super.calcGainLossBasedOnDateOrNewestPrice(securitycurrencyPositionSummary, this, untilDate);

  }

  @Override
  public List<Currencypair> tryUpToDateIntraDataWhenRetryIntraLoadGreaterThan0(Integer idTenant, Integer idWatchlist) {
    return intradayThruConnector.updateLastPriceOfSecuritycurrency(
        currencypairJpaRepository.findByIdTenantAndIdWatchlistWhenRetryIntraThan0(idTenant, idWatchlist), (short) -1,
        false);
  }

  @Override
  public List<Currencypair> searchByCriteria(final SecuritycurrencySearch securitycurrencySearch) {
    return searchBuilderWithExclusion(null, null, securitycurrencySearch);
  }

  @Override
  public List<Currencypair> searchBuilderWithExclusion(final Integer idWatchlist, final Integer idCorrelationSet,
      final SecuritycurrencySearch securitycurrencySearch) {
    if (!securitycurrencySearch.getAdvancedCriteria().isEmpty()) {
      // User-defined fields and indicators belong to securities; a currency pair never satisfies them.
      return Collections.emptyList();
    }
    return (securitycurrencySearch.getIdConnectorHistory() != null
        || securitycurrencySearch.getIdConnectorIntra() != null
        || securitycurrencySearch.getAssetclassType() == AssetclassType.CURRENCY_PAIR
        || (securitycurrencySearch.getAssetclassType() == null && securitycurrencySearch.getName() != null)
            && securitycurrencySearch.getIsin() == null)
                ? currencypairJpaRepository
                    .findAll(new CurrencyPairSearchBuilder(idWatchlist, idCorrelationSet, securitycurrencySearch))
                : Collections.emptyList();
  }

//  @Override
//  public double getCurrencyExchangeRate(final String fromCurrency, final String toCurrency,
//      final Map<String, Currencypair> currencypairMap) {
//    double currencyExchangeRate = 1.0;
//    if (!fromCurrency.equals(toCurrency)) {
//      Currencypair currencypair = currencypairMap.computeIfAbsent(fromCurrency,
//          fc -> currencypairJpaRepository.findOrCreateCurrencypairByFromAndToCurrency(fc, toCurrency, true));
//      currencyExchangeRate = currencypair.getSLast();
//    }
//    return currencyExchangeRate;
//  }

  @Override
  public CrossRateResponse getCurrencypairForCrossRate(CrossRateRequest crossRateRequest) {
    List<Currencypair> currencypairsMissing = new ArrayList<>();
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    Tenant tenant = tenantJpaRepository.getReferenceById(user.getIdTenant());
    String mainCurrencyTenant = tenant.getCurrency();

    CrossRateResponse crossRateResponse = new CrossRateResponse(mainCurrencyTenant);

    if (crossRateRequest.needNewCurrencypair(mainCurrencyTenant)) {
      List<Currencypair> currencypairList = currencypairJpaRepository.findAll();
      Map<String, Map<String, Currencypair>> fromCurrencyMap = currencypairList.stream().collect(Collectors.groupingBy(
          Currencypair::getFromCurrency, Collectors.toMap(Currencypair::getToCurrency, Function.identity())));
      Map<String, Map<String, Currencypair>> toCurrencyMap = currencypairList.stream().collect(Collectors.groupingBy(
          Currencypair::getToCurrency, Collectors.toMap(Currencypair::getFromCurrency, Function.identity())));

      for (String sc : crossRateRequest.securityCurrencyList) {
        if (sc.equals(mainCurrencyTenant)) {
          continue;
        }
        List<Currencypair> foundList = crossRateRequest.getExistingCurrencies().stream()
            .filter(cp -> cp.getFromCurrency().equals(sc) || cp.getToCurrency().equals(sc))
            .collect(Collectors.toList());
        if (foundList.isEmpty()) {
          // List does not contain in from an to the security currency
          Map<String, Currencypair> foundFromCurrenciesMap = fromCurrencyMap.get(mainCurrencyTenant);
          if (foundFromCurrenciesMap != null) {
            Currencypair foundExactCurrencypair = foundFromCurrenciesMap.get(sc);
            if (foundExactCurrencypair == null) {
              // Check reverse
              Map<String, Currencypair> foundToCurrenciesMap = toCurrencyMap.get(mainCurrencyTenant);
              if (foundToCurrenciesMap != null) {
                foundExactCurrencypair = foundToCurrenciesMap.get(sc);
              }
            }
            if (foundExactCurrencypair == null) {
              currencypairsMissing.add(findOrCreateCurrencypairByFromAndToCurrency(mainCurrencyTenant, sc, false));
            } else {
              currencypairsMissing.add(foundExactCurrencypair);
            }
          }
        }
      }
    }
    currencypairsMissing
        .forEach(currencypair -> crossRateResponse.currenciesAndClosePrice.add(new CurrenciesAndClosePrice(currencypair,
            historyquoteJpaRepository.getHistoryquoteDateClose(currencypair.getIdSecuritycurrency()))));
    return crossRateResponse;
  }

  @Override
  public List<Historyquote> fillGap(Currencypair securitycurrency) {
    return Collections.emptyList();
  }

  @Override
  public HistoryquoteJpaRepository getHistoryquoteJpaRepository() {
    return historyquoteJpaRepository;
  }

  @Override
  @Transactional
  public void resetRetryCountersByConnector(String connectorId) {
    currencypairJpaRepository.resetRetryHistoryByConnector(connectorId);
    currencypairJpaRepository.resetRetryIntraByConnector(connectorId);
  }

  @Override
  @SuppressWarnings("unchecked")
  public List<Currencypair> findByCurrencyTuples(List<String[]> currencyPairs) {
    if (currencyPairs == null || currencyPairs.isEmpty()) {
      return Collections.emptyList();
    }

    // Build dynamic SQL with tuple IN clause: WHERE (from_currency, to_currency) IN (('EUR','USD'), ('CHF','EUR'), ...)
    StringBuilder sql = new StringBuilder();
    sql.append("SELECT * FROM currencypair c ");
    sql.append("JOIN securitycurrency sc ON c.id_securitycurrency = sc.id_securitycurrency ");
    sql.append("WHERE (c.from_currency, c.to_currency) IN (");

    List<Object> params = new ArrayList<>();
    for (int i = 0; i < currencyPairs.size(); i++) {
      if (i > 0) {
        sql.append(", ");
      }
      sql.append("(?, ?)");
      params.add(currencyPairs.get(i)[0]); // fromCurrency
      params.add(currencyPairs.get(i)[1]); // toCurrency
    }
    sql.append(")");

    var query = entityManager.createNativeQuery(sql.toString(), Currencypair.class);
    for (int i = 0; i < params.size(); i++) {
      query.setParameter(i + 1, params.get(i));
    }

    return query.getResultList();
  }

  @Override
  @Transactional
  @Modifying
  public List<Currencypair> batchUpdateGTNetExchange(List<Currencypair> currencypairs) {
    final User user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
    final List<Currencypair> updatedCurrencypairs = new ArrayList<>();
    final List<GenericConnectorDef> notAllowed = genericConnectorDefJpaRepository.findByGtNetSendAllowedFalse();
    final LocalDateTime now = LocalDateTime.now();
    for (Currencypair currencypair : currencypairs) {
      Currencypair existing = currencypairJpaRepository.findById(currencypair.getIdSecuritycurrency()).orElse(null);
      if (existing == null) {
        continue;
      }
      if (!UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, existing)) {
        throw new SecurityException(BaseConstants.LIMIT_SECURITY_BREACH);
      }
      existing.setGtNetLastpriceRecv(currencypair.isGtNetLastpriceRecv());
      existing.setGtNetHistoricalRecv(currencypair.isGtNetHistoricalRecv());
      existing.setGtNetLastpriceSend(currencypair.isGtNetLastpriceSend());
      existing.setGtNetHistoricalSend(currencypair.isGtNetHistoricalSend());
      checkGtNetSendAllowed(existing, notAllowed);
      existing.setGtNetLastModifiedTime(now);
      updatedCurrencypairs.add(currencypairJpaRepository.save(existing));
    }
    return updatedCurrencypairs;
  }

}
