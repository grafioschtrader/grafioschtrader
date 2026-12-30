package grafioschtrader.service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.entities.GNetEntity;
import grafiosch.entities.GNetSupplierDetail;
import grafiosch.gnet.GNetRequestBudgetService;
import grafiosch.gnet.GNetResponseResult;
import grafiosch.gnet.GNetResponseValidator;
import grafiosch.gnet.GNetTime;
import grafiosch.gnet.GNetTimeoutHelper;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.m2m.GNetMessageHelper;
import grafiosch.m2m.client.BaseDataClient;
import grafiosch.m2m.client.BaseDataClient.SendResult;
import grafiosch.repository.GNetConfigJpaRepository;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GNetSupplierDetailJpaRepository;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafioschtrader.dto.IHistoryquoteQuality;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.GTNetSupplierDetailHist;
import grafioschtrader.entities.GTNetSupplierDetailLast;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.gtnet.GTNetExchangeKindType;
import grafioschtrader.gtnet.GTNetMessageCodeType;
import grafioschtrader.gtnet.model.msg.ExchangeSyncMsg;
import grafioschtrader.gtnet.model.msg.ExchangeSyncMsg.ExchangeSyncItem;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.GTNetSupplierDetailHistJpaRepository;
import grafioschtrader.repository.GTNetSupplierDetailLastJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import tools.jackson.databind.ObjectMapper;

/**
 * Service for synchronizing GTNetExchange configurations between GTNet peers.
 *
 * Handles the bidirectional exchange of which instruments each server is willing to share price data for, and updates
 * GNetSupplierDetail accordingly.
 *
 * <h3>Flow for AC_OPEN Bidirectional Exchange</h3>
 * <ol>
 * <li>Local server sends GT_NET_EXCHANGE_SYNC_SEL_RR_C with changed GTNetExchange items since last sync</li>
 * <li>Remote server updates its GNetSupplierDetail based on received items</li>
 * <li>Remote server responds GT_NET_EXCHANGE_SYNC_RESPONSE_S with its own changed items</li>
 * <li>Local server updates its GNetSupplierDetail based on response</li>
 * </ol>
 *
 * The items travel in as many requests as the limit published by the peer demands, because a peer refuses a longer list
 * as a whole and counts it as a violation.
 */
@Service
public class GTNetExchangeSyncService {

  private static final Logger log = LoggerFactory.getLogger(GTNetExchangeSyncService.class);

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  private GNetResponseValidator responseValidator;

  @Autowired
  private GNetSupplierDetailJpaRepository gnetSupplierDetailJpaRepository;

  @Autowired
  private GTNetSupplierDetailHistJpaRepository gtNetSupplierDetailHistJpaRepository;

  @Autowired
  private GTNetSupplierDetailLastJpaRepository gtNetSupplierDetailLastJpaRepository;

  @Autowired
  private GNetConfigJpaRepository gnetConfigJpaRepository;

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  private BaseDataClient baseDataClient;

  @Autowired
  private GNetRequestBudgetService gnetRequestBudgetService;

  @Autowired
  private ObjectMapper objectMapper;

  /**
   * Synchronizes exchange configuration with a single peer using incremental mode.
   *
   * @param peer           the remote GTNet server
   * @param sinceTimestamp only include changes after this timestamp
   * @return true if sync was successful
   */
  public boolean syncWithPeer(GNet peer, LocalDateTime sinceTimestamp) {
    return syncWithPeer(peer, sinceTimestamp, false);
  }

