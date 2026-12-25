package grafioschtrader.gtnet.handler.impl;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import grafiosch.entities.GNetEntity;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.AcceptRequestTypes;
import grafiosch.gnet.MessageCategory;
import grafiosch.gnet.handler.AbstractGNetMessageHandler;
import grafiosch.gnet.handler.GNetMessageContext;
import grafiosch.gnet.handler.HandlerResult;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.GTNetHistoryquote;
import grafioschtrader.entities.GTNetInstrument;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.GTNetExchangeKindType;
import grafioschtrader.gtnet.GTNetMessageCodeType;
import grafioschtrader.gtnet.m2m.model.HistoryquoteRecordDTO;
import grafioschtrader.gtnet.m2m.model.InstrumentHistoryquoteDTO;
import grafioschtrader.gtnet.model.msg.HistoryquoteExchangeMsg;
import grafioschtrader.repository.CurrencypairJpaRepository;
import grafioschtrader.repository.GTNetHistoryquoteJpaRepository;
import grafioschtrader.repository.GTNetInstrumentCurrencypairJpaRepository;
import grafioschtrader.repository.GTNetInstrumentSecurityJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.service.GTNetExchangeLogService;

/**
 * Handler for GT_NET_HISTORYQUOTE_PUSH_SEL_C messages from remote instances.
 *
 * Receives pushed historical price data from consumers who expressed interest via "want to receive" markers during the
 * initial EXCHANGE protocol. This completes the bidirectional data flow:
 *
 * <ol>
 * <li>Consumer sends EXCHANGE request with instruments</li>
 * <li>Supplier responds with data and "want to receive" markers for instruments it needs</li>
 * <li>Consumer pushes data back via this PUSH message</li>
 * <li>This handler stores the data and responds with ACK</li>
 * </ol>
 *
 * Storage routing:
 * <ul>
 * <li>Local instruments that receive historical prices via GTNet: stored in historyquote table</li>
 * <li>All others: stored in gt_net_historyquote table of an AC_PUSH_OPEN server, dropped by an AC_OPEN server</li>
 * </ul>
 *
 * @see GTNetMessageCodeType#GT_NET_HISTORYQUOTE_PUSH_SEL_C
 * @see GTNetMessageCodeType#GT_NET_HISTORYQUOTE_PUSH_ACK_S
 */
@Component
public class HistoryquotePushHandler extends AbstractGNetMessageHandler {

  private static final Logger log = LoggerFactory.getLogger(HistoryquotePushHandler.class);

  @Autowired
  private SecurityJpaRepository securityJpaRepository;

  @Autowired
  private CurrencypairJpaRepository currencypairJpaRepository;

  @Autowired
  private GTNetInstrumentSecurityJpaRepository gtNetInstrumentSecurityJpaRepository;

  @Autowired
  private GTNetInstrumentCurrencypairJpaRepository gtNetInstrumentCurrencypairJpaRepository;

  @Autowired
  private HistoryquoteJpaRepository historyquoteJpaRepository;

  @Autowired
  private GTNetHistoryquoteJpaRepository gtNetHistoryquoteJpaRepository;

  @Autowired
  private GTNetExchangeLogService gtNetExchangeLogService;

  @Override
  public GTNetMessageCodeType getSupportedMessageCode() {
    return GTNetMessageCodeType.GT_NET_HISTORYQUOTE_PUSH_SEL_C;
  }

  @Override
  public MessageCategory getCategory() {
    return MessageCategory.REQUEST;
  }

