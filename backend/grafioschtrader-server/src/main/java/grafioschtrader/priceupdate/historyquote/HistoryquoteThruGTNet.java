package grafioschtrader.priceupdate.historyquote;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.MessageSource;

import grafiosch.repository.GlobalparametersJpaRepository;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.gtnet.m2m.model.HistoryquoteRecordDTO;
import grafioschtrader.gtnet.m2m.model.InstrumentHistoryquoteDTO;
import grafioschtrader.reportviews.SecuritycurrencyPositionSummary;
import grafioschtrader.reportviews.historyquotequality.HistoryquoteQualityGrouped;
import grafioschtrader.reportviews.historyquotequality.HistoryquoteQualityHead;
import grafioschtrader.repository.ISecuritycurrencyService;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecurityServiceAsyncExectuion;
import grafioschtrader.repository.SecuritycurrencyService;
import grafioschtrader.service.GTNetHistoryquoteService;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.service.HistoryquoteExchangeResult;

/**
 * Decorator that integrates GTNet historical price exchange with connector-based loading.
 *
 * This class wraps a HistoryquoteThruConnector and intercepts calls to first query GTNet servers for historical data,
 * then falls back to connectors for unfilled instruments, and finally pushes connector-fetched data back to interested
 * GTNet suppliers.
 *
 * Flow:
 * <ol>
 * <li>Query PUSH_OPEN GTNet servers (prioritized, randomized)</li>
 * <li>Query OPEN GTNet servers for remaining unfilled instruments</li>
 * <li>Connector fallback for remaining instruments, and for the newest days no peer had yet</li>
 * <li>Push connector-fetched data back to suppliers that expressed "want to receive"</li>
 * </ol>
 *
 * @param <S> Security or Currencypair
 */
public class HistoryquoteThruGTNet<S extends Securitycurrency<S>> implements IHistoryquoteLoad<S> {

  private static final Logger log = LoggerFactory.getLogger(HistoryquoteThruGTNet.class);

  private final HistoryquoteThruConnector<S> connectorThru;
  private final GTNetHistoryquoteService gtNetHistoryquoteService;
  private final GlobalparametersJpaRepository globalparametersJpaRepository;
  private final GlobalparametersService globalparametersService;
  private final ISecuritycurrencyService<S> securitycurrencyService;

  public HistoryquoteThruGTNet(HistoryquoteThruConnector<S> connectorThru,
      GTNetHistoryquoteService gtNetHistoryquoteService, GlobalparametersJpaRepository globalparametersJpaRepository,
      GlobalparametersService globalparametersService, ISecuritycurrencyService<S> securitycurrencyService) {
    this.connectorThru = connectorThru;
    this.gtNetHistoryquoteService = gtNetHistoryquoteService;
    this.globalparametersJpaRepository = globalparametersJpaRepository;
    this.globalparametersService = globalparametersService;
    this.securitycurrencyService = securitycurrencyService;
  }

  @Override
  public List<S> catchAllUpSecuritycurrencyHistoryquote(List<Integer> idsStockexchange) {
    // 1. Connector-first: instruments whose pause after exhausted retries is over, then the cold start of instruments
    // with no historyquotes that still have retries left. The latter ensures the user can verify their connector
    // configuration before GTNet is involved.
    List<S> catchUp = new ArrayList<>(connectorThru.retryAfterPause(idsStockexchange));
    catchUp.addAll(connectorThru.fillEmptyHistoryquote(idsStockexchange));

    // 2. GTNet-only fallback: instruments whose connector retry counter has reached gt.history.retry
    // but is still below gt.history.retry + gt.gtnet.quote.retry, and whose owner has opted in via
    // gtNetHistoricalRecv. Includes both empty-history and partial-history instruments — without this
    // step, those entries are dropped from the partial-fill named query and stuck forever.
    if (globalparametersJpaRepository.isGNetOperational()) {
      catchUp.addAll(gtNetFallbackForExhaustedConnectors(idsStockexchange));
    }

    // Determine if this is an exchange-specific update (allows 1-day updates after exchange close)
    final boolean isExchangeSpecificUpdate = idsStockexchange != null && !idsStockexchange.isEmpty();

    // 3. Partial-fill path with GTNet integration for instruments that already have some history.
    HistoryquoteThruConnector.PartialFillData<S> partialFillData = connectorThru.getPartialFillData(idsStockexchange);
    catchUp.addAll(this.fillHistoryquoteForSecuritiesCurrencies(partialFillData.getHistorySecurityCurrencyList(),
        partialFillData.getCurrentDate(), isExchangeSpecificUpdate));

    return catchUp;
  }

