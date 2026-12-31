package grafioschtrader.gtnet.handler.impl;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetEntity;
import grafiosch.entities.GNetMessage;
import grafiosch.entities.MultilanguageString;
import grafiosch.gnet.MessageCategory;
import grafiosch.gnet.handler.AbstractGNetMessageHandler;
import grafiosch.gnet.handler.GNetMessageContext;
import grafiosch.gnet.handler.HandlerResult;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafioschtrader.connector.instrument.BaseFeedApiKeyConnector;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.generic.GenericFeedConnector;
import grafioschtrader.dto.IHistoryquoteQuality;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityAction;
import grafioschtrader.gtnet.GTNetExchangeKindType;
import grafioschtrader.gtnet.GTNetMessageCodeType;
import grafioschtrader.gtnet.model.ConnectorHint;
import grafioschtrader.gtnet.model.ConnectorHint.ConnectorCapability;
import grafioschtrader.gtnet.model.MergerGtnetDTO;
import grafioschtrader.gtnet.model.SecurityActionGtnetDTO;
import grafioschtrader.gtnet.model.SecurityGtnetLookupDTO;
import grafioschtrader.gtnet.model.SplitGtnetDTO;
import grafioschtrader.gtnet.model.SubCategoryDetector;
import grafioschtrader.gtnet.model.msg.SecurityLookupMsg;
import grafioschtrader.gtnet.model.msg.SecurityLookupResponseMsg;
import grafioschtrader.repository.DividendJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityActionJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritysplitJpaRepository;
import grafioschtrader.service.GTNetExchangeLogService;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.SecurityActionType;

/**
 * Handler for GT_NET_SECURITY_LOOKUP_SEL_C requests from remote instances.
 *
 * Processes security metadata lookup requests by searching the local database for matching securities and returning
 * them in an instance-agnostic format.
 *
 * @see GTNetMessageCodeType#GT_NET_SECURITY_LOOKUP_SEL_C
 */
@Component
public class SecurityLookupHandler extends AbstractGNetMessageHandler {

  private static final Logger log = LoggerFactory.getLogger(SecurityLookupHandler.class);

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private DividendJpaRepository dividendJpaRepository;

  @Autowired
  private SecuritysplitJpaRepository securitysplitJpaRepository;

  @Autowired
  private GTNetExchangeLogService gtNetExchangeLogService;

  @Autowired
  private SecurityActionJpaRepository securityActionJpaRepository;

  @Override
  public GTNetMessageCodeType getSupportedMessageCode() {
    return GTNetMessageCodeType.GT_NET_SECURITY_LOOKUP_SEL_C;
  }

  @Override
  public MessageCategory getCategory() {
    return MessageCategory.REQUEST;
  }

  @Override
  public HandlerResult<GNetMessage, MessageEnvelope> handle(GNetMessageContext context) throws Exception {
    // Validate local GTNet configuration
    GNet myGTNet = context.getMyGNet();
    if (myGTNet == null) {
      return new HandlerResult.ProcessingError<>("NO_LOCAL_GTNET", "Local GTNet configuration not found");
    }

    // Store the incoming message before the accept check, because a refusal is answered with
    // GT_NET_SECURITY_LOOKUP_REJECTED_S and that response has to reference the stored request.
    GNetMessage storedRequest = storeIncomingMessage(context);

    // Check if this server accepts security metadata requests
    Optional<GNetEntity> metadataEntity = myGTNet.getEntityByKind(GTNetExchangeKindType.SECURITY_METADATA.getValue());
    if (metadataEntity.isEmpty() || !metadataEntity.get().isAccepting()) {
      log.debug("Server not accepting security metadata requests");
      return createRejectedResponse(context, storedRequest, "This server is not accepting security metadata requests");
    }

    // Parse request payload
    if (!context.hasPayload()) {
      return createNotFoundResponse(context, storedRequest);
    }

    SecurityLookupMsg request = context.getPayloadAs(SecurityLookupMsg.class);
    if (request == null || !isValidRequest(request)) {
      return createNotFoundResponse(context, storedRequest);
    }

    log.debug("Received security lookup request: isin={}, currency={}, ticker={}", request.isin, request.currency,
        request.tickerSymbol);

    // Search local database
    List<SecurityGtnetLookupDTO> results = findLocalSecurities(request, context.getRemoteGNet());

    // Log exchange statistics as supplier
    if (context.getRemoteGNet() != null) {
      gtNetExchangeLogService.logAsSupplier(context.getRemoteGNet(), GTNetExchangeKindType.SECURITY_METADATA, 1,
          results.size(), results.size());
    }

    if (results.isEmpty()) {
      return createNotFoundResponse(context, storedRequest);
    }

    // Build and return response
    return createSuccessResponse(context, storedRequest, results);
  }

