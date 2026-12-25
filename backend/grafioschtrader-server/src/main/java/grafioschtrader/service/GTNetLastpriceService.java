package grafioschtrader.service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.entities.GNetEntity;
import grafiosch.entities.GNetSupplierDetail;
import grafiosch.entities.TaskDataChange;
import grafiosch.gnet.AcceptRequestTypes;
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
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.TaskDataExecPriority;
import grafiosch.types.TaskTypeBase;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.gtnet.GTNetExchangeKindType;
import grafioschtrader.gtnet.GTNetMessageCodeType;
import grafioschtrader.gtnet.handler.impl.lastprice.PushOpenLastpriceQueryStrategy;
import grafioschtrader.gtnet.m2m.model.InstrumentPriceDTO;
import grafioschtrader.gtnet.model.msg.LastpriceExchangeMsg;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.GTNetInstrumentCurrencypairJpaRepository;
import grafioschtrader.repository.GTNetInstrumentSecurityJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import tools.jackson.databind.ObjectMapper;

/**
 * Service for orchestrating intraday price exchange with GTNet providers.
 *
 * This service implements the consumer-side flow for intraday price sharing:
 * <ol>
 * <li>Filter instruments by GTNetExchange.lastpriceRecv configuration</li>
 * <li>Query push-open servers first (by priority with random selection for same priority)</li>
 * <li>Query open servers for remaining unfilled instruments</li>
 * <li>Fall back to connectors (IFeedConnector) for any still-unfilled instruments</li>
 * <li>If own mode is push-open: push connector-fetched prices back to remote servers</li>
 * <li>If own mode is AC_OPEN: async push updated prices to previously contacted PUSH_OPEN servers</li>
 * </ol>
 *
 * @see InstrumentExchangeSet for tracking which instruments have been filled
 */
@Service
public class GTNetLastpriceService extends BaseGTNetExchangeService {

  private static final Logger log = LoggerFactory.getLogger(GTNetLastpriceService.class);

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  private GNetResponseValidator responseValidator;

  @Autowired
  private TaskDataChangeJpaRepository taskDataChangeJpaRepository;

  @Autowired
  private GNetSupplierDetailJpaRepository gnetSupplierDetailJpaRepository;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private GTNetInstrumentSecurityJpaRepository gtNetInstrumentSecurityJpaRepository;

  @Autowired
  private GTNetInstrumentCurrencypairJpaRepository gtNetInstrumentCurrencypairJpaRepository;

  @Autowired
  private PushOpenLastpriceQueryStrategy pushOpenLastpriceQueryStrategy;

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
  private GTNetLastpricePushService gtNetLastpricePushService;

  @Autowired
  private ObjectMapper objectMapper;

  /**
   * Main entry point for intraday price update with GTNet integration. Called from
   * WatchlistReport.executeLastPriceUpdate().
   *
   * @param securities          list of securities from the watchlist
   * @param currencypairs       list of currency pairs from the watchlist
   * @param currenciesNotInList additional currency pairs needed for calculations
   * @return updated securities and currency pairs
   */
  public SecurityCurrency updateLastpriceIncludeSupplier(List<Security> securities, List<Currencypair> currencypairs,
      List<Currencypair> currenciesNotInList) {

    // Check that GTNet is enabled, set up with an own entry, and has a peer to exchange last prices with.
    // Without a peer nothing can ever be filled, and running the exchange anyway would let step 5b count
    // every instrument as a failed GTNet request and raise its retry_intra_load.
    if (!globalparametersJpaRepository.isGNetOperational()
        || !gnetJpaRepository.existsExchangePeerByEntityKind(GTNetExchangeKindType.LAST_PRICE.getValue())) {
      // GTNet unusable - fall back to connectors only
      return updateThroughConnectors(securities, currencypairs, currenciesNotInList);
    }

    try {
      return executeGTNetExchange(securities, currencypairs, currenciesNotInList);
    } catch (Exception e) {
      log.error("GTNet exchange failed, falling back to connectors only", e);
      return updateThroughConnectors(securities, currencypairs, currenciesNotInList);
    }
  }