  /**
   * Synchronizes exchange configuration with a single peer.
   *
   * @param peer           the remote GTNet server
   * @param sinceTimestamp only include changes after this timestamp (ignored in full recreation mode)
   * @param fullRecreation if true, ignores timestamp and recreates all GNetSupplierDetail entries for this peer
   * @return true if sync was successful
   */
  @Transactional
  public boolean syncWithPeer(GNet peer, LocalDateTime sinceTimestamp, boolean fullRecreation) {
    GNetConfig config = peer.getGnetConfig();
    if (config == null) {
      log.debug("Skipping peer without config: {}", peer.getDomainRemoteName());
      return false;
    }

    // Build request with local items (all items in full recreation mode, changed items otherwise)
    List<ExchangeSyncItem> itemsToSend = fullRecreation ? getAllExchangeItems()
        : getChangedExchangeItems(sinceTimestamp);
    List<ExchangeSyncMsg> requests = splitIntoRequests(peer, fullRecreation ? null : sinceTimestamp, itemsToSend);

    // Get local GTNet entry
    Integer myGTNetId = GNetMessageHelper.getGNetMyEntryIDOrThrow(globalparametersJpaRepository);
    GNet myGTNet = gnetJpaRepository.findById(myGTNetId)
        .orElseThrow(() -> new IllegalStateException("Local GTNet entry not found"));

    log.debug("Sending exchange sync to {} with {} items in {} requests (fullRecreation={})",
        peer.getDomainRemoteName(), itemsToSend.size(), requests.size(), fullRecreation);

    // The first refused or unanswered request ends the run: the following ones would only meet the same refusal.
    for (int i = 0; i < requests.size(); i++) {
      if (!sendRequest(peer, config, myGTNet, requests.get(i), fullRecreation && i == 0)) {
        return false;
      }
    }
    return true;
  }

  /**
   * Distributes the items over requests that stay within the limit the peer publishes.
   *
   * <p>
   * Every request is answered with the changes of the peer since the timestamp it carries. Only the first one asks for
   * them, the others carry a timestamp in the future, so that the peer does not repeat its whole list per request.
   * There is always at least one request, since the changes of the peer are wanted even without own items.
   * </p>
   *
   * @param peer           the remote GTNet server
   * @param sinceTimestamp the timestamp since when changes of the peer are wanted, null for all
   * @param items          the items to send
   * @return the requests in the order in which they are sent
   */
  static List<ExchangeSyncMsg> splitIntoRequests(GNet peer, LocalDateTime sinceTimestamp,
      List<ExchangeSyncItem> items) {
    int limit = Objects.requireNonNullElse(smallestSyncableMaxLimit(peer), GNetEntity.DEFAULT_MAX_LIMIT);
    List<ExchangeSyncMsg> requests = new ArrayList<>();
    requests.add(ExchangeSyncMsg.forRequest(sinceTimestamp, items.subList(0, Math.min(limit, items.size()))));
    LocalDateTime noFurtherChanges = GNetTime.now().plusDays(1);
    for (int from = limit; from < items.size(); from += limit) {
      requests.add(
          ExchangeSyncMsg.forRequest(noFurtherChanges, items.subList(from, Math.min(from + limit, items.size()))));
    }
    return requests;
  }

  /**
   * The tightest bound an instance publishes for any syncable kind.
   *
   * <p>
   * A sync request is not per kind, so there is no single entity to read the limit from. Sender and receiver both take
   * the smallest, which keeps the bound consistent with what a peer is told it may send for the most restricted kind.
   * </p>
   *
   * @param gnet the GTNet entry of the receiving instance
   * @return the smallest configured maxLimit, or null when no syncable entity is configured
   */
  public static Short smallestSyncableMaxLimit(GNet gnet) {
    return Arrays.stream(GTNetExchangeKindType.values()).filter(GTNetExchangeKindType::isSyncable)
        .map(kind -> gnet.getEntityByKind(kind.getValue()).map(GNetEntity::getMaxLimit).orElse(null))
        .filter(Objects::nonNull).min(Short::compareTo).orElse(null);
  }