  protected boolean isValidRequest(SecurityLookupMsg request) {
    boolean hasIdentifier = (request.isin != null && !request.isin.isBlank())
        || (request.tickerSymbol != null && !request.tickerSymbol.isBlank());
    return hasIdentifier;
  }

  protected List<SecurityGtnetLookupDTO> findLocalSecurities(SecurityLookupMsg request, GNet remoteGTNet) {
    List<Security> securities = new ArrayList<>();

    // Search by ISIN and currency (primary)
    if (request.isin != null && !request.isin.isBlank()) {
      if (request.currency != null && !request.currency.isBlank()) {
        Security security = securityJpaRepository.findByIsinAndCurrency(request.isin, request.currency);
        if (security != null) {
          securities.add(security);
        }
      } else {
        securities.addAll(securityJpaRepository.findByIsin(request.isin));
      }
    }

    // Search by ticker symbol if ISIN not provided or no results
    if (securities.isEmpty() && request.tickerSymbol != null && !request.tickerSymbol.isBlank()) {
      List<Security> byTicker = securityJpaRepository.findByTickerSymbol(request.tickerSymbol);
      if (request.currency != null && !request.currency.isBlank()) {
        byTicker.stream().filter(s -> request.currency.equals(s.getCurrency())).forEach(securities::add);
      } else {
        securities.addAll(byTicker);
      }
    }

    // Convert to DTOs, excluding private securities
    List<Security> publicSecurities = securities.stream().filter(s -> s.getIdTenantPrivate() == null).toList();
    SharedActions shared = securityActionsOf(publicSecurities);
    return publicSecurities.stream().map(s -> {
      SecurityGtnetLookupDTO dto = toDTO(s);
      dto.setSecurityActions(shared.actions().getOrDefault(s.getIdSecuritycurrency(), List.of()));
      dto.setMergers(shared.mergers().getOrDefault(s.getIdSecuritycurrency(), List.of()));
      return dto;
    }).toList();
  }

  /**
   * The shareable actions of the securities of a response, per security id and ordered by action date: ISIN changes and
   * spin-offs in one list, mergers in the other.
   */
  private record SharedActions(Map<Integer, List<SecurityActionGtnetDTO>> actions,
      Map<Integer, List<MergerGtnetDTO>> mergers) {
  }

