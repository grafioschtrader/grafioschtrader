package grafioschtrader.service;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfig;
import grafiosch.gnet.GNetRequestBudgetService;
import grafiosch.gnet.GNetResponseResult;
import grafiosch.gnet.GNetResponseValidator;
import grafiosch.gnet.GNetTimeoutHelper;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.m2m.GNetMessageHelper;
import grafiosch.m2m.client.BaseDataClient;
import grafiosch.m2m.client.BaseDataClient.SendResult;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GlobalparametersJpaRepository;
import grafioschtrader.connector.ConnectorHelper;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.GTNetMessageCodeType;
import grafioschtrader.gtnet.m2m.model.InstrumentHistoryquoteDTO;
import grafioschtrader.gtnet.model.msg.HistoryquoteCoverageQueryMsg;
import grafioschtrader.gtnet.model.msg.HistoryquoteCoverageQueryMsg.InstrumentIdentifier;
import grafioschtrader.gtnet.model.msg.HistoryquoteCoverageResponseMsg;
import grafioschtrader.gtnet.model.msg.HistoryquoteCoverageResponseMsg.InstrumentCoverageDTO;
import grafioschtrader.gtnet.model.msg.HistoryquoteExchangeMsg;
import grafioschtrader.instrument.SpinOffProviderAdjustment;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import tools.jackson.databind.ObjectMapper;

/**
 * Service for importing historical price data from GTNet peers after security creation.
 *
 * This service orchestrates the historical data import workflow:
 * <ol>
 * <li>Query coverage metadata from all eligible GTNet peers (message code 85)</li>
 * <li>Select the peer with the most historical prices</li>
 * <li>Fetch historical data from the selected peer (message code 80)</li>
 * <li>Fall back to connector if GTNet peers don't have data</li>
 * </ol>
 *
 * @see grafioschtrader.task.exec.GTNetSecurityImportTask
 */
@Service
public class GTNetHistoricalImportService extends BaseGTNetExchangeService {

  private static final Logger log = LoggerFactory.getLogger(GTNetHistoricalImportService.class);

  @Autowired
  private GNetJpaRepository gnetJpaRepository;

  @Autowired
  private GNetResponseValidator responseValidator;

  @Autowired
  private GlobalparametersJpaRepository globalparametersJpaRepository;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private BaseDataClient baseDataClient;

  @Autowired
  private GNetRequestBudgetService gnetRequestBudgetService;

  @Autowired
  private List<IFeedConnector> feedConnectorbeans;

  @Autowired
  private SpinOffProviderAdjustment spinOffProviderAdjustment;

  @Autowired
  private ObjectMapper objectMapper;

  /**
   * Queries all eligible GTNet peers for coverage metadata for the given securities.
   *
   * @param securities list of securities to query coverage for
   * @return map of peer to coverage response, only containing peers that responded successfully
   */
  public Map<GNet, HistoryquoteCoverageResponseMsg> queryCoverageFromPeers(List<Security> securities) {
    if (!globalparametersJpaRepository.isGNetOperational() || securities == null || securities.isEmpty()) {
      return Collections.emptyMap();
    }

    // Build coverage query
    List<InstrumentIdentifier> securityIdentifiers = securities.stream()
        .filter(s -> s.getIsin() != null && s.getCurrency() != null)
        .map(s -> InstrumentIdentifier.forSecurity(s.getIsin(), s.getCurrency())).toList();

    if (securityIdentifiers.isEmpty()) {
      return Collections.emptyMap();
    }

    HistoryquoteCoverageQueryMsg query = HistoryquoteCoverageQueryMsg.forQuery(securityIdentifiers, null);

    // Get eligible peers (PUSH_OPEN and OPEN)
    List<GNet> peers = getEligiblePeers();
    if (peers.isEmpty()) {
      return Collections.emptyMap();
    }

    log.info("Querying {} GTNet peers for coverage of {} securities", peers.size(), securityIdentifiers.size());

    Map<GNet, HistoryquoteCoverageResponseMsg> results = new HashMap<>();

    for (GNet peer : peers) {
      try {
        HistoryquoteCoverageResponseMsg response = queryCoverageFromPeer(peer, query);
        if (response != null && !response.isEmpty()) {
          results.put(peer, response);
        }
      } catch (Exception e) {
        log.warn("Failed to query coverage from {}: {}", peer.getDomainRemoteName(), e.getMessage());
      }
    }

    log.info("Received coverage responses from {} peers", results.size());
    return results;
  }