  /**
   * Sends one request and stores the supplier details of its answer.
   *
   * @param peer            the remote GTNet server
   * @param config          the configuration of the connection with the peer
   * @param myGTNet         the local GTNet entry
   * @param requestPayload  the items and the timestamp to send
   * @param recreateDetails true to replace all supplier details of the peer by the answer, false to update them
   * @return true if the peer answered and the answer was processed
   */
  private boolean sendRequest(GNet peer, GNetConfig config, GNet myGTNet, ExchangeSyncMsg requestPayload,
      boolean recreateDetails) {
    MessageEnvelope requestEnvelope = MessageEnvelope.forExchange(myGTNet,
        GTNetMessageCodeType.GT_NET_EXCHANGE_SYNC_SEL_RR_C.getValue(), objectMapper.valueToTree(requestPayload));

    if (!gnetRequestBudgetService.chargeOutgoing(peer, requestEnvelope.messageCode)) {
      return false;
    }

    SendResult result = baseDataClient.sendToMsgWithStatus(config.getTokenRemote(), peer.getDomainRemoteName(),
        requestEnvelope, GNetTimeoutHelper.resolveTimeout(peer, globalparametersJpaRepository));

    if (result.isFailed()) {
      if (result.httpError()) {
        log.warn("Peer {} returned HTTP error {} for exchange sync", peer.getDomainRemoteName(),
            result.httpStatusCode());
      } else {
        log.warn("Peer {} is unreachable for exchange sync", peer.getDomainRemoteName());
      }
      return false;
    }

    // An empty body is only an empty result set when the peer actually answered the exchange sync. Treating any empty
    // body as "successful but no data" reported a refused sync as a completed one, and the window it covered was then
    // never offered again.
    GNetResponseResult<ExchangeSyncMsg> outcome = responseValidator.validate(result.response(),
        Set.of(GTNetMessageCodeType.GT_NET_EXCHANGE_SYNC_RESPONSE_S.getValue()), ExchangeSyncMsg.class,
        "Exchange sync with " + peer.getDomainRemoteName());
    if (!outcome.isSuccess()) {
      return false;
    }
    if (outcome.payloadOrNull() == null) {
      log.debug("No exchange sync data received from {}", peer.getDomainRemoteName());
      return true;
    }

    try {
      ExchangeSyncMsg responsePayload = outcome.payloadOrNull();
      if (recreateDetails) {
        recreateSupplierDetails(peer, responsePayload.items);
      } else {
        updateSupplierDetails(peer, responsePayload.items);
      }
      log.info("Exchange sync with {}: sent {}, received {} (recreateDetails={})", peer.getDomainRemoteName(),
          requestPayload.getItemCount(), responsePayload.getItemCount(), recreateDetails);
      return true;
    } catch (Exception e) {
      log.error("Failed to parse exchange sync response from {}", peer.getDomainRemoteName(), e);
      return false;
    }
  }

  /**
   * Gets exchange items that have changed since the given timestamp. Populates history/intra settings fields based on
   * send flags.
   *
   * @param sinceTimestamp the timestamp after which to find changes
   * @return list of exchange sync items with send flags and settings enabled
   */
  public List<ExchangeSyncItem> getChangedExchangeItems(LocalDateTime sinceTimestamp) {
    List<ExchangeSyncItem> items = new java.util.ArrayList<>();

    // Get changed securities with GTNet send enabled
    List<Security> changedSecurities = securityJpaRepository
        .findByGtNetLastModifiedTimeAfterAndIsinIsNotNull(sinceTimestamp);
    for (Security security : changedSecurities) {
      if (security.isGtNetLastpriceSend() || security.isGtNetHistoricalSend()) {
        ExchangeSyncItem item = ExchangeSyncItem.forSecurity(security.getIsin(), security.getCurrency(),
            security.isGtNetLastpriceSend(), security.isGtNetHistoricalSend());
        populateSettingsFromSecuritycurrency(item, security);
        items.add(item);
      }
    }

    // Get changed currency pairs with GTNet send enabled
    List<Currencypair> changedCurrencypairs = currencypairJpaRepository
        .findByGtNetLastModifiedTimeAfter(sinceTimestamp);
    for (Currencypair cp : changedCurrencypairs) {
      if (cp.isGtNetLastpriceSend() || cp.isGtNetHistoricalSend()) {
        ExchangeSyncItem item = ExchangeSyncItem.forCurrencypair(cp.getFromCurrency(), cp.getToCurrency(),
            cp.isGtNetLastpriceSend(), cp.isGtNetHistoricalSend());
        populateSettingsFromSecuritycurrency(item, cp);
        items.add(item);
      }
    }

    return items;
  }