  @Override
  public HandlerResult<GNetMessage, MessageEnvelope> handle(GNetMessageContext context) throws Exception {
    // Validate local GTNet configuration
    if (context.getMyGNet() == null) {
      return new HandlerResult.ProcessingError<>("NO_LOCAL_GTNET", "Local GTNet configuration not found");
    }

    // Check if this server accepts historyquote data
    Optional<GNetEntity> historyEntity = context.getMyGNet()
        .getEntityByKind(GTNetExchangeKindType.HISTORICAL_PRICES.getValue());
    if (historyEntity.isEmpty() || !historyEntity.get().isAccepting()) {
      log.debug("Server not accepting historyquote data pushes");
      return new HandlerResult.ProcessingError<>("NOT_ACCEPTING", "This server is not accepting historyquote data");
    }

    // The accept flag says whether this instance serves the kind at all; the grant says whether it serves it to
    // this peer. A completed handshake is not an entitlement to data - only an accepted data request is.
    if (!hasExchangeGrant(context, GTNetExchangeKindType.HISTORICAL_PRICES)) {
      log.debug("No accepted historyquote exchange with this peer");
      return noGrantResult(GTNetExchangeKindType.HISTORICAL_PRICES);
    }

    // Store incoming message for logging
    GNetMessage storedRequest = storeIncomingMessage(context);

    // Parse push payload
    if (!context.hasPayload()) {
      return createAckResponse(context, storedRequest, 0);
    }

    HistoryquoteExchangeMsg pushPayload = context.getPayloadAs(HistoryquoteExchangeMsg.class);
    if (pushPayload == null || pushPayload.isEmpty()) {
      return createAckResponse(context, storedRequest, 0);
    }

    int totalRecordCount = pushPayload.getTotalRecordCount();
    log.info("Received historyquote push with {} securities, {} currencypairs ({} total records) from {}",
        pushPayload.securities != null ? pushPayload.securities.size() : 0,
        pushPayload.currencypairs != null ? pushPayload.currencypairs.size() : 0, totalRecordCount,
        context.getRemoteGNet() != null ? context.getRemoteGNet().getDomainRemoteName() : "unknown");

    // Store received data
    int acceptedCount = 0;

    // Store securities
    boolean hasPool = historyEntity.get().getAcceptRequest() == AcceptRequestTypes.AC_PUSH_OPEN;
    if (pushPayload.securities != null) {
      acceptedCount += storeSecurityHistoryquotes(pushPayload.securities, hasPool);
    }

    // Store currency pairs
    if (pushPayload.currencypairs != null) {
      acceptedCount += storeCurrencypairHistoryquotes(pushPayload.currencypairs, hasPool);
    }

    log.info("Accepted {} of {} pushed historyquote records from {}", acceptedCount, totalRecordCount,
        context.getRemoteGNet() != null ? context.getRemoteGNet().getDomainRemoteName() : "unknown");

    // Log exchange statistics as supplier (we're receiving data)
    if (context.getRemoteGNet() != null) {
      gtNetExchangeLogService.logAsSupplier(context.getRemoteGNet(), GTNetExchangeKindType.HISTORICAL_PRICES,
          pushPayload.getTotalInstrumentCount(), pushPayload.getTotalInstrumentCount(), acceptedCount);
    }

    return createAckResponse(context, storedRequest, acceptedCount);
  }

  /**
   * Stores the pushed prices of securities, see {@link #storeRecords}.
   *
   * @param dtos    the pushed securities with their records
   * @param hasPool whether this instance keeps a pool for other instances (AC_PUSH_OPEN)
   * @return number of records stored
   */
  private int storeSecurityHistoryquotes(List<InstrumentHistoryquoteDTO> dtos, boolean hasPool) {
    List<InstrumentHistoryquoteDTO> usable = dtos.stream()
        .filter(dto -> dto.getIsin() != null && dto.getCurrency() != null && dto.getRecordCount() > 0).toList();
    Set<Integer> receivableIds = securityJpaRepository.findIdsWithGtNetHistoricalRecv();
    Map<String, Integer> localIds = securityJpaRepository
        .findByIsinCurrencyTuples(
            usable.stream().map(dto -> new String[] { dto.getIsin(), dto.getCurrency() }).toList())
        .stream().filter(security -> receivableIds.contains(security.getIdSecuritycurrency())).collect(Collectors
            .toMap(security -> security.getIsin() + ":" + security.getCurrency(), Security::getIdSecuritycurrency));
    return storeRecords(usable, localIds, hasPool,
        dto -> gtNetInstrumentSecurityJpaRepository.findOrCreateInstrument(dto.getIsin(), dto.getCurrency()));
  }

  /**
   * Stores the pushed prices of currency pairs, see {@link #storeRecords}.
   *
   * @param dtos    the pushed currency pairs with their records
   * @param hasPool whether this instance keeps a pool for other instances (AC_PUSH_OPEN)
   * @return number of records stored
   */
  private int storeCurrencypairHistoryquotes(List<InstrumentHistoryquoteDTO> dtos, boolean hasPool) {
    List<InstrumentHistoryquoteDTO> usable = dtos.stream()
        .filter(dto -> dto.getCurrency() != null && dto.getToCurrency() != null && dto.getRecordCount() > 0).toList();
    Set<Integer> receivableIds = currencypairJpaRepository.findIdsWithGtNetHistoricalRecv();
    Map<String, Integer> localIds = currencypairJpaRepository
        .findByCurrencyTuples(
            usable.stream().map(dto -> new String[] { dto.getCurrency(), dto.getToCurrency() }).toList())
        .stream().filter(pair -> receivableIds.contains(pair.getIdSecuritycurrency())).collect(Collectors
            .toMap(pair -> pair.getFromCurrency() + ":" + pair.getToCurrency(), Currencypair::getIdSecuritycurrency));
    return storeRecords(usable, localIds, hasPool,
        dto -> gtNetInstrumentCurrencypairJpaRepository.findOrCreateInstrument(dto.getCurrency(), dto.getToCurrency()));
  }