  /**
   * Loads in one query the security actions in which the securities are the old or parent security. Actions naming a
   * private security as successor or delivered security are left out. Mergers go into a list of their own: a peer that
   * does not know the action type MERGER would discard the whole answer on the unknown enum value, while it ignores the
   * unknown property of the other list.
   *
   * @param securities the public securities of the response
   * @return the shareable ISIN changes and spin-offs and the shareable mergers, per security id
   */
  private SharedActions securityActionsOf(List<Security> securities) {
    if (securities.isEmpty()) {
      return new SharedActions(Map.of(), Map.of());
    }
    Map<Integer, List<SecurityActionGtnetDTO>> actions = new LinkedHashMap<>();
    Map<Integer, List<MergerGtnetDTO>> mergers = new LinkedHashMap<>();
    for (SecurityAction action : securityActionJpaRepository.findBySecurityOld_IdSecuritycurrencyInOrderByActionDateAsc(
        securities.stream().map(Security::getIdSecuritycurrency).toList())) {
      Integer idSecurity = action.getSecurityOld().getIdSecuritycurrency();
      if (action.getActionType() == SecurityActionType.MERGER) {
        if (MergerGtnetDTO.isShareable(action)) {
          mergers.computeIfAbsent(idSecurity, _ -> new ArrayList<>()).add(MergerGtnetDTO.of(action));
        }
      } else if (SecurityActionGtnetDTO.isShareable(action)) {
        actions.computeIfAbsent(idSecurity, _ -> new ArrayList<>()).add(SecurityActionGtnetDTO.of(action));
      }
    }
    return new SharedActions(actions, mergers);
  }

  protected SecurityGtnetLookupDTO toDTO(Security security) {
    SecurityGtnetLookupDTO dto = new SecurityGtnetLookupDTO();

    // Identification
    dto.setIsin(security.getIsin());
    dto.setCurrency(security.getCurrency());
    dto.setName(security.getName());
    dto.setTickerSymbol(security.getTickerSymbol());

    // Asset class (enum values, not IDs)
    if (security.getAssetClass() != null) {
      dto.setCategoryType(security.getAssetClass().getCategoryType());
      dto.setSpecialInvestmentInstrument(security.getAssetClass().getSpecialInvestmentInstrument());

      // Sub-category (multilingual text for geographical/sectoral grouping)
      MultilanguageString subCat = security.getAssetClass().getSubCategoryNLS();
      if (subCat != null && subCat.getMap() != null && !subCat.getMap().isEmpty()) {
        Map<String, String> subCatMap = new HashMap<>(subCat.getMap());
        dto.setSubCategoryNLS(subCatMap);
        // Detect categorization scheme (regional vs sector)
        dto.setSubCategoryScheme(SubCategoryDetector.detect(subCatMap));
      }
    }

    // Stock exchange (MIC code for cross-instance mapping)
    if (security.getStockexchange() != null) {
      dto.setStockexchangeMic(security.getStockexchange().getMic());
      dto.setStockexchangeName(security.getStockexchange().getName());
    }
    dto.setStockexchangeLink(security.getStockexchangeLink());

    // Security properties
    dto.setDenomination(security.getDenomination());
    dto.setDistributionFrequency(security.getDistributionFrequency());
    dto.setLeverageFactor(security.getLeverageFactor());
    dto.setProductLink(security.getProductLink());
    dto.setActiveFromDate(security.getActiveFromDate());
    dto.setActiveToDate(security.getActiveToDate());

    // Build connector hints
    dto.setConnectorHints(buildConnectorHints(security));

    // Retry counters
    dto.setRetryHistoryLoad(security.getRetryHistoryLoad());
    dto.setRetryIntraLoad(security.getRetryIntraLoad());
    dto.setRetryDividendLoad(security.getRetryDividendLoad());
    dto.setRetrySplitLoad(security.getRetrySplitLoad());

    // Intraday timestamp
    dto.setSTimestamp(security.getSTimestamp());

    // History quality data from historyquote_quality table
    Integer idSecurity = security.getIdSecuritycurrency();
    try {
      IHistoryquoteQuality quality = historyquoteJpaRepository.getMissingsDaysCountByIdSecurity(idSecurity);
      if (quality != null) {
        if (quality.getMinDate() != null) {
          dto.setHistoryMinDate(quality.getMinDate().toString());
        }
        if (quality.getMaxDate() != null) {
          dto.setHistoryMaxDate(quality.getMaxDate().toString());
        }
        dto.setOhlPercentage(quality.getOhlPercentage());
      }
    } catch (Exception e) {
      log.debug("Could not load history quality for security {}: {}", idSecurity, e.getMessage());
    }

    // Metadata needs no agreement, so it does not tell that this instance has dividends of a peer
    dto.setDividendCount((int) dividendJpaRepository.countByIdSecuritycurrencyAndCreateTypeNot(idSecurity,
        CreateType.PEER_CREATED.getValue()));
    setSplits(dto, security);

    return dto;
  }