  /**
   * Selects the peer with the most historical prices of a security. Peers with the same number of prices are ranked by
   * the days between their first and last price.
   *
   * @param coverageByPeer map of peer to coverage response
   * @param isin           the ISIN to look up
   * @param currency       the currency to look up
   * @return the best peer selection, or null if no peer has coverage
   */
  public PeerSelection selectBestPeer(Map<GNet, HistoryquoteCoverageResponseMsg> coverageByPeer, String isin,
      String currency) {
    if (coverageByPeer == null || coverageByPeer.isEmpty() || isin == null || currency == null) {
      return null;
    }

    String key = isin + ":" + currency;
    PeerSelection best = null;
    int bestRecordCount = 0;

    for (Map.Entry<GNet, HistoryquoteCoverageResponseMsg> entry : coverageByPeer.entrySet()) {
      GNet peer = entry.getKey();
      Map<String, InstrumentCoverageDTO> coverageMap = entry.getValue().buildCoverageMap();
      InstrumentCoverageDTO coverage = coverageMap.get(key);

      if (coverage != null && coverage.isAvailable()) {
        long coverageDays = coverage.getCoverageDays();
        int recordCount = coverage.getRecordCount();
        if (best == null || recordCount > bestRecordCount
            || recordCount == bestRecordCount && coverageDays > best.coverageDays) {
          bestRecordCount = recordCount;
          best = new PeerSelection(peer, coverage.getMinDate(), coverage.getMaxDate(), coverageDays);
        }
      }
    }

    if (best != null) {
      log.debug("Selected peer {} for {}: {} days coverage from {} to {}", best.peer.getDomainRemoteName(), key,
          best.coverageDays, best.minDate, best.maxDate);
    }

    return best;
  }

  /**
   * Fetches historical price data from a specific GTNet peer. As with the regular load of a security, prices before its
   * active-from date are not taken over: they belong to a predecessor, for example the one before an ISIN change.
   *
   * @param peer     the peer to fetch from
   * @param security the security to fetch data for
   * @param fromDate the start date (inclusive)
   * @param toDate   the end date (inclusive)
   * @return list of historyquotes, or empty list if fetch failed
   */
  public List<Historyquote> fetchFromPeer(GNet peer, Security security, LocalDate fromDate, LocalDate toDate) {
    if (peer == null || security == null || security.getIsin() == null) {
      return Collections.emptyList();
    }

    GNetConfig config = peer.getGnetConfig();
    if (config == null || !config.isAuthorizedRemoteEntry()) {
      log.debug("Skipping unauthorized peer: {}", peer.getDomainRemoteName());
      return Collections.emptyList();
    }

    LocalDate firstDate = fromDate.isBefore(security.getActiveFromDate()) ? security.getActiveFromDate() : fromDate;
    if (firstDate.isAfter(toDate)) {
      return Collections.emptyList();
    }

    // Build request
    InstrumentHistoryquoteDTO requestDto = InstrumentHistoryquoteDTO.forSecurityRequest(security.getIsin(),
        security.getCurrency(), firstDate, toDate);
    HistoryquoteExchangeMsg request = HistoryquoteExchangeMsg.forRequest(List.of(requestDto), null);

    // Get local GTNet entry for source identification
    Integer myGTNetId = GNetMessageHelper.getGNetMyEntryIDOrThrow(globalparametersJpaRepository);
    GNet myGTNet = gnetJpaRepository.findById(myGTNetId)
        .orElseThrow(() -> new IllegalStateException("Local GTNet entry not found: " + myGTNetId));

    // Build envelope
    MessageEnvelope envelope = MessageEnvelope.forExchange(myGTNet,
        GTNetMessageCodeType.GT_NET_HISTORYQUOTE_EXCHANGE_SEL_C.getValue(), objectMapper.valueToTree(request));

    log.debug("Fetching historyquotes from {} for {} ({}) from {} to {}", peer.getDomainRemoteName(),
        security.getIsin(), security.getCurrency(), firstDate, toDate);

    // Send request
    if (!gnetRequestBudgetService.chargeOutgoing(peer, envelope.messageCode)) {
      return Collections.emptyList();
    }

    SendResult result = baseDataClient.sendToMsgWithStatus(config.getTokenRemote(), peer.getDomainRemoteName(),
        envelope, GNetTimeoutHelper.resolveTimeout(peer, globalparametersJpaRepository));

    if (result.isFailed()) {
      log.warn("Failed to fetch historyquotes from {}: HTTP {}", peer.getDomainRemoteName(), result.httpStatusCode());
      return Collections.emptyList();
    }

    GNetResponseResult<HistoryquoteExchangeMsg> outcome = responseValidator.validate(result.response(),
        Set.of(GTNetMessageCodeType.GT_NET_HISTORYQUOTE_EXCHANGE_RESPONSE_S.getValue()), HistoryquoteExchangeMsg.class,
        "Historical price import from " + peer.getDomainRemoteName());
    if (!outcome.isSuccess()) {
      return Collections.emptyList();
    }

    try {
      HistoryquoteExchangeMsg responsePayload = outcome.payloadOrNull();
      if (responsePayload == null || responsePayload.securities == null || responsePayload.securities.isEmpty()) {
        return Collections.emptyList();
      }

      List<Historyquote> historyquotes = toHistoryquotes(security, requestDto, responsePayload);
      log.info("Received {} historyquotes from {} for {}", historyquotes.size(), peer.getDomainRemoteName(),
          security.getIsin());
      return historyquotes;

    } catch (Exception e) {
      log.error("Failed to parse historyquote response from {}: {}", peer.getDomainRemoteName(), e.getMessage());
      return Collections.emptyList();
    }
  }

