package grafioschtrader.service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.entities.GNetSupplierDetail;
import grafiosch.gnet.GNetRequestBudgetService;
import grafiosch.gnet.GNetResponseResult;
import grafiosch.gnet.GNetResponseValidator;
import grafiosch.gnet.GNetTimeoutHelper;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.m2m.GNetMessageHelper;
import grafiosch.m2m.client.BaseDataClient;
import grafiosch.m2m.client.BaseDataClient.SendResult;
import grafiosch.repository.GNetExchangeLogJpaRepository;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GNetSupplierDetailJpaRepository;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.gtnet.GTNetExchangeKindType;
import grafioschtrader.gtnet.GTNetMessageCodeType;
import grafioschtrader.gtnet.handler.impl.historyquote.BaseHistoryquoteQueryStrategy;
import grafioschtrader.gtnet.m2m.model.HistoryquoteRecordDTO;
import grafioschtrader.gtnet.m2m.model.InstrumentHistoryquoteDTO;
import grafioschtrader.gtnet.model.msg.HistoryquoteExchangeMsg;
import grafioschtrader.priceupdate.historyquote.LatestEodDate;
import grafioschtrader.priceupdate.historyquote.SecurityCurrencyMaxHistoryquoteData;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.GTNetSupplierDetailHistJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import tools.jackson.databind.ObjectMapper;

/**
 * Service for orchestrating historical price exchange with GTNet providers.
 *
 * This service implements bidirectional consumer and supplier flows for historical price sharing:
 *
 * <h3>Consumer Side Flow (requesting data from remote servers)</h3>
 * <ol>
 * <li>Build request with instruments and date ranges (fromDate = most recent local data + 1 day)</li>
 * <li>Query push-open servers first (prioritized by consumerUsage)</li>
 * <li>Query open servers for remaining unfilled instruments</li>
 * <li>Hand the received data to HistoryquoteThruGTNet, which stores it in the local historyquote table</li>
 * <li>Track "want to receive" responses from suppliers</li>
 * <li>Push local historical data back to interested suppliers</li>
 * </ol>
 *
 * <h3>"Want to Receive" Mechanism</h3> When AC_OPEN suppliers cannot provide data but are configured to receive it,
 * they return "want to receive" markers with the date from which they need data. This consumer then pushes local
 * historical data back to those suppliers.
 *
 * @see GTNetLastpriceService for intraday price exchange
 * @see BaseGTNetExchangeService for shared supplier prioritization logic
 */
@Service
public class GTNetHistoryquoteService extends BaseGTNetExchangeService {

  private static final Logger log = LoggerFactory.getLogger(GTNetHistoryquoteService.class);

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  private GNetResponseValidator responseValidator;

  @Autowired
  private GNetSupplierDetailJpaRepository gnetSupplierDetailJpaRepository;

  @Autowired
  private GTNetSupplierDetailHistJpaRepository gtNetSupplierDetailHistJpaRepository;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private BaseDataClient baseDataClient;

  @Autowired
  private GNetRequestBudgetService gnetRequestBudgetService;

  @Autowired
  private GlobalparametersService globalparametersService;

  @Autowired
  private GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  private GTNetExchangeLogService gtNetExchangeLogService;

  @Autowired
  private GNetExchangeLogJpaRepository gnetExchangeLogJpaRepository;

  @Autowired
  private ObjectMapper objectMapper;