  /**
   * Updates all instruments through their connectors. The currency pairs come first, because derived securities may be
   * calculated from them.
   */
  private SecurityCurrency updateThroughConnectors(List<Security> securities, List<Currencypair> currencypairs,
      List<Currencypair> currenciesNotInList) {
    List<Currencypair> refreshed = new ArrayList<>(
        currencypairJpaRepository.updateLastPriceByList(currenciesNotInList));
    List<Currencypair> updatedPairs = currencypairJpaRepository.updateLastPriceByList(currencypairs);
    refreshed.addAll(updatedPairs);
    return new SecurityCurrency(securityJpaRepository.updateLastPriceByList(securities, refreshed), updatedPairs);
  }

  private SecurityCurrency executeGTNetExchange(List<Security> securities, List<Currencypair> currencypairs,
      List<Currencypair> currenciesNotInList) {

    long totalStart = System.nanoTime();
    long stepStart;

    // 1. Get IDs of instruments configured for GTNet receive (from both securities and currency pairs)
    stepStart = System.nanoTime();
    Set<Integer> gtNetEnabledIds = new HashSet<>(securityJpaRepository.findIdsWithGtNetLastpriceRecv());
    gtNetEnabledIds.addAll(currencypairJpaRepository.findIdsWithGtNetLastpriceRecv());
    log.debug("Step 1 - Get GTNet enabled IDs: {} ms", (System.nanoTime() - stepStart) / 1_000_000);

    // 2. Build instrument sets - separate GTNet-enabled from connector-only
    stepStart = System.nanoTime();
    InstrumentExchangeSet gtNetInstruments = new InstrumentExchangeSet();
    List<Security> connectorOnlySecurities = new ArrayList<>();
    List<Currencypair> connectorOnlyCurrencypairs = new ArrayList<>();

    for (Security security : securities) {
      // A GTNet-enabled security without ISIN has no exchange key; it goes to the connector like the others.
      boolean exchanged = gtNetEnabledIds.contains(security.getIdSecuritycurrency())
          && gtNetInstruments.addSecurity(security);
      if (!exchanged) {
        connectorOnlySecurities.add(security);
      }
    }

    for (Currencypair currencypair : currencypairs) {
      if (gtNetEnabledIds.contains(currencypair.getIdSecuritycurrency())) {
        gtNetInstruments.addCurrencypair(currencypair);
      } else {
        connectorOnlyCurrencypairs.add(currencypair);
      }
    }
    log.debug("Step 2 - Build instrument sets: {} ms", (System.nanoTime() - stepStart) / 1_000_000);

    log.info("GTNet exchange: {} instruments enabled, {} securities connector-only, {} pairs connector-only",
        gtNetInstruments.getTotalCount(), connectorOnlySecurities.size(), connectorOnlyCurrencypairs.size());

    // 2b. Load supplier details for filtering AC_OPEN requests
    stepStart = System.nanoTime();
    SupplierInstrumentFilter filter = null;
    List<Integer> allInstrumentIds = gtNetInstruments.getAllInstrumentIds();
    if (!allInstrumentIds.isEmpty()) {
      List<GNetSupplierDetail> supplierDetails = gnetSupplierDetailJpaRepository
          .findByEntityKindAndInstrumentIds(GTNetExchangeKindType.LAST_PRICE.getValue(), allInstrumentIds);
      filter = new SupplierInstrumentFilter(supplierDetails);
    }
    log.debug("Step 2b - Load supplier details: {} ms", (System.nanoTime() - stepStart) / 1_000_000);

    // 2c. Load success rates for AC_OPEN supplier scoring (past 30 days)
    LocalDate fromDate = LocalDate.now().minusDays(30);
    List<Object[]> successRateData = gnetExchangeLogJpaRepository
        .getSupplierSuccessRates(GTNetExchangeKindType.LAST_PRICE.getValue(), fromDate);
    SupplierScoreCalculator scoreCalculator = new SupplierScoreCalculator(successRateData);
    Set<Integer> requestedInstrumentIds = new HashSet<>(allInstrumentIds);

    // 3. If local server is AC_PUSH_OPEN, query own push pool first (before contacting remote servers)
    if (needsFilling(gtNetInstruments)) {
      stepStart = System.nanoTime();
      queryLocalPushPoolIfPushOpen(gtNetInstruments);
      log.debug("Step 3 - Query local push pool: {} ms", (System.nanoTime() - stepStart) / 1_000_000);
    }

    // 4. Query push-open servers by priority (excluding own entry to prevent self-communication)
    // PUSH_OPEN uses priority+random algorithm (unchanged)
    // Also track server responses for potential push-back in Step 10 (AC_OPEN mode only)
    PushOpenServerContext pushContext = new PushOpenServerContext();
    if (needsFilling(gtNetInstruments)) {
      stepStart = System.nanoTime();
      List<GNet> pushOpenSuppliers = getSuppliersByPriorityWithRandomization(
          excludeOwnEntry(gnetJpaRepository.findPushOpenSuppliers()), GTNetExchangeKindType.LAST_PRICE);
      queryRemoteServersWithTracking(pushOpenSuppliers, gtNetInstruments, pushContext);
      log.debug("Step 4 - Query push-open servers: {} ms", (System.nanoTime() - stepStart) / 1_000_000);
    }

    // 5. Query open servers for remaining (excluding own entry to prevent self-communication)
    // AC_OPEN uses score-based selection: coverage x success_rate, then priority, then random
    if (needsFilling(gtNetInstruments)) {
      stepStart = System.nanoTime();
      List<GNet> openSuppliers = getSuppliersByScoreWithRandomization(
          excludeOwnEntry(gnetJpaRepository.findOpenSuppliers()), GTNetExchangeKindType.LAST_PRICE, scoreCalculator,
          filter, requestedInstrumentIds);
      queryRemoteServersFiltered(openSuppliers, gtNetInstruments, filter);
      log.debug("Step 5 - Query open servers: {} ms", (System.nanoTime() - stepStart) / 1_000_000);
    }

    // 5b. Apply GTNet outcome to retry_intra_load on GTNet-enabled instruments. Filled instruments have their
    // counter capped down to gt.intra.retry (preserves the connector-failure signal). Unfilled instruments
    // past the connector cap have their counter incremented by 1, capped at gt.intra.retry + gt.gtnet.quote.retry.
    // Instruments still within the connector retry budget are left alone — the connector path in step 7
    // manages their counter as today.
    applyIntradayRetryAfterGTNet(gtNetInstruments);

    // 6. Collect unfilled instruments for connector fallback
    stepStart = System.nanoTime();
    List<Security> remainingSecurities = gtNetInstruments.getUnfilledSecurities();
    remainingSecurities.addAll(connectorOnlySecurities);

    List<Currencypair> remainingPairs = gtNetInstruments.getUnfilledCurrencypairs();
    remainingPairs.addAll(connectorOnlyCurrencypairs);
    log.debug("Step 6 - Collect unfilled instruments: {} ms", (System.nanoTime() - stepStart) / 1_000_000);

    log.info("GTNet exchange complete: {} securities remaining for connector, {} currency pairs remaining",
        remainingSecurities.size(), remainingPairs.size());

    // 7. Fall back to connectors for remaining instruments. Currency pairs come first, and every instrument refreshed
    // so far is handed to the security update, so that derived securities are calculated from current prices. A price
    // filled by GTNet exists only on its instance, which therefore replaces the database copy in the calculation.
    stepStart = System.nanoTime();
    List<Securitycurrency<?>> refreshed = new ArrayList<>(
        currencypairJpaRepository.updateLastPriceByList(currenciesNotInList));
    List<Currencypair> updatedPairs = currencypairJpaRepository.updateLastPriceByList(remainingPairs);
    refreshed.addAll(updatedPairs);
    refreshed.addAll(gtNetInstruments.getFilledCurrencypairs());
    refreshed.addAll(gtNetInstruments.getFilledSecurities());
    List<Security> updatedSecurities = securityJpaRepository.updateLastPriceByList(remainingSecurities, refreshed);
    log.debug("Step 7 - Connector fallback: {} ms", (System.nanoTime() - stepStart) / 1_000_000);

    // 8. If local server is AC_PUSH_OPEN, update push pool with connector-fetched prices
    stepStart = System.nanoTime();
    updatePushPoolIfPushOpen(updatedSecurities, updatedPairs);
    log.debug("Step 8 - Update push pool: {} ms", (System.nanoTime() - stepStart) / 1_000_000);

    // 9. Combine with already-filled instruments
    stepStart = System.nanoTime();
    List<Security> allSecurities = new ArrayList<>(gtNetInstruments.getAllSecurities());
    for (Security s : updatedSecurities) {
      if (!containsSecurity(allSecurities, s)) {
        allSecurities.add(s);
      }
    }

    List<Currencypair> allPairs = new ArrayList<>(gtNetInstruments.getAllCurrencypairs());
    for (Currencypair cp : updatedPairs) {
      if (!containsCurrencypair(allPairs, cp)) {
        allPairs.add(cp);
      }
    }
    log.debug("Step 9 - Combine results: {} ms", (System.nanoTime() - stepStart) / 1_000_000);

    // 10. If local server is AC_OPEN, async push updated prices to contacted PUSH_OPEN servers
    stepStart = System.nanoTime();
    triggerAsyncPushIfOpenMode(pushContext, allSecurities, allPairs);
    log.debug("Step 10 - Trigger async push: {} ms", (System.nanoTime() - stepStart) / 1_000_000);

    log.debug("Total executeGTNetExchange: {} ms", (System.nanoTime() - totalStart) / 1_000_000);
    return new SecurityCurrency(allSecurities, allPairs);
  }