  /**
   * Adds the splits of the security. A split on the date of a recorded spin-off is left out: it is how a data provider
   * expresses the spin-off, and the receiver would multiply its units by it. Without any split the list is only sent
   * when a working split connector confirms that there was none.
   */
  private void setSplits(SecurityGtnetLookupDTO dto, Security security) {
    Integer idSecurity = security.getIdSecuritycurrency();
    Set<LocalDate> spinOffDates = securityActionJpaRepository.findSpinOffsOfParent(idSecurity).stream()
        .map(SecurityAction::getActionDate).collect(Collectors.toSet());
    List<SplitGtnetDTO> splits = securitysplitJpaRepository.findByIdSecuritycurrencyOrderBySplitDateAsc(idSecurity)
        .stream().filter(split -> !spinOffDates.contains(split.getSplitDate())).map(SplitGtnetDTO::of).toList();
    dto.setSplitCount(splits.size());
    boolean known = !splits.isEmpty() || security.getIdConnectorSplit() != null && security.getRetrySplitLoad() == 0;
    dto.setSplits(known ? splits : null);
  }

  private List<ConnectorHint> buildConnectorHints(Security security) {
    List<ConnectorHint> hints = new ArrayList<>();

    // History connector
    if (security.getIdConnectorHistory() != null) {
      ConnectorHint hint = createConnectorHint(security.getIdConnectorHistory(), security.getUrlHistoryExtend(),
          ConnectorCapability.HISTORY);
      if (hint != null) {
        hints.add(hint);
      }
    }

    // Intraday connector
    if (security.getIdConnectorIntra() != null) {
      ConnectorHint hint = createConnectorHint(security.getIdConnectorIntra(), security.getUrlIntraExtend(),
          ConnectorCapability.INTRADAY);
      if (hint != null) {
        mergeOrAddHint(hints, hint, ConnectorCapability.INTRADAY);
      }
    }

    // Dividend connector
    if (security.getIdConnectorDividend() != null) {
      ConnectorHint hint = createConnectorHint(security.getIdConnectorDividend(), security.getUrlDividendExtend(),
          ConnectorCapability.DIVIDEND);
      if (hint != null) {
        mergeOrAddHint(hints, hint, ConnectorCapability.DIVIDEND);
      }
    }

    // Split connector
    if (security.getIdConnectorSplit() != null) {
      ConnectorHint hint = createConnectorHint(security.getIdConnectorSplit(), security.getUrlSplitExtend(),
          ConnectorCapability.SPLIT);
      if (hint != null) {
        mergeOrAddHint(hints, hint, ConnectorCapability.SPLIT);
      }
    }

    return hints;
  }

  /**
   * Adds the capability to the hint of the same connector family and URL extension, or adds the new hint. Fields of one
   * family with different URL extensions stay separate hints, so that every field reaches the requester with its own
   * extension.
   */
  private void mergeOrAddHint(List<ConnectorHint> hints, ConnectorHint newHint, ConnectorCapability capability) {
    hints.stream()
        .filter(h -> h.getConnectorFamily().equals(newHint.getConnectorFamily())
            && Objects.equals(trimToNull(h.getUrlExtensionPattern()), trimToNull(newHint.getUrlExtensionPattern())))
        .findFirst().ifPresentOrElse(existing -> existing.getCapabilities().add(capability), () -> hints.add(newHint));
  }

  private static String trimToNull(String value) {
    return value == null || value.isBlank() ? null : value.trim();
  }