  /**
   * Main integration point for BaseHistoryquoteThru.
   *
   * This method filters the input list by gtNetHistoricalRecv flag, queries GTNet servers in priority order, and
   * returns a result indicating which instruments were filled and which need connector fallback. Also tracks "want to
   * receive" markers for later push-back of connector-fetched data.
   *
   * @param historySecurityCurrencyList the list of instruments from BaseHistoryquoteThru requiring updates
   * @param untilDate                   the target end date for historyquote loading
   * @param <S>                         Security or Currencypair
   * @return result containing unfilled instruments, filled instruments, and want-to-receive map
   */
  public <S extends Securitycurrency<S>> HistoryquoteExchangeResult<S> requestHistoryquotesFromBaseThru(
      List<SecurityCurrencyMaxHistoryquoteData<S>> historySecurityCurrencyList, LocalDate untilDate) {

    // Check GTNet enabled and set up with an own entry
    if (!globalparametersJpaRepository.isGNetOperational() || historySecurityCurrencyList.isEmpty()) {
      return HistoryquoteExchangeResult.passthrough(historySecurityCurrencyList);
    }

    // Get IDs with gtNetHistoricalRecv enabled
    Set<Integer> gtNetEnabledIds = getGtNetEnabledIds(historySecurityCurrencyList);
    if (gtNetEnabledIds.isEmpty()) {
      return HistoryquoteExchangeResult.passthrough(historySecurityCurrencyList);
    }

    // Build the exchange set with GTNet-enabled instruments
    HistoryquoteExchangeSet<S> exchangeSet = new HistoryquoteExchangeSet<>();
    // GTNet-enabled instruments without an exchange key (security without ISIN) cannot be exchanged, and for one that
    // already has the newest day no peer has anything to offer. Both must still reach the connector, or they would be
    // dropped from both paths.
    List<SecurityCurrencyMaxHistoryquoteData<S>> notExchangeable = new ArrayList<>();

    Instant now = Instant.now();
    for (SecurityCurrencyMaxHistoryquoteData<S> data : historySecurityCurrencyList) {
      S instrument = data.getSecurityCurrency();
      if (gtNetEnabledIds.contains(instrument.getIdSecuritycurrency())) {
        // Calculate fromDate: day after most recent historyquote
        LocalDate fromDate = calculateFromDate(data.getDate());
        LocalDate expected = LatestEodDate.expectedFor(instrument, now);
        LocalDate toDate = expected.isAfter(untilDate) ? expected : untilDate;
        if (LatestEodDate.isReached(data, now) || !exchangeSet.addInstrument(data, fromDate, toDate, expected)) {
          notExchangeable.add(data);
        }
      }
    }

    if (exchangeSet.isEmpty()) {
      return HistoryquoteExchangeResult.passthrough(historySecurityCurrencyList);
    }

    // No peer is configured to exchange historical prices, so the supplier queries below would return
    // empty lists. Leave before the supplier detail and success rate lookups are paid for.
    if (!gnetJpaRepository.existsExchangePeerByEntityKind(GTNetExchangeKindType.HISTORICAL_PRICES.getValue())) {
      return HistoryquoteExchangeResult.passthrough(historySecurityCurrencyList);
    }

    log.info("Starting GTNet historyquote exchange for {} instruments", exchangeSet.getTotalCount());

    // Load supplier details for filtering AC_OPEN requests, together with the OHL quality each supplier reported
    List<Integer> allInstrumentIds = exchangeSet.getAllInstrumentIds();
    SupplierInstrumentFilter filter = buildSupplierFilter(allInstrumentIds);

    // Load success rates for AC_OPEN supplier scoring (past 30 days)
    LocalDate fromDate = LocalDate.now().minusDays(30);
    List<Object[]> successRateData = gnetExchangeLogJpaRepository
        .getSupplierSuccessRates(GTNetExchangeKindType.HISTORICAL_PRICES.getValue(), fromDate);
    SupplierScoreCalculator scoreCalculator = new SupplierScoreCalculator(successRateData,
        globalparametersService.getGTNetOhlWeight());
    Set<Integer> requestedInstrumentIds = new HashSet<>(allInstrumentIds);

    // Query PUSH_OPEN servers first (excluding own entry to prevent self-communication)
    // PUSH_OPEN uses priority+random algorithm (unchanged)
    List<GNet> pushOpenSuppliers = getSuppliersByPriorityWithRandomization(
        excludeOwnEntry(gnetJpaRepository.findHistoryquotePushOpenSuppliers()),
        GTNetExchangeKindType.HISTORICAL_PRICES);
    queryRemoteServersForExchangeSet(pushOpenSuppliers, exchangeSet, null);

    // Query OPEN servers for remaining unfilled (excluding own entry to prevent self-communication)
    // AC_OPEN uses score-based selection: coverage x success_rate, then priority, then random
    if (!exchangeSet.allFilled()) {
      List<GNet> openSuppliers = getSuppliersByScoreWithRandomization(
          excludeOwnEntry(gnetJpaRepository.findHistoryquoteOpenSuppliers()), GTNetExchangeKindType.HISTORICAL_PRICES,
          scoreCalculator, filter, requestedInstrumentIds);
      queryRemoteServersForExchangeSet(openSuppliers, exchangeSet, filter);
    }

    log.info("GTNet historyquote exchange complete: {}/{} instruments filled",
        exchangeSet.getTotalCount() - exchangeSet.getUnfilledCount(), exchangeSet.getTotalCount());

    // Build the remaining list for connector fallback (non-GTNet + unfilled)
    List<SecurityCurrencyMaxHistoryquoteData<S>> remainingForConnector = new ArrayList<>();
    for (SecurityCurrencyMaxHistoryquoteData<S> data : historySecurityCurrencyList) {
      if (!gtNetEnabledIds.contains(data.getSecurityCurrency().getIdSecuritycurrency())) {
        // Not GTNet enabled - pass through to connector
        remainingForConnector.add(data);
      }
    }
    remainingForConnector.addAll(notExchangeable);
    remainingForConnector.addAll(exchangeSet.getUnfilledInstruments());

    return new HistoryquoteExchangeResult<>(remainingForConnector, exchangeSet.getFilledInstruments(),
        exchangeSet.getWantToReceiveMap(), exchangeSet.getAllReceivedData());
  }