  /**
   * Applies the layered retry-counter rules to GTNet-enabled instruments after the GTNet exchange completes.
   *
   * Rules per instrument:
   * <ul>
   * <li><b>Filled by GTNet</b>: counter capped down to gt.intra.retry. Below the cap is a no-op (the connector hasn't
   * been signalled either way); at or above the cap, this resets the GTNet retry budget back to zero used while
   * preserving the connector-failure signal for monitoring.</li>
   * <li><b>Unfilled and counter &lt; gt.intra.retry</b>: leave the counter alone. The connector path in step 7 will try
   * this instrument and bump the counter on its own failure (today's behaviour).</li>
   * <li><b>Unfilled and counter in [gt.intra.retry, absoluteCap)</b>: increment by 1, capped at the absolute exhaustion
   * cap. This is the GTNet-only fallback band where the connector won't be tried.</li>
   * <li><b>Unfilled and counter &gt;= absoluteCap</b>: stuck; leave alone (admin reset required).</li>
   * </ul>
   */
  private void applyIntradayRetryAfterGTNet(InstrumentExchangeSet gtNetInstruments) {
    short connectorCap = globalparametersService.getMaxIntraRetry();
    short absoluteCap = (short) (connectorCap + globalparametersService.getGTNetQuoteRetry());

    for (Security s : gtNetInstruments.getFilledSecurities()) {
      capRetryDown(s, connectorCap, securityJpaRepository::save);
    }
    for (Currencypair cp : gtNetInstruments.getFilledCurrencypairs()) {
      capRetryDown(cp, connectorCap, currencypairJpaRepository::save);
    }
    for (Security s : gtNetInstruments.getUnfilledSecurities()) {
      incrementRetryInFallbackBand(s, connectorCap, absoluteCap, securityJpaRepository::save);
    }
    for (Currencypair cp : gtNetInstruments.getUnfilledCurrencypairs()) {
      incrementRetryInFallbackBand(cp, connectorCap, absoluteCap, currencypairJpaRepository::save);
    }
  }