  /**
   * Gets ALL exchange items with send flags enabled, ignoring timestamps. Populates history/intra settings fields based
   * on send flags. Used for full recreation mode where all eligible instruments are synchronized.
   *
   * @return list of all exchange sync items with at least one send flag enabled
   */
  public List<ExchangeSyncItem> getAllExchangeItems() {
    List<ExchangeSyncItem> items = new java.util.ArrayList<>();

    // All securities with GTNet send enabled
    List<Security> allSecurities = securityJpaRepository.findAllWithGtNetSendEnabled();
    for (Security security : allSecurities) {
      ExchangeSyncItem item = ExchangeSyncItem.forSecurity(security.getIsin(), security.getCurrency(),
          security.isGtNetLastpriceSend(), security.isGtNetHistoricalSend());
      populateSettingsFromSecuritycurrency(item, security);
      items.add(item);
    }

    // All currency pairs with GTNet send enabled
    List<Currencypair> allCurrencypairs = currencypairJpaRepository.findAllWithGtNetSendEnabled();
    for (Currencypair cp : allCurrencypairs) {
      ExchangeSyncItem item = ExchangeSyncItem.forCurrencypair(cp.getFromCurrency(), cp.getToCurrency(),
          cp.isGtNetLastpriceSend(), cp.isGtNetHistoricalSend());
      populateSettingsFromSecuritycurrency(item, cp);
      items.add(item);
    }

    return items;
  }

  /**
   * Populates the history and intra settings fields on an ExchangeSyncItem from the Securitycurrency entity.
   *
   * @param item the sync item to populate
   * @param sc   the security or currency pair entity
   */
  private void populateSettingsFromSecuritycurrency(ExchangeSyncItem item, Securitycurrency<?> sc) {
    if (item.lastpriceSend) {
      item.retryIntraLoad = sc.getRetryIntraLoad();
      item.sTimestamp = sc.getSTimestamp();
    }
    if (item.historicalSend) {
      item.retryHistoryLoad = sc.getRetryHistoryLoad();
      try {
        IHistoryquoteQuality quality = historyquoteJpaRepository
            .getMissingsDaysCountByIdSecurity(sc.getIdSecuritycurrency());
        if (quality != null) {
          if (quality.getMinDate() != null) {
            item.historyMinDate = quality.getMinDate().toString();
          }
          if (quality.getMaxDate() != null) {
            item.historyMaxDate = quality.getMaxDate().toString();
          }
          item.ohlPercentage = quality.getOhlPercentage();
        }
      } catch (Exception e) {
        log.debug("Could not load history quality for {}: {}", sc.getIdSecuritycurrency(), e.getMessage());
      }
    }
  }

  /**
   * Recreates ALL GNetSupplierDetail entries for a peer. Deletes all existing entries first, then creates new ones from
   * response items. Used for full recreation mode to ensure complete synchronization.
   *
   * @param supplier the remote GTNet server that sent the items
   * @param items    the list of exchange sync items from the remote server
   */
  @Transactional
  public void recreateSupplierDetails(GNet supplier, List<ExchangeSyncItem> items) {
    GNetConfig config = supplier.getGnetConfig();
    if (config == null) {
      log.warn("No config found for supplier {}", supplier.getDomainRemoteName());
      return;
    }

    // Delete all existing supplier details for this peer (ON DELETE CASCADE cleans up child tables)
    gnetSupplierDetailJpaRepository.deleteByIdGNet(config.getIdGNet());
    gnetSupplierDetailJpaRepository.flush();
    log.debug("Deleted existing supplier details for {}", supplier.getDomainRemoteName());

    int created = 0;

    // Create new entries from response items
    if (items != null) {
      for (ExchangeSyncItem item : items) {
        try {
          Securitycurrency<?> sc = findSecuritycurrency(item);
          if (sc == null) {
            log.debug("Instrument not found locally: {}", item.getKey());
            continue;
          }

          // Create entry for lastprice if enabled
          if (item.lastpriceSend) {
            createSupplierDetailWithSettings(config, sc, GTNetExchangeKindType.LAST_PRICE, item);
            created++;
          }

          // Create entry for historical if enabled
          if (item.historicalSend) {
            createSupplierDetailWithSettings(config, sc, GTNetExchangeKindType.HISTORICAL_PRICES, item);
            created++;
          }
        } catch (Exception e) {
          log.warn("Failed to create supplier detail for {}: {}", item.getKey(), e.getMessage());
        }
      }
    }

    // Update supplier's last update timestamp
    config.setSupplierLastUpdate(java.time.LocalDateTime.now());
    gnetConfigJpaRepository.save(config);

    log.debug("Recreated supplier details for {}: {} entries created", supplier.getDomainRemoteName(), created);
  }