  /**
   * Push connector-fetched historical data back to GTNet suppliers that expressed "want to receive".
   *
   * @param filledByConnector instruments that were filled by connectors
   * @param wantToReceiveMap  map of suppliers and their requested instruments
   * @param <S>               Security or Currencypair
   */
  public <S extends Securitycurrency<S>> void pushConnectorDataToGTNet(List<S> filledByConnector,
      Map<GNet, List<InstrumentHistoryquoteDTO>> wantToReceiveMap) {

    if (wantToReceiveMap == null || wantToReceiveMap.isEmpty() || filledByConnector == null
        || filledByConnector.isEmpty()) {
      return;
    }

    log.info("Pushing connector-fetched data to {} interested suppliers for {} instruments", wantToReceiveMap.size(),
        filledByConnector.size());

    for (Map.Entry<GNet, List<InstrumentHistoryquoteDTO>> entry : wantToReceiveMap.entrySet()) {
      GNet supplier = entry.getKey();
      List<InstrumentHistoryquoteDTO> wantedInstruments = entry.getValue();

      try {
        HistoryquoteExchangeMsg pushPayload = buildPushPayloadFromConnectorData(filledByConnector, wantedInstruments);
        if (!pushPayload.isEmpty()) {
          sendPushToSupplier(supplier, pushPayload);
        }
      } catch (Exception e) {
        log.warn("Failed to push connector data to {}: {}", supplier.getDomainRemoteName(), e.getMessage());
      }
    }
  }