  private static <T extends grafioschtrader.entities.Securitycurrency<T>> void capRetryDown(T entity,
      short connectorCap, java.util.function.Function<T, T> saver) {
    if (entity.getRetryIntraLoad() > connectorCap) {
      entity.setRetryIntraLoad(connectorCap);
      saver.apply(entity);
    }
  }

  private static <T extends grafioschtrader.entities.Securitycurrency<T>> void incrementRetryInFallbackBand(T entity,
      short connectorCap, short absoluteCap, java.util.function.Function<T, T> saver) {
    short current = entity.getRetryIntraLoad();
    if (current >= connectorCap && current < absoluteCap) {
      entity.setRetryIntraLoad((short) (current + 1));
      saver.apply(entity);
    }
  }

  /**
   * Queries remote PUSH_OPEN servers for price data, optionally tracking their responses for later push-back
   * operations.
   *
   * @param suppliers   list of PUSH_OPEN suppliers to query
   * @param instruments the instrument exchange set
   * @param pushContext optional context to track server responses (null to disable tracking)
   */
  private void queryRemoteServersWithTracking(List<GNet> suppliers, InstrumentExchangeSet instruments,
      PushOpenServerContext pushContext) {
    for (GNet supplier : suppliers) {
      if (instruments.allFilled()) {
        break;
      }

      try {
        queryRemoteServerWithTracking(supplier, instruments, null, pushContext);
      } catch (Exception e) {
        log.warn("Failed to query GTNet server {}: {}", supplier.getDomainRemoteName(), e.getMessage(), e);
      }
    }
  }