  /**
   * Takes the requested prices of the requested security out of an answer. Prices of another instrument and dates
   * outside the requested period are not used, whatever else the peer sends.
   *
   * @param security the security the prices are for
   * @param request  the request with ISIN, currency and period
   * @param response the answer of the peer
   * @return the prices to store, each date once
   */
  static List<Historyquote> toHistoryquotes(Security security, InstrumentHistoryquoteDTO request,
      HistoryquoteExchangeMsg response) {
    return response.getSecuritiesWithData().stream().filter(dto -> dto.getKey().equals(request.getKey())).findFirst()
        .map(dto -> dto.recordsWithin(request.getFromDate(), request.getToDate())).orElse(List.of()).stream()
        .map(record -> {
          Historyquote hq = new Historyquote();
          hq.setIdSecuritycurrency(security.getIdSecuritycurrency());
          hq.setDate(record.getDate());
          hq.setOpen(record.getOpen());
          hq.setHigh(record.getHigh());
          hq.setLow(record.getLow());
          hq.setClose(record.getClose());
          hq.setVolume(record.getVolume());
          hq.resetNonPositiveOhlcvToNull();
          return hq;
        }).toList();
  }

  /**
   * Falls back to using the configured connector to load historical data.
   *
   * @param security the security to load data for
   * @return true if data was successfully loaded via connector, false otherwise
   */
  public boolean fallbackToConnector(Security security) {
    if (security == null || security.getIdConnectorHistory() == null) {
      return false;
    }

    IFeedConnector connector = ConnectorHelper.getConnectorByConnectorId(feedConnectorbeans,
        security.getIdConnectorHistory(), IFeedConnector.FeedSupport.FS_HISTORY);

    if (connector == null) {
      log.debug("No history connector found for security {}", security.getIdSecuritycurrency());
      return false;
    }

    try {
      LocalDate startDate = security.getActiveFromDate();
      LocalDate endDate = LocalDate.now();

      // Directly call the connector's method to get historical quotes
      List<Historyquote> quotes = fromActiveDate(security, spinOffProviderAdjustment.revert(security,
          connector.getEodSecurityHistory(security, startDate, endDate), connector));

      if (!quotes.isEmpty()) {
        // Set idSecuritycurrency on each quote
        quotes.forEach(hq -> hq.setIdSecuritycurrency(security.getIdSecuritycurrency()));

        // Save quotes
        historyquoteJpaRepository.saveAll(quotes);
        log.info("Loaded {} historyquotes via connector for security {}", quotes.size(),
            security.getIdSecuritycurrency());
        return true;
      }
    } catch (Exception e) {
      log.warn("Connector fallback failed for security {}: {}", security.getIdSecuritycurrency(), e.getMessage());
    }

    return false;
  }