  /**
   * Queries remote servers and populates the exchange set with results.
   *
   * @param suppliers   list of suppliers to query
   * @param exchangeSet the exchange set tracking instruments
   * @param filter      optional filter for AC_OPEN suppliers (null for AC_PUSH_OPEN)
   */
  private <S extends Securitycurrency<S>> void queryRemoteServersForExchangeSet(List<GNet> suppliers,
      HistoryquoteExchangeSet<S> exchangeSet, SupplierInstrumentFilter filter) {

    for (GNet supplier : suppliers) {
      if (exchangeSet.allFilled()) {
        break;
      }

      try {
        // Build request with unfilled instruments
        List<InstrumentHistoryquoteDTO> securityDTOs;
        List<InstrumentHistoryquoteDTO> currencypairDTOs;

        if (filter != null) {
          // AC_OPEN supplier: filter instruments to only those this supplier is known to support
          Set<Integer> allUnfilledIds = new HashSet<>(exchangeSet.getAllInstrumentIds());
          Set<Integer> allowedIds = filter.getInstrumentsForSupplier(supplier.getIdGNet(), allUnfilledIds, false);

          if (allowedIds.isEmpty()) {
            log.debug("No supported instruments for AC_OPEN supplier {}, skipping", supplier.getDomainRemoteName());
            continue;
          }

          securityDTOs = exchangeSet.getUnfilledSecurityDTOsFiltered(allowedIds);
          currencypairDTOs = exchangeSet.getUnfilledCurrencypairDTOsFiltered(allowedIds);
        } else {
          // AC_PUSH_OPEN supplier: send all unfilled instruments (no filtering)
          securityDTOs = exchangeSet.getUnfilledSecurityDTOs();
          currencypairDTOs = exchangeSet.getUnfilledCurrencypairDTOs();
        }

        HistoryquoteExchangeMsg request = HistoryquoteExchangeMsg.forRequest(securityDTOs, currencypairDTOs);

        if (request.isEmpty()) {
          continue;
        }

        HistoryquoteExchangeMsg response = queryRemoteServer(supplier, request);

        // Process the response to update exchange set and track want-to-receive
        if (response != null) {
          int answeredCount = response.getSecuritiesWithData().size() + response.getCurrencypairsWithData().size();
          int filledCount = exchangeSet.processResponse(request, response, supplier);
          // Counted in instruments like the request, because the success rate of a supplier relates both numbers
          gtNetExchangeLogService.logAsConsumer(supplier, GTNetExchangeKindType.HISTORICAL_PRICES,
              request.getTotalInstrumentCount(), filledCount, answeredCount);
        }
      } catch (Exception e) {
        log.warn("Failed to query GTNet server {} for historyquotes: {}", supplier.getDomainRemoteName(),
            e.getMessage());
      }
    }
  }

  /**
   * Gets the set of securitycurrency IDs that have gtNetHistoricalRecv enabled.
   */
  private <S extends Securitycurrency<S>> Set<Integer> getGtNetEnabledIds(
      List<SecurityCurrencyMaxHistoryquoteData<S>> list) {

    if (list.isEmpty()) {
      return Set.of();
    }

    // Determine type from first element
    S first = list.get(0).getSecurityCurrency();
    if (first instanceof Security) {
      return securityJpaRepository.findIdsWithGtNetHistoricalRecv();
    } else if (first instanceof Currencypair) {
      return currencypairJpaRepository.findIdsWithGtNetHistoricalRecv();
    }

    return Set.of();
  }

  /**
   * Calculates the fromDate for historyquote request. Returns the day after the most recent historyquote date, or
   * oldest allowed date if null.
   */
  private LocalDate calculateFromDate(LocalDate mostRecentDate) {
    if (mostRecentDate == null) {
      // Use globalparametersService for oldest allowed date
      return globalparametersService.getStartFeedDate();
    }
    return mostRecentDate.plusDays(1);
  }

  /**
   * Builds push payload from connector-fetched data matching wanted instruments. Only instruments whose history may
   * leave this instance are included, and only up to the newest day whose closing price is final. The payload is
   * bounded like an answer: an instrument that no longer fits is left out as a whole and wanted again by the supplier.
   */
  private <S extends Securitycurrency<S>> HistoryquoteExchangeMsg buildPushPayloadFromConnectorData(
      List<S> filledByConnector, List<InstrumentHistoryquoteDTO> wantedInstruments) {

    HistoryquoteExchangeMsg pushPayload = new HistoryquoteExchangeMsg();
    List<S> sendable = filledByConnector.stream().filter(this::isHistorySendable).toList();
    Instant now = Instant.now();

    for (InstrumentHistoryquoteDTO wanted : wantedInstruments) {
      LocalDate fromDate = wanted.getWantsDataFromDate();
      if (fromDate == null) {
        continue;
      }

      for (S instrument : sendable) {
        if (instrument instanceof Security security && matchesSecurity(wanted, security)) {
          addWithinLimit(pushPayload, pushPayload.securities, queryLocalSecurityHistoryquote(security.getIsin(),
              security.getCurrency(), fromDate, LatestEodDate.expectedFor(security, now)));
        } else if (instrument instanceof Currencypair pair && matchesCurrencypair(wanted, pair)) {
          addWithinLimit(pushPayload, pushPayload.currencypairs, queryLocalCurrencypairHistoryquote(
              pair.getFromCurrency(), pair.getToCurrency(), fromDate, LatestEodDate.expectedFor(pair, now)));
        }
      }
    }

    return pushPayload;
  }