  /**
   * Queries remote servers with instrument filtering (for AC_OPEN suppliers). Only sends instruments that the supplier
   * is known to support based on GNetSupplierDetail. No tracking is performed for AC_OPEN suppliers (they don't receive
   * push-backs).
   */
  private void queryRemoteServersFiltered(List<GNet> suppliers, InstrumentExchangeSet instruments,
      SupplierInstrumentFilter filter) {
    for (GNet supplier : suppliers) {
      if (instruments.allFilled()) {
        break;
      }

      try {
        queryRemoteServerWithTracking(supplier, instruments, filter, null);
      } catch (Exception e) {
        log.warn("Failed to query GTNet server {}: {}", supplier.getDomainRemoteName(), e.getMessage(), e);
      }
    }
  }

  /**
   * Queries a single remote server for price data, optionally tracking the response.
   *
   * @param supplier    the GTNet supplier to query
   * @param instruments the instrument exchange set
   * @param filter      optional filter for AC_OPEN suppliers (null for AC_PUSH_OPEN)
   * @param pushContext optional context to track server responses for later push-back (null to skip)
   */
  private void queryRemoteServerWithTracking(GNet supplier, InstrumentExchangeSet instruments,
      SupplierInstrumentFilter filter, PushOpenServerContext pushContext) {
    GNetConfig config = supplier.getGnetConfig();
    if (config == null || !config.isAuthorizedRemoteEntry()) {
      log.debug("Skipping unauthorized server: {}", supplier.getDomainRemoteName());
      return;
    }

    // Build request with unfilled instruments, their current timestamps, and freshness threshold
    List<InstrumentPriceDTO> securityDTOs;
    List<InstrumentPriceDTO> currencypairDTOs;

    if (filter != null) {
      // AC_OPEN supplier: filter instruments to only those this supplier is known to support
      Set<Integer> allUnfilledIds = new HashSet<>(instruments.getAllInstrumentIds());
      Set<Integer> allowedIds = filter.getInstrumentsForSupplier(supplier.getIdGNet(), allUnfilledIds, false);

      if (allowedIds.isEmpty()) {
        log.debug("No supported instruments for AC_OPEN supplier {}, skipping", supplier.getDomainRemoteName());
        return;
      }

      securityDTOs = instruments.getUnfilledSecurityDTOsFiltered(allowedIds);
      currencypairDTOs = instruments.getUnfilledCurrencypairDTOsFiltered(allowedIds);
    } else {
      // AC_PUSH_OPEN supplier: send all unfilled instruments (no filtering)
      securityDTOs = instruments.getUnfilledSecurityDTOs();
      currencypairDTOs = instruments.getUnfilledCurrencypairDTOs();
    }

    if (securityDTOs.isEmpty() && currencypairDTOs.isEmpty()) {
      return;
    }

    // Calculate minimum acceptable timestamp for freshness filtering
    LocalDateTime minAcceptableTimestamp = globalparametersService.getGTNetLastpriceMinAcceptableTimestamp();

    LastpriceExchangeMsg requestPayload = LastpriceExchangeMsg.forRequest(securityDTOs, currencypairDTOs,
        minAcceptableTimestamp);

    // Get local GTNet entry for source identification (use findById to eagerly load - async context has no session)
    Integer myGTNetId = GNetMessageHelper.getGNetMyEntryIDOrThrow(globalparametersJpaRepository);
    GNet myGTNet = gnetJpaRepository.findById(myGTNetId)
        .orElseThrow(() -> new IllegalStateException("Local GTNet entry not found: " + myGTNetId));

    // Build MessageEnvelope with source identification
    MessageEnvelope requestEnvelope = MessageEnvelope.forExchange(myGTNet,
        GTNetMessageCodeType.GT_NET_LASTPRICE_EXCHANGE_SEL_C.getValue(), objectMapper.valueToTree(requestPayload));

    log.debug("Sending lastprice request to {} with {} securities, {} pairs", supplier.getDomainRemoteName(),
        securityDTOs.size(), currencypairDTOs.size());

    // Send request
    if (!gnetRequestBudgetService.chargeOutgoing(supplier, requestEnvelope.messageCode)) {
      return;
    }

    SendResult result = baseDataClient.sendToMsgWithStatus(config.getTokenRemote(), supplier.getDomainRemoteName(),
        requestEnvelope, GNetTimeoutHelper.resolveTimeout(supplier, globalparametersJpaRepository));

    if (result.isFailed()) {
      if (result.httpError()) {
        log.warn("GTNet server {} returned HTTP error {}", supplier.getDomainRemoteName(), result.httpStatusCode());
      } else {
        log.warn("GTNet server {} is unreachable, scheduling status check", supplier.getDomainRemoteName());
        TaskDataChange tdc = new TaskDataChange(TaskTypeBase.GTNET_SERVER_STATUS_CHECK,
            TaskDataExecPriority.PRIO_NORMAL, LocalDateTime.now());
        taskDataChangeJpaRepository.save(tdc);
      }
      return;
    }

    // Only the registered answer to this request counts. A peer that refuses with
    // GT_NET_LASTPRICE_MAX_LIMIT_EXCEEDED_S or GT_NET_DAILY_REQUEST_LIMIT_EXCEEDED_S sends the correct code and no
    // payload, which is exactly what a peer with nothing to offer sends - reading only the payload makes the two
    // indistinguishable and hides a misconfigured request behind "no data".
    GNetResponseResult<LastpriceExchangeMsg> outcome = responseValidator.validate(result.response(),
        Set.of(GTNetMessageCodeType.GT_NET_LASTPRICE_EXCHANGE_RESPONSE_S.getValue()), LastpriceExchangeMsg.class,
        "Intraday price exchange with " + supplier.getDomainRemoteName());
    if (!outcome.isSuccess()) {
      return;
    }

    // Parse response
    try {
      LastpriceExchangeMsg responsePayload = outcome.payloadOrNull();

      if (responsePayload == null) {
        log.debug("Empty response payload from {}", supplier.getDomainRemoteName());
        return;
      }

      int responseCount = 0;
      if (responsePayload.securities != null) {
        responseCount += responsePayload.securities.size();
      }
      if (responsePayload.currencypairs != null) {
        responseCount += responsePayload.currencypairs.size();
      }

      log.info("Received {} price updates from {}", responseCount, supplier.getDomainRemoteName());

      // Track server response for potential push-back (only for PUSH_OPEN servers)
      if (pushContext != null && responseCount > 0) {
        pushContext.recordServerResponse(supplier, responsePayload.securities, responsePayload.currencypairs);
      }

      // Process response - update instruments and mark as filled
      int updatedCount = instruments.processResponse(requestPayload, responsePayload);

      // Log exchange statistics as consumer
      int entitiesSent = securityDTOs.size() + currencypairDTOs.size();
      gtNetExchangeLogService.logAsConsumer(supplier, GTNetExchangeKindType.LAST_PRICE, entitiesSent, updatedCount,
          responseCount);

    } catch (Exception e) {
      log.error("Failed to parse lastprice response from {}", supplier.getDomainRemoteName(), e);
    }
  }