  /**
   * Leaves out the prices before the active-from date, because some providers deliver more than the requested period.
   *
   * @param security the security the prices are for
   * @param quotes   the delivered prices, may be null
   * @return the prices to store
   */
  static List<Historyquote> fromActiveDate(Security security, List<Historyquote> quotes) {
    return quotes == null ? List.of()
        : quotes.stream().filter(quote -> !quote.getDate().isBefore(security.getActiveFromDate())).toList();
  }

  /**
   * Queries coverage metadata from a single peer.
   */
  private HistoryquoteCoverageResponseMsg queryCoverageFromPeer(GNet peer, HistoryquoteCoverageQueryMsg query) {
    GNetConfig config = peer.getGnetConfig();
    if (config == null || !config.isAuthorizedRemoteEntry()) {
      log.debug("Skipping unauthorized peer: {}", peer.getDomainRemoteName());
      return null;
    }

    Integer myGTNetId = GNetMessageHelper.getGNetMyEntryIDOrThrow(globalparametersJpaRepository);
    GNet myGTNet = gnetJpaRepository.findById(myGTNetId)
        .orElseThrow(() -> new IllegalStateException("Local GTNet entry not found: " + myGTNetId));

    MessageEnvelope envelope = MessageEnvelope.forExchange(myGTNet,
        GTNetMessageCodeType.GT_NET_HISTORYQUOTE_COVERAGE_SEL_C.getValue(), objectMapper.valueToTree(query));

    if (!gnetRequestBudgetService.chargeOutgoing(peer, envelope.messageCode)) {
      return null;
    }

    SendResult result = baseDataClient.sendToMsgWithStatus(config.getTokenRemote(), peer.getDomainRemoteName(),
        envelope, GNetTimeoutHelper.resolveTimeout(peer, globalparametersJpaRepository));

    if (result.isFailed()) {
      log.debug("Coverage query to {} failed: HTTP {}", peer.getDomainRemoteName(), result.httpStatusCode());
      return null;
    }

    MessageEnvelope response = result.response();
    if (response == null
        || response.messageCode != GTNetMessageCodeType.GT_NET_HISTORYQUOTE_COVERAGE_RESPONSE_S.getValue()
        || response.payload == null || response.payload.isNull()) {
      log.debug("Ignoring invalid coverage response from {}: code={}", peer.getDomainRemoteName(),
          response != null ? response.messageCode : null);
      return null;
    }

    try {
      return objectMapper.treeToValue(response.payload, HistoryquoteCoverageResponseMsg.class);
    } catch (Exception e) {
      log.warn("Failed to parse coverage response from {}: {}", peer.getDomainRemoteName(), e.getMessage());
      return null;
    }
  }

  /**
   * Gets all eligible peers for historical data queries (PUSH_OPEN and OPEN).
   */
  private List<GNet> getEligiblePeers() {
    Integer myEntryId = globalparametersJpaRepository.getGNetMyEntryID();
    List<GNet> peers = new ArrayList<>();

    // Add PUSH_OPEN suppliers
    peers.addAll(gnetJpaRepository.findHistoryquotePushOpenSuppliers());

    // Add OPEN suppliers
    peers.addAll(gnetJpaRepository.findHistoryquoteOpenSuppliers());

    // Exclude own entry
    if (myEntryId != null) {
      peers.removeIf(p -> p.getIdGNet().equals(myEntryId));
    }

    return peers;
  }

  /**
   * Result of peer selection for historical data fetch.
   */
  public static class PeerSelection {
    public final GNet peer;
    public final LocalDate minDate;
    public final LocalDate maxDate;
    public final long coverageDays;

    public PeerSelection(GNet peer, LocalDate minDate, LocalDate maxDate, long coverageDays) {
      this.peer = peer;
      this.minDate = minDate;
      this.maxDate = maxDate;
      this.coverageDays = coverageDays;
    }
  }
}