  private void addWithinLimit(HistoryquoteExchangeMsg pushPayload, List<InstrumentHistoryquoteDTO> target,
      InstrumentHistoryquoteDTO localData) {
    if (localData != null && (pushPayload.isEmpty() || pushPayload.getTotalRecordCount()
        + localData.getRecordCount() <= BaseHistoryquoteQueryStrategy.MAX_RECORDS_PER_ANSWER)) {
      target.add(localData);
    }
  }

  /**
   * Checks if the price history of an instrument may be sent to a peer. A private security never leaves this instance.
   */
  private boolean isHistorySendable(Securitycurrency<?> instrument) {
    return instrument.isGtNetHistoricalSend()
        && !(instrument instanceof Security security && security.getIdTenantPrivate() != null);
  }

  private boolean matchesSecurity(InstrumentHistoryquoteDTO dto, Security security) {
    return security.getIsin() != null && security.getIsin().equals(dto.getIsin())
        && security.getCurrency().equals(dto.getCurrency());
  }

  private boolean matchesCurrencypair(InstrumentHistoryquoteDTO dto, Currencypair pair) {
    return pair.getFromCurrency().equals(dto.getCurrency()) && pair.getToCurrency().equals(dto.getToCurrency());
  }

  /**
   * Sends push payload to a supplier.
   */
  private void sendPushToSupplier(GNet supplier, HistoryquoteExchangeMsg pushPayload) {
    GNetConfig config = supplier.getGnetConfig();
    if (config == null || !config.isAuthorizedRemoteEntry()) {
      log.debug("Skipping push to unauthorized server: {}", supplier.getDomainRemoteName());
      return;
    }

    Integer myGTNetId = GNetMessageHelper.getGNetMyEntryIDOrThrow(globalparametersJpaRepository);
    GNet myGTNet = gnetJpaRepository.findById(myGTNetId)
        .orElseThrow(() -> new IllegalStateException("Local GTNet entry not found: " + myGTNetId));

    MessageEnvelope pushEnvelope = MessageEnvelope.forExchange(myGTNet,
        GTNetMessageCodeType.GT_NET_HISTORYQUOTE_PUSH_SEL_C.getValue(), objectMapper.valueToTree(pushPayload));

    log.info("Pushing {} securities, {} pairs to {}", pushPayload.securities.size(), pushPayload.currencypairs.size(),
        supplier.getDomainRemoteName());

    if (!gnetRequestBudgetService.chargeOutgoing(supplier, pushEnvelope.messageCode)) {
      return;
    }

    SendResult result = baseDataClient.sendToMsgWithStatus(config.getTokenRemote(), supplier.getDomainRemoteName(),
        pushEnvelope, GNetTimeoutHelper.resolveTimeout(supplier, globalparametersJpaRepository));

    if (result.isFailed()) {
      if (result.httpError()) {
        log.warn("GTNet server {} returned HTTP error {} for push", supplier.getDomainRemoteName(),
            result.httpStatusCode());
      } else {
        log.warn("GTNet server {} is unreachable for push", supplier.getDomainRemoteName());
      }
      return;
    }
    // The body was never read here, so a peer that refused the push looked exactly like one that took it. Only the
    // push acknowledgement means the data was accepted; the validator reports anything else.
    responseValidator.validate(result.response(),
        Set.of(GTNetMessageCodeType.GT_NET_HISTORYQUOTE_PUSH_ACK_S.getValue()), null,
        "Historical price push to " + supplier.getDomainRemoteName());
  }