  /**
   * Queries the local push pool if this server is configured as AC_PUSH_OPEN. This allows the server to use its own
   * cached prices before contacting remote servers.
   *
   * @param instruments the instrument set to query and update
   */
  private void queryLocalPushPoolIfPushOpen(InstrumentExchangeSet instruments) {
    // Get local GTNet entry
    Integer myGTNetId = globalparametersJpaRepository.getGNetMyEntryID();
    if (myGTNetId == null) {
      return;
    }

    Optional<GNet> myGTNetOpt = gnetJpaRepository.findById(myGTNetId);
    if (myGTNetOpt.isEmpty()) {
      return;
    }

    GNet myGTNet = myGTNetOpt.get();

    // Check if we have an AC_PUSH_OPEN LAST_PRICE entity
    Optional<GNetEntity> lastpriceEntity = myGTNet.getEntityByKind(GTNetExchangeKindType.LAST_PRICE.getValue());
    if (lastpriceEntity.isEmpty()) {
      return;
    }

    AcceptRequestTypes acceptMode = lastpriceEntity.get().getAcceptRequest();
    if (acceptMode != AcceptRequestTypes.AC_PUSH_OPEN) {
      return;
    }

    log.debug("Querying local push pool (AC_PUSH_OPEN mode)");

    // Query local push pool for securities (no freshness threshold for own pool)
    List<InstrumentPriceDTO> securityDTOs = instruments.getUnfilledSecurityDTOs();
    if (!securityDTOs.isEmpty()) {
      List<InstrumentPriceDTO> securityPrices = pushOpenLastpriceQueryStrategy.querySecurities(securityDTOs,
          Collections.emptySet(), null);
      if (!securityPrices.isEmpty()) {
        instruments.processResponse(LastpriceExchangeMsg.forRequest(securityDTOs, null),
            LastpriceExchangeMsg.forRequest(securityPrices, null));
        log.debug("Local push pool: found {} security prices", securityPrices.size());
      }
    }

    // Query local push pool for currency pairs (no freshness threshold for own pool)
    List<InstrumentPriceDTO> currencypairDTOs = instruments.getUnfilledCurrencypairDTOs();
    if (!currencypairDTOs.isEmpty()) {
      List<InstrumentPriceDTO> currencypairPrices = pushOpenLastpriceQueryStrategy.queryCurrencypairs(currencypairDTOs,
          Collections.emptySet(), null);
      if (!currencypairPrices.isEmpty()) {
        instruments.processResponse(LastpriceExchangeMsg.forRequest(null, currencypairDTOs),
            LastpriceExchangeMsg.forRequest(null, currencypairPrices));
        log.debug("Local push pool: found {} currencypair prices", currencypairPrices.size());
      }
    }
  }