  /**
   * Creates a new GNetSupplierDetail entry with its child settings entity.
   *
   * @param config     the GTNet config for the supplier
   * @param sc         the security or currency pair
   * @param entityKind the entity kind (LAST_PRICE or HISTORICAL_PRICES)
   * @param item       the sync item containing settings data
   */
  private void createSupplierDetailWithSettings(GNetConfig config, Securitycurrency<?> sc,
      GTNetExchangeKindType entityKind, ExchangeSyncItem item) {
    GNetSupplierDetail detail = new GNetSupplierDetail();
    detail.setGnetConfig(config);
    detail.setIdEntity(sc.getIdSecuritycurrency());
    detail.setEntityKind(entityKind.getValue());
    detail = gnetSupplierDetailJpaRepository.save(detail);

    saveChildSettings(detail, entityKind, item);
  }

  /**
   * Saves the appropriate child settings entity for a supplier detail.
   *
   * @param detail     the saved supplier detail (with generated ID)
   * @param entityKind the entity kind determining which child table to use
   * @param item       the sync item containing the settings values
   */
  private void saveChildSettings(GNetSupplierDetail detail, GTNetExchangeKindType entityKind, ExchangeSyncItem item) {
    if (entityKind == GTNetExchangeKindType.HISTORICAL_PRICES) {
      GTNetSupplierDetailHist hist = new GTNetSupplierDetailHist(detail.getIdGNetSupplierDetail());
      hist.setRetryHistoryLoad(item.retryHistoryLoad != null ? item.retryHistoryLoad : 0);
      if (item.historyMinDate != null) {
        hist.setHistoryMinDate(java.time.LocalDate.parse(item.historyMinDate));
      }
      if (item.historyMaxDate != null) {
        hist.setHistoryMaxDate(java.time.LocalDate.parse(item.historyMaxDate));
      }
      hist.setOhlPercentage(item.ohlPercentage);
      gtNetSupplierDetailHistJpaRepository.save(hist);
    } else if (entityKind == GTNetExchangeKindType.LAST_PRICE) {
      GTNetSupplierDetailLast last = new GTNetSupplierDetailLast(detail.getIdGNetSupplierDetail());
      last.setRetryIntraLoad(item.retryIntraLoad != null ? item.retryIntraLoad : 0);
      last.setSTimestamp(item.sTimestamp);
      gtNetSupplierDetailLastJpaRepository.save(last);
    }
  }

  /**
   * Updates GNetSupplierDetail entries based on received sync items from a remote peer.
   *
   * For each item:
   * <ul>
   * <li>If lastpriceSend is true, create/update supplier detail for INTRADAY</li>
   * <li>If lastpriceSend is false, delete supplier detail for INTRADAY (if exists)</li>
   * <li>If historicalSend is true, create/update supplier detail for HISTORICAL</li>
   * <li>If historicalSend is false, delete supplier detail for HISTORICAL (if exists)</li>
   * </ul>
   *
   * @param supplier the remote GTNet server that sent the items
   * @param items    the list of exchange sync items from the remote server
   */
  @Transactional
  public void updateSupplierDetails(GNet supplier, List<ExchangeSyncItem> items) {
    if (items == null || items.isEmpty()) {
      return;
    }

    GNetConfig config = supplier.getGnetConfig();
    if (config == null) {
      log.warn("No config found for supplier {}", supplier.getDomainRemoteName());
      return;
    }

    int created = 0;
    int deleted = 0;

    for (ExchangeSyncItem item : items) {
      try {
        Securitycurrency<?> sc = findSecuritycurrency(item);
        if (sc == null) {
          log.debug("Instrument not found locally: {}", item.getKey());
          continue;
        }

        // Handle intraday entity kind
        if (item.lastpriceSend) {
          if (upsertSupplierDetail(config, sc, GTNetExchangeKindType.LAST_PRICE, item)) {
            created++;
          }
        } else {
          if (deleteSupplierDetail(config, sc, GTNetExchangeKindType.LAST_PRICE)) {
            deleted++;
          }
        }

        // Handle historical entity kind
        if (item.historicalSend) {
          if (upsertSupplierDetail(config, sc, GTNetExchangeKindType.HISTORICAL_PRICES, item)) {
            created++;
          }
        } else {
          if (deleteSupplierDetail(config, sc, GTNetExchangeKindType.HISTORICAL_PRICES)) {
            deleted++;
          }
        }
      } catch (Exception e) {
        log.warn("Failed to update supplier detail for {}: {}", item.getKey(), e.getMessage());
      }
    }

    // Update supplier's last update timestamp
    config.setSupplierLastUpdate(java.time.LocalDateTime.now());
    gnetConfigJpaRepository.save(config);

    log.debug("Updated supplier details for {}: {} created/updated, {} deleted", supplier.getDomainRemoteName(),
        created, deleted);
  }