  /**
   * Queries a remote server.
   *
   * @return the response payload, null when the server was skipped, failed or returned no payload
   */
  private HistoryquoteExchangeMsg queryRemoteServer(GNet supplier, HistoryquoteExchangeMsg request) {
    GNetConfig config = supplier.getGnetConfig();
    if (config == null || !config.isAuthorizedRemoteEntry()) {
      log.debug("Skipping unauthorized server: {}", supplier.getDomainRemoteName());
      return null;
    }

    // Get local GTNet entry for source identification
    Integer myGTNetId = GNetMessageHelper.getGNetMyEntryIDOrThrow(globalparametersJpaRepository);
    GNet myGTNet = gnetJpaRepository.findById(myGTNetId)
        .orElseThrow(() -> new IllegalStateException("Local GTNet entry not found: " + myGTNetId));

    // Build MessageEnvelope with source identification
    MessageEnvelope requestEnvelope = MessageEnvelope.forExchange(myGTNet,
        GTNetMessageCodeType.GT_NET_HISTORYQUOTE_EXCHANGE_SEL_C.getValue(), objectMapper.valueToTree(request));

    log.debug("Sending historyquote request to {} with {} securities, {} pairs", supplier.getDomainRemoteName(),
        request.securities != null ? request.securities.size() : 0,
        request.currencypairs != null ? request.currencypairs.size() : 0);

    // Send request
    if (!gnetRequestBudgetService.chargeOutgoing(supplier, requestEnvelope.messageCode)) {
      return null;
    }

    SendResult result = baseDataClient.sendToMsgWithStatus(config.getTokenRemote(), supplier.getDomainRemoteName(),
        requestEnvelope, GNetTimeoutHelper.resolveTimeout(supplier, globalparametersJpaRepository));

    if (result.isFailed()) {
      if (result.httpError()) {
        log.warn("GTNet server {} returned HTTP error {}", supplier.getDomainRemoteName(), result.httpStatusCode());
      } else {
        log.warn("GTNet server {} is unreachable", supplier.getDomainRemoteName());
      }
      return null;
    }

    // GT_NET_HISTORYQUOTE_MAX_LIMIT_EXCEEDED_S and GT_NET_DAILY_REQUEST_LIMIT_EXCEEDED_S come back with the right
    // code and no payload, so only the registered answer may be read as data.
    GNetResponseResult<HistoryquoteExchangeMsg> outcome = responseValidator.validate(result.response(),
        Set.of(GTNetMessageCodeType.GT_NET_HISTORYQUOTE_EXCHANGE_RESPONSE_S.getValue()), HistoryquoteExchangeMsg.class,
        "Historical price exchange with " + supplier.getDomainRemoteName());
    if (!outcome.isSuccess()) {
      return null;
    }

    // Parse response
    try {
      HistoryquoteExchangeMsg responsePayload = outcome.payloadOrNull();

      if (responsePayload == null) {
        log.debug("Empty response payload from {}", supplier.getDomainRemoteName());
        return null;
      }

      int recordCount = responsePayload.getTotalRecordCount();
      int wantToReceiveCount = responsePayload.getSecuritiesWantingData().size()
          + responsePayload.getCurrencypairsWantingData().size();
      log.info("Received {} historyquote records, {} want-to-receive markers from {}", recordCount, wantToReceiveCount,
          supplier.getDomainRemoteName());

      return responsePayload;

    } catch (Exception e) {
      log.error("Failed to parse historyquote response from {}", supplier.getDomainRemoteName(), e);
      return null;
    }
  }