  private ConnectorHint createConnectorHint(String connectorId, String urlExtension, ConnectorCapability capability) {
    if (connectorId == null || connectorId.isBlank()) {
      return null;
    }

    String family = extractConnectorFamily(connectorId);
    if (family == null) {
      return null;
    }

    boolean requiresApiKey = checkRequiresApiKey(connectorId);
    Set<ConnectorCapability> capabilities = EnumSet.of(capability);

    ConnectorHint hint = new ConnectorHint(family, capabilities, urlExtension, requiresApiKey);

    // Populate generic connector metadata for stricter cross-instance matching
    IFeedConnector connector = findFeedConnectorById(connectorId);
    if (connector instanceof GenericFeedConnector gfc) {
      GenericConnectorDef def = gfc.getConnectorDef();
      hint.setDomainUrl(def.getDomainUrl());
      hint.setRegexUrlPattern(def.getRegexUrlPattern());
    }

    return hint;
  }

  private String extractConnectorFamily(String connectorId) {
    if (connectorId.startsWith(BaseFeedConnector.ID_PREFIX)) {
      return connectorId.substring(BaseFeedConnector.ID_PREFIX.length());
    }
    return connectorId;
  }

  private boolean checkRequiresApiKey(String connectorId) {
    IFeedConnector connector = findFeedConnectorById(connectorId);
    if (connector instanceof GenericFeedConnector gfc) {
      return gfc.getConnectorDef().isNeedsApiKey();
    }
    return connector instanceof BaseFeedApiKeyConnector;
  }

  /**
   * Finds a feed connector by its full ID (e.g., "gt.datafeed.yahoo") from the complete connector list including
   * dynamically registered generic connectors.
   */
  private IFeedConnector findFeedConnectorById(String connectorId) {
    return securityJpaRepository.getFeedConnectors().stream().filter(fc -> fc.getID().equals(connectorId)).findFirst()
        .orElse(null);
  }

  private HandlerResult<GNetMessage, MessageEnvelope> createSuccessResponse(GNetMessageContext context,
      GNetMessage storedRequest, List<SecurityGtnetLookupDTO> results) {
    GNetMessage responseMsg = storeResponseMessage(context, GTNetMessageCodeType.GT_NET_SECURITY_LOOKUP_RESPONSE_S,
        null, null, storedRequest);

    SecurityLookupResponseMsg responsePayload = new SecurityLookupResponseMsg(results);

    MessageEnvelope envelope = createResponseEnvelopeWithPayload(context, responseMsg, responsePayload);
    return new HandlerResult.ImmediateResponse<>(envelope);
  }

  private HandlerResult<GNetMessage, MessageEnvelope> createNotFoundResponse(GNetMessageContext context,
      GNetMessage storedRequest) {
    GNetMessage responseMsg = storeResponseMessage(context, GTNetMessageCodeType.GT_NET_SECURITY_LOOKUP_NOT_FOUND_S,
        null, null, storedRequest);

    MessageEnvelope envelope = createResponseEnvelope(context, responseMsg);
    return new HandlerResult.ImmediateResponse<>(envelope);
  }

  /**
   * Answers a refused lookup with GT_NET_SECURITY_LOOKUP_REJECTED_S. A refusal is a protocol answer the requester can
   * tell apart from "not found", so it is persisted and returned as a response rather than as a transport error.
   *
   * @param context       the message context of the incoming request
   * @param storedRequest the persisted request this response refers to
   * @param message       human readable reason, carried in the response envelope
   * @return an immediate response carrying the rejection code
   */
  private HandlerResult<GNetMessage, MessageEnvelope> createRejectedResponse(GNetMessageContext context,
      GNetMessage storedRequest, String message) {
    GNetMessage responseMsg = storeResponseMessage(context, GTNetMessageCodeType.GT_NET_SECURITY_LOOKUP_REJECTED_S,
        message, null, storedRequest);

    MessageEnvelope envelope = createResponseEnvelope(context, responseMsg);
    return new HandlerResult.ImmediateResponse<>(envelope);
  }
}