  /**
   * GTNet-only fallback for instruments whose connector retries are exhausted (retryHistoryLoad >= gt.history.retry)
   * but who still have GTNet retries left (< gt.history.retry + gt.gtnet.quote.retry). Each instrument either gets
   * fresh data from GTNet (counter capped down to gt.history.retry, preserving the connector-failure signal) or has its
   * counter incremented by 1 toward the absolute exhaustion cap. An instrument that already has the newest day, for
   * example through the push of a peer, is left alone.
   *
   * @param idsStockexchange list of stock exchange IDs to filter by (null or empty = all instruments)
   */
  private List<S> gtNetFallbackForExhaustedConnectors(List<Integer> idsStockexchange) {
    Instant now = Instant.now();
    short connectorCap = globalparametersService.getMaxHistoryRetry();
    short absoluteCap = (short) (connectorCap + globalparametersService.getGTNetQuoteRetry());
    List<SecurityCurrencyMaxHistoryquoteData<S>> exhausted = securitycurrencyService
        .findGTNetFallbackBandInstruments(connectorCap, absoluteCap).stream()
        .filter(data -> HistoryquoteThruConnector.isOnExchange(data.getSecurityCurrency(), idsStockexchange)
            && !LatestEodDate.isReached(data, now))
        .toList();
    if (exhausted.isEmpty()) {
      return new ArrayList<>();
    }
    log.info("GTNet fallback: {} instruments in the GTNet-only retry band [{}, {})", exhausted.size(), connectorCap,
        absoluteCap);

    LocalDate currentDate = LocalDate.now();
    HistoryquoteExchangeResult<S> gtNetResult = gtNetHistoryquoteService.requestHistoryquotesFromBaseThru(exhausted,
        currentDate);

    List<S> saved = saveGTNetFilledData(gtNetResult, currentDate).saved();

    // Bump the retry counter for the instruments GTNet did NOT serve (capped at absoluteCap).
    incrementRetryForUnfilledFallback(gtNetResult.getRemainingForConnector(), absoluteCap);

    return saved;
  }

  private void incrementRetryForUnfilledFallback(List<SecurityCurrencyMaxHistoryquoteData<S>> unfilled,
      short absoluteCap) {
    for (SecurityCurrencyMaxHistoryquoteData<S> data : unfilled) {
      S instrument = data.getSecurityCurrency();
      short next = (short) Math.min((int) instrument.getRetryHistoryLoad() + 1, (int) absoluteCap);
      if (next != instrument.getRetryHistoryLoad()) {
        instrument.setRetryHistoryLoad(next);
        securitycurrencyService.getJpaRepository().save(instrument);
      }
    }
  }

  @Override
  public <U extends SecuritycurrencyPositionSummary<S>> void reloadAsyncFullHistoryquote(
      SecurityServiceAsyncExectuion<S, U> securityServiceAsyncExectuion,
      SecuritycurrencyService<S, U> securitycurrencyService, S securitycurrency) {
    connectorThru.reloadAsyncFullHistoryquote(securityServiceAsyncExectuion, securitycurrencyService, securitycurrency);
  }

  @Override
  public S createHistoryQuotesAndSave(ISecuritycurrencyService<S> securitycurrencyService, S securitycurrency,
      LocalDate fromDate, LocalDate toDate) {
    return connectorThru.createHistoryQuotesAndSave(securitycurrencyService, securitycurrency, fromDate, toDate);
  }

  @Override
  public String getSecuritycurrencyHistoricalDownloadLinkAsUrlStr(S securitycurrency) {
    return connectorThru.getSecuritycurrencyHistoricalDownloadLinkAsUrlStr(securitycurrency);
  }

  @Override
  public String createDownloadLink(S securitycurrency, IFeedConnector feedConnector) {
    return connectorThru.createDownloadLink(securitycurrency, feedConnector);
  }