  /**
   * Queries local historyquote for a security by ISIN+currency and date range.
   */
  private InstrumentHistoryquoteDTO queryLocalSecurityHistoryquote(String isin, String currency, LocalDate fromDate,
      LocalDate toDate) {
    // Find the local security by ISIN and currency
    Security security = securityJpaRepository.findByIsinAndCurrency(isin, currency);
    if (security == null) {
      return null;
    }

    List<Historyquote> quotes = historyquoteJpaRepository
        .findByIdSecuritycurrencyAndDateBetweenOrderByDate(security.getIdSecuritycurrency(), fromDate, toDate);

    if (quotes.isEmpty()) {
      return null;
    }

    InstrumentHistoryquoteDTO result = new InstrumentHistoryquoteDTO();
    result.setIsin(isin);
    result.setCurrency(currency);
    result.setFromDate(fromDate);
    result.setToDate(toDate);
    result.setRecords(convertToRecords(quotes));
    return result;
  }

  /**
   * Queries local historyquote for a currency pair by currencies and date range.
   */
  private InstrumentHistoryquoteDTO queryLocalCurrencypairHistoryquote(String fromCurrency, String toCurrency,
      LocalDate fromDate, LocalDate toDate) {
    // Find the local currency pair
    Currencypair pair = currencypairJpaRepository.findByFromCurrencyAndToCurrency(fromCurrency, toCurrency);
    if (pair == null) {
      return null;
    }

    List<Historyquote> quotes = historyquoteJpaRepository
        .findByIdSecuritycurrencyAndDateBetweenOrderByDate(pair.getIdSecuritycurrency(), fromDate, toDate);

    if (quotes.isEmpty()) {
      return null;
    }

    InstrumentHistoryquoteDTO result = new InstrumentHistoryquoteDTO();
    result.setCurrency(fromCurrency);
    result.setToCurrency(toCurrency);
    result.setFromDate(fromDate);
    result.setToDate(toDate);
    result.setRecords(convertToRecords(quotes));
    return result;
  }

  /**
   * Converts Historyquote entities to HistoryquoteRecordDTOs.
   */
  private List<HistoryquoteRecordDTO> convertToRecords(List<Historyquote> quotes) {
    List<HistoryquoteRecordDTO> records = new ArrayList<>();
    for (Historyquote hq : quotes) {
      records.add(new HistoryquoteRecordDTO(hq.getDate(), hq.getOpen(), hq.getHigh(), hq.getLow(), hq.getClose(),
          hq.getVolume()));
    }
    return records;
  }

  /**
   * Builds the AC_OPEN instrument filter for the given local instrument IDs, including the OHL quality percentage each
   * supplier reported for them.
   *
   * The OHL percentages are loaded from the application-side child table gt_net_supplier_detail_hist, because the
   * library repository that serves the supplier details cannot join to a grafioschtrader entity. Only securities ever
   * carry a percentage; currency pairs are absent by design, which the score calculator treats as neutral.
   *
   * @param instrumentIds the local securitycurrency IDs being requested
   * @return the filter, empty when no instrument IDs were resolved
   */
  private SupplierInstrumentFilter buildSupplierFilter(List<Integer> instrumentIds) {
    if (instrumentIds == null || instrumentIds.isEmpty()) {
      return new SupplierInstrumentFilter(null, null);
    }
    byte entityKind = GTNetExchangeKindType.HISTORICAL_PRICES.getValue();
    List<GNetSupplierDetail> supplierDetails = gnetSupplierDetailJpaRepository
        .findByEntityKindAndInstrumentIds(entityKind, instrumentIds);
    List<Object[]> ohlRows = gtNetSupplierDetailHistJpaRepository
        .findOhlPercentagesByEntityKindAndInstrumentIds(entityKind, instrumentIds);
    return new SupplierInstrumentFilter(supplierDetails, ohlRows);
  }

  /**
   * Excludes the local server's own entry from the supplier list. This prevents the server from attempting to query
   * itself for data, which would fail token validation.
   *
   * @param suppliers list of GTNet supplier entries
   * @return filtered list excluding the local server's entry
   */
  private List<GNet> excludeOwnEntry(List<GNet> suppliers) {
    Integer myEntryId = globalparametersJpaRepository.getGNetMyEntryID();
    if (myEntryId == null) {
      return suppliers;
    }
    return suppliers.stream().filter(supplier -> !supplier.getIdGNet().equals(myEntryId)).collect(Collectors.toList());
  }
}