  /**
   * Routes the records of each instrument to its table. A local instrument that receives historical prices via GTNet
   * gets them into its own history. Everything else, a private security or an instrument without the receive flag
   * included, enters the pool of an AC_PUSH_OPEN server and is dropped by an AC_OPEN server, which never serves a pool.
   *
   * @param dtos         the pushed instruments, each with its key and records
   * @param localIds     ids of the receiving local instruments by instrument key
   * @param hasPool      whether this instance keeps a pool
   * @param poolProvider finds or creates the pool instrument
   * @return number of records stored
   */
  private int storeRecords(List<InstrumentHistoryquoteDTO> dtos, Map<String, Integer> localIds, boolean hasPool,
      Function<InstrumentHistoryquoteDTO, GTNetInstrument> poolProvider) {
    int storedCount = 0;
    for (InstrumentHistoryquoteDTO dto : dtos) {
      Integer localId = localIds.get(dto.getKey());
      if (localId != null) {
        storedCount += storeInLocalHistory(localId, dto.getRecords());
      } else if (hasPool) {
        storedCount += storeInPool(poolProvider.apply(dto), dto.getRecords());
      }
    }
    return storedCount;
  }

  /**
   * Adds the missing dates to the history of a local instrument.
   *
   * @return number of records stored, existing dates are kept
   */
  private int storeInLocalHistory(Integer idSecuritycurrency, List<HistoryquoteRecordDTO> records) {
    int storedCount = 0;
    for (HistoryquoteRecordDTO record : records) {
      if (record.getDate() != null && record.getClose() != null && historyquoteJpaRepository
          .findByIdSecuritycurrencyAndDate(idSecuritycurrency, record.getDate()).isEmpty()) {
        Historyquote hq = new Historyquote();
        hq.setIdSecuritycurrency(idSecuritycurrency);
        hq.setDate(record.getDate());
        hq.setOpen(record.getOpen());
        hq.setHigh(record.getHigh());
        hq.setLow(record.getLow());
        hq.setClose(record.getClose());
        hq.setVolume(record.getVolume());
        hq.resetNonPositiveOhlcvToNull();
        historyquoteJpaRepository.save(hq);
        storedCount++;
      }
    }
    return storedCount;
  }

  /**
   * Adds the missing dates to the pool that this instance offers to other instances.
   *
   * @return number of records stored, existing dates are kept
   */
  private int storeInPool(GTNetInstrument instrument, List<HistoryquoteRecordDTO> records) {
    int storedCount = 0;
    for (HistoryquoteRecordDTO record : records) {
      if (record.getDate() != null && record.getClose() != null && gtNetHistoryquoteJpaRepository
          .findByGtNetInstrumentIdGtNetInstrumentAndDate(instrument.getIdGtNetInstrument(), record.getDate())
          .isEmpty()) {
        GTNetHistoryquote hq = new GTNetHistoryquote();
        hq.setGtNetInstrument(instrument);
        hq.setDate(record.getDate());
        hq.setOpen(record.getOpen());
        hq.setHigh(record.getHigh());
        hq.setLow(record.getLow());
        hq.setClose(record.getClose());
        hq.setVolume(record.getVolume());
        gtNetHistoryquoteJpaRepository.save(hq);
        storedCount++;
      }
    }
    return storedCount;
  }

  /**
   * Creates an ACK response with the count of accepted records.
   *
   * @param context       the message context
   * @param storedRequest the stored incoming request message
   * @param acceptedCount number of records accepted
   * @return handler result with ACK response
   */
  private HandlerResult<GNetMessage, MessageEnvelope> createAckResponse(GNetMessageContext context,
      GNetMessage storedRequest, int acceptedCount) {
    HistoryquoteExchangeMsg ackPayload = HistoryquoteExchangeMsg.forPushAck(acceptedCount);

    GNetMessage responseMsg = storeResponseMessage(context, GTNetMessageCodeType.GT_NET_HISTORYQUOTE_PUSH_ACK_S, null,
        null, storedRequest);

    return new HandlerResult.ImmediateResponse<>(createResponseEnvelopeWithPayload(context, responseMsg, ackPayload));
  }
}