  /**
   * Updates the GTNetLastprice* push pool tables with connector-fetched prices if this server is AC_PUSH_OPEN. This
   * ensures that prices obtained from connectors are available for remote clients requesting data. The pool answers
   * every peer, so only instruments with the send flag enter it.
   *
   * For each instrument: - If no entry exists in the push pool, creates a new one - If an entry exists but the
   * connector price is newer, updates it - If an entry exists with a newer or equal timestamp, skips it
   *
   * @param securities    list of securities with updated prices from connectors
   * @param currencypairs list of currency pairs with updated prices from connectors
   */
  private void updatePushPoolIfPushOpen(List<Security> securities, List<Currencypair> currencypairs) {
    // Get local GTNet entry
    Integer myGTNetId = globalparametersJpaRepository.getGNetMyEntryID();
    if (myGTNetId == null) {
      return;
    }

    Optional<GNet> myGTNetOpt = gnetJpaRepository.findById(myGTNetId);
    if (myGTNetOpt.isEmpty()) {
      return;
    }

    GNet myGTNet = myGTNetOpt.get();

    // Check if we have an AC_PUSH_OPEN LAST_PRICE entity
    Optional<GNetEntity> lastpriceEntity = myGTNet.getEntityByKind(GTNetExchangeKindType.LAST_PRICE.getValue());
    if (lastpriceEntity.isEmpty()) {
      return;
    }

    AcceptRequestTypes acceptMode = lastpriceEntity.get().getAcceptRequest();
    if (acceptMode != AcceptRequestTypes.AC_PUSH_OPEN) {
      return;
    }

    log.debug("Updating push pool with connector-fetched prices (AC_PUSH_OPEN mode)");

    // Update securities in push pool
    List<Security> sendableSecurities = securities == null ? List.of()
        : securities.stream().filter(PushOpenServerContext::isLastpriceSendable).toList();
    if (!sendableSecurities.isEmpty()) {
      int securityCount = gtNetInstrumentSecurityJpaRepository.updateFromConnectorFetch(sendableSecurities);
      if (securityCount > 0) {
        log.debug("Updated {} securities in push pool", securityCount);
      }
    }

    // Update currency pairs in push pool
    List<Currencypair> sendablePairs = currencypairs == null ? List.of()
        : currencypairs.stream().filter(Currencypair::isGtNetLastpriceSend).toList();
    if (!sendablePairs.isEmpty()) {
      int currencypairCount = gtNetInstrumentCurrencypairJpaRepository.updateFromConnectorFetch(sendablePairs);
      if (currencypairCount > 0) {
        log.debug("Updated {} currency pairs in push pool", currencypairCount);
      }
    }
  }