  /**
   * Finds a security or currency pair by the sync item's identifying fields.
   */
  private Securitycurrency<?> findSecuritycurrency(ExchangeSyncItem item) {
    if (item.isSecurity()) {
      return securityJpaRepository.findByIsinAndCurrency(item.isin, item.currency);
    } else if (item.isCurrencypair()) {
      return currencypairJpaRepository.findByFromCurrencyAndToCurrency(item.currency, item.toCurrency);
    }
    return null;
  }

  /**
   * Creates or updates a GNetSupplierDetail entry with its child settings.
   *
   * @return true if a new entry was created, false if updated
   */
  private boolean upsertSupplierDetail(GNetConfig config, Securitycurrency<?> sc, GTNetExchangeKindType entityKind,
      ExchangeSyncItem item) {
    Optional<GNetSupplierDetail> existing = findSupplierDetail(config, sc, entityKind);
    if (existing.isPresent()) {
      // Update existing child settings
      updateChildSettings(existing.get(), entityKind, item);
      return false;
    }

    createSupplierDetailWithSettings(config, sc, entityKind, item);
    return true;
  }

  /**
   * Updates child settings for an existing supplier detail.
   */
  private void updateChildSettings(GNetSupplierDetail detail, GTNetExchangeKindType entityKind, ExchangeSyncItem item) {
    Integer detailId = detail.getIdGNetSupplierDetail();
    if (entityKind == GTNetExchangeKindType.HISTORICAL_PRICES) {
      GTNetSupplierDetailHist hist = gtNetSupplierDetailHistJpaRepository.findById(detailId)
          .orElse(new GTNetSupplierDetailHist(detailId));
      hist.setRetryHistoryLoad(item.retryHistoryLoad != null ? item.retryHistoryLoad : 0);
      if (item.historyMinDate != null) {
        hist.setHistoryMinDate(java.time.LocalDate.parse(item.historyMinDate));
      }
      if (item.historyMaxDate != null) {
        hist.setHistoryMaxDate(java.time.LocalDate.parse(item.historyMaxDate));
      }
      hist.setOhlPercentage(item.ohlPercentage);
      gtNetSupplierDetailHistJpaRepository.save(hist);
    } else if (entityKind == GTNetExchangeKindType.LAST_PRICE) {
      GTNetSupplierDetailLast last = gtNetSupplierDetailLastJpaRepository.findById(detailId)
          .orElse(new GTNetSupplierDetailLast(detailId));
      last.setRetryIntraLoad(item.retryIntraLoad != null ? item.retryIntraLoad : 0);
      last.setSTimestamp(item.sTimestamp);
      gtNetSupplierDetailLastJpaRepository.save(last);
    }
  }

  /**
   * Deletes a GNetSupplierDetail entry if it exists. ON DELETE CASCADE handles child cleanup.
   *
   * @return true if an entry was deleted
   */
  private boolean deleteSupplierDetail(GNetConfig config, Securitycurrency<?> sc, GTNetExchangeKindType entityKind) {
    Optional<GNetSupplierDetail> existing = findSupplierDetail(config, sc, entityKind);
    if (existing.isPresent()) {
      gnetSupplierDetailJpaRepository.delete(existing.get());
      return true;
    }
    return false;
  }

  /**
   * Finds a supplier detail by config, securitycurrency, and entity kind.
   */
  private Optional<GNetSupplierDetail> findSupplierDetail(GNetConfig config, Securitycurrency<?> sc,
      GTNetExchangeKindType entityKind) {
    return gnetSupplierDetailJpaRepository.findAll().stream()
        .filter(d -> d.getGnetConfig() != null && d.getGnetConfig().getIdGNet().equals(config.getIdGNet())
            && sc.getIdSecuritycurrency().equals(d.getIdEntity()) && d.getEntityKind() == entityKind.getValue())
        .findFirst();
  }
}