  @Override
  public HistoryquoteQualityHead getHistoryquoteQualityHead(HistoryquoteQualityGrouped groupedBy,
      SecurityJpaRepository securityJpaRepository, MessageSource messages) {
    return connectorThru.getHistoryquoteQualityHead(groupedBy, securityJpaRepository, messages);
  }

  /**
   * Fills historical quotes for securities/currencies with GTNet integration. Uses global update mode (requires 2+ days
   * difference).
   */
  @Override
  public List<S> fillHistoryquoteForSecuritiesCurrencies(
      List<SecurityCurrencyMaxHistoryquoteData<S>> historySecurityCurrencyList, LocalDate currentDate) {
    return fillHistoryquoteForSecuritiesCurrencies(historySecurityCurrencyList, currentDate, false);
  }

  /**
   * Fills historical quotes for securities/currencies with GTNet integration.
   *
   * Flow: 1. Query GTNet servers for instruments with gtNetHistoricalRecv enabled 2. Save GTNet-filled data through
   * proper connector save flow 3. Fall back to connectors for unfilled and non-GTNet instruments 4. Push
   * connector-fetched data back to interested GTNet suppliers
   *
   * @param historySecurityCurrencyList list of securities/currencies with their maximum historical quote dates
   * @param currentDate                 current calendar for determining the update range
   * @param isExchangeSpecificUpdate    true for exchange-specific updates (requires 1+ day difference), false for
   *                                    global daily updates (requires 2+ days difference)
   * @return list of updated securities or currency pairs
   */
  @Override
  public List<S> fillHistoryquoteForSecuritiesCurrencies(
      List<SecurityCurrencyMaxHistoryquoteData<S>> historySecurityCurrencyList, LocalDate currentDate,
      boolean isExchangeSpecificUpdate) {

    if (!globalparametersJpaRepository.isGNetOperational() || historySecurityCurrencyList.isEmpty()) {
      // GTNet disabled or without an own entry - pass through to connector with correct flag
      return connectorThru.fillHistoryquoteForSecuritiesCurrencies(historySecurityCurrencyList, currentDate,
          isExchangeSpecificUpdate);
    }

    log.info("Starting GTNet-integrated historyquote load for {} instruments", historySecurityCurrencyList.size());

    // 1. Query GTNet first (returns data WITHOUT storing)
    HistoryquoteExchangeResult<S> gtNetResult = gtNetHistoryquoteService
        .requestHistoryquotesFromBaseThru(historySecurityCurrencyList, currentDate);

    // 2. Save GTNet-filled data through proper flow
    SavedPeerQuotes<S> peerQuotes = saveGTNetFilledData(gtNetResult, currentDate);

    // 3. Connector fallback with correct flag: what no peer had at all, and the days missing after the peer data
    List<SecurityCurrencyMaxHistoryquoteData<S>> forConnector = new ArrayList<>(gtNetResult.getRemainingForConnector());
    forConnector.addAll(peerQuotes.incomplete());
    List<S> connectorCatchUp = connectorThru.fillHistoryquoteForSecuritiesCurrencies(forConnector, currentDate,
        isExchangeSpecificUpdate);

    // 4. Push connector-fetched data back to interested suppliers
    if (gtNetResult.hasWantToReceive() && !connectorCatchUp.isEmpty()) {
      gtNetHistoryquoteService.pushConnectorDataToGTNet(connectorCatchUp, gtNetResult.getWantToReceiveMap());
    }

    // Combine results: GTNet-filled + connector-filled
    Map<Integer, S> allCatchUp = new LinkedHashMap<>();
    peerQuotes.saved().forEach(s -> allCatchUp.put(s.getIdSecuritycurrency(), s));
    connectorCatchUp.forEach(s -> allCatchUp.put(s.getIdSecuritycurrency(), s));

    log.info(
        "GTNet-integrated historyquote load complete: {} GTNet filled, {} of them not up to the newest day, {} connector filled",
        peerQuotes.saved().size(), peerQuotes.incomplete().size(), connectorCatchUp.size());

    return new ArrayList<>(allCatchUp.values());
  }