  /**
   * Triggers async push of updated prices to previously contacted PUSH_OPEN servers if the local server is configured
   * as AC_OPEN (not AC_PUSH_OPEN).
   *
   * This allows AC_OPEN servers to share updated prices with PUSH_OPEN servers that contributed to the exchange. The
   * push is fire-and-forget - this method returns immediately.
   *
   * @param pushContext      context tracking contacted PUSH_OPEN servers and their baseline timestamps
   * @param allSecurities    all securities with final prices
   * @param allCurrencypairs all currency pairs with final prices
   */
  private void triggerAsyncPushIfOpenMode(PushOpenServerContext pushContext, List<Security> allSecurities,
      List<Currencypair> allCurrencypairs) {

    // Check if there are servers to update
    if (pushContext == null || !pushContext.hasServersToUpdate()) {
      log.debug("No PUSH_OPEN servers to update");
      return;
    }

    // Get local GTNet entry
    Integer myGTNetId = globalparametersJpaRepository.getGNetMyEntryID();
    if (myGTNetId == null) {
      return;
    }

    Optional<GNet> myGTNetOpt = gnetJpaRepository.findById(myGTNetId);
    if (myGTNetOpt.isEmpty()) {
      return;
    }

    GNet myGTNet = myGTNetOpt.get();

    // Check if we have a LAST_PRICE entity with AC_OPEN mode
    Optional<GNetEntity> lastpriceEntity = myGTNet.getEntityByKind(GTNetExchangeKindType.LAST_PRICE.getValue());
    if (lastpriceEntity.isEmpty()) {
      return;
    }

    AcceptRequestTypes acceptMode = lastpriceEntity.get().getAcceptRequest();
    if (acceptMode != AcceptRequestTypes.AC_OPEN) {
      // Only AC_OPEN servers push back to PUSH_OPEN servers
      // AC_PUSH_OPEN servers already contribute via their push pool
      log.debug("Local server is not AC_OPEN (mode={}), skipping async push-back", acceptMode);
      return;
    }

    log.info("Triggering async push to {} PUSH_OPEN server(s)", pushContext.getContactedServers().size());
    gtNetLastpricePushService.asyncPushPricesToServers(pushContext, allSecurities, allCurrencypairs);
  }

  private boolean containsSecurity(List<Security> list, Security security) {
    return list.stream().anyMatch(s -> s.getIdSecuritycurrency().equals(security.getIdSecuritycurrency()));
  }

  private boolean containsCurrencypair(List<Currencypair> list, Currencypair currencypair) {
    return list.stream().anyMatch(cp -> cp.getIdSecuritycurrency().equals(currencypair.getIdSecuritycurrency()));
  }

  private boolean needsFilling(InstrumentExchangeSet instruments) {
    return !instruments.isEmpty() && !instruments.allFilled();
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

  /**
   * Result container for security and currency pair lists.
   */
  public static class SecurityCurrency {
    public List<Security> securities;
    public List<Currencypair> currencypairs;

    public SecurityCurrency(final List<Security> securities, final List<Currencypair> currencypairs) {
      this.securities = securities;
      this.currencypairs = currencypairs;
    }
  }
}