  /**
   * Outcome of storing the prices of peers.
   *
   * @param saved      the instruments that received prices
   * @param incomplete the instruments that still lack the newest day, each with the date of its last stored price
   */
  private record SavedPeerQuotes<S extends Securitycurrency<S>>(List<S> saved,
      List<SecurityCurrencyMaxHistoryquoteData<S>> incomplete) {
  }

  /**
   * Saves GTNet-filled historyquote data via the connector's "preserve retry" save flow. The retry counter is capped at
   * gt.history.retry on success rather than reset to zero — GTNet success must not erase the connector-failure signal
   * that monitoring depends on. Instruments whose counter is already below the cap are unaffected.
   *
   * @param gtNetResult the result from GTNet exchange containing filled instruments and their data
   * @param currentDate the target end date for historyquote loading
   * @return the saved instruments and those the connector still has to complete
   */
  private SavedPeerQuotes<S> saveGTNetFilledData(HistoryquoteExchangeResult<S> gtNetResult, LocalDate currentDate) {
    SavedPeerQuotes<S> result = new SavedPeerQuotes<S>(new ArrayList<>(), new ArrayList<>());
    short connectorCap = globalparametersService.getMaxHistoryRetry();
    Instant now = Instant.now();

    for (SecurityCurrencyMaxHistoryquoteData<S> filled : gtNetResult.getFilledByGTNet()) {
      SecurityCurrencyMaxHistoryquoteData<S> afterSave = filled;
      try {
        afterSave = saveReceivedQuotes(filled, gtNetResult.getReceivedDataFor(filled.getSecurityCurrency()),
            currentDate, connectorCap);
        if (afterSave != filled) {
          result.saved().add(afterSave.getSecurityCurrency());
        }
      } catch (Exception e) {
        log.warn("Failed to save GTNet historyquotes for {}: {}", filled.getSecurityCurrency().getIdSecuritycurrency(),
            e.getMessage());
      }
      if (!LatestEodDate.isReached(afterSave, now)) {
        result.incomplete().add(afterSave);
      }
    }
    return result;
  }

  /**
   * Stores the received prices of one instrument as far as they are accepted for it.
   *
   * @return the saved instrument with the date of its last price, or {@code filled} itself when nothing was stored
   */
  private SecurityCurrencyMaxHistoryquoteData<S> saveReceivedQuotes(SecurityCurrencyMaxHistoryquoteData<S> filled,
      InstrumentHistoryquoteDTO received, LocalDate currentDate, short connectorCap) {
    S securitycurrency = filled.getSecurityCurrency();
    List<Historyquote> historyquotes = securitycurrencyService.acceptPeerHistoryquotes(securitycurrency,
        convertToHistoryquotes(received.getRecords(), securitycurrency.getIdSecuritycurrency()));
    if (historyquotes.isEmpty()) {
      return filled;
    }
    LocalDate fromDate = filled.getDate() != null ? filled.getDate().plusDays(1) : null;
    LocalDate newest = historyquotes.stream().map(Historyquote::getDate).max(LocalDate::compareTo).orElseThrow();
    // Save while preserving the connector-failure signal (counter capped at gt.history.retry, never reset to 0).
    S saved = connectorThru.savePrefetchedHistoryQuotesAsFallback(securitycurrencyService, securitycurrency,
        historyquotes, fromDate, currentDate, connectorCap);
    return new HistoryquoteThruConnector.InstrumentWithLastDate<>(saved, newest);
  }

  /**
   * Converts HistoryquoteRecordDTOs to Historyquote entities.
   */
  private List<Historyquote> convertToHistoryquotes(List<HistoryquoteRecordDTO> records, Integer idSecuritycurrency) {
    List<Historyquote> historyquotes = new ArrayList<>();
    for (HistoryquoteRecordDTO record : records) {
      if (record.getDate() != null && record.getClose() != null) {
        Historyquote hq = new Historyquote();
        hq.setIdSecuritycurrency(idSecuritycurrency);
        hq.setDate(record.getDate());
        hq.setOpen(record.getOpen());
        hq.setHigh(record.getHigh());
        hq.setLow(record.getLow());
        hq.setClose(record.getClose());
        hq.setVolume(record.getVolume());
        historyquotes.add(hq);
      }
    }
    return historyquotes;
  }

}
