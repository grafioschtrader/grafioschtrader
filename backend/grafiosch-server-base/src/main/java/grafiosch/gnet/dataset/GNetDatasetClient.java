package grafiosch.gnet.dataset;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetConfigEntity;
import grafiosch.entities.GNetEntity;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetGrantService;
import grafiosch.gnet.GNetPeerStateSyncService;
import grafiosch.gnet.GNetRequestBudgetService;
import grafiosch.gnet.GNetResponseResult;
import grafiosch.gnet.GNetResponseValidator;
import grafiosch.gnet.GNetTimeoutHelper;
import grafiosch.gnet.IExchangeKindType;
import grafiosch.gnet.dataset.GNetDatasetResult.Failure;
import grafiosch.gnet.dataset.GNetDatasetResult.Scope;
import grafiosch.gnet.dataset.GNetDatasetResult.Success;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.m2m.client.BaseDataClient;
import grafiosch.m2m.client.BaseDataClient.SendResult;
import grafiosch.repository.GNetExchangeLogJpaRepository;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GlobalparametersJpaRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The only place that sends dataset queries. A consumer determines the peers that can be asked now, asks them one after
 * the other and gets either its own model or a failure it can act on.
 *
 * <p>
 * Call it outside of a transaction: a query waits for another server, and the current state of the peers is read again
 * with every call.
 * </p>
 */
@Service
public class GNetDatasetClient {

  private static final Logger log = LoggerFactory.getLogger(GNetDatasetClient.class);

  /** Priority of a peer without a local configuration, the default of {@code GNetConfigEntity.consumerUsage}. */
  private static final int DEFAULT_CONSUMER_USAGE = 10;

  private static final Set<Byte> ACCEPTED_CODES = Set.of(GNetCoreMessageCode.GT_NET_DATASET_RESPONSE_S.getValue());

  private final GNetJpaRepository gnetJpaRepository;
  private final GlobalparametersJpaRepository globalparametersJpaRepository;
  private final GNetExchangeLogJpaRepository gnetExchangeLogJpaRepository;
  private final GNetGrantService grantService;
  private final GNetRequestBudgetService requestBudgetService;
  private final GNetPeerStateSyncService peerStateSyncService;
  private final GNetResponseValidator responseValidator;
  private final BaseDataClient baseDataClient;
  private final ObjectMapper objectMapper;

  public GNetDatasetClient(GNetJpaRepository gnetJpaRepository,
      GlobalparametersJpaRepository globalparametersJpaRepository,
      GNetExchangeLogJpaRepository gnetExchangeLogJpaRepository, GNetGrantService grantService,
      GNetRequestBudgetService requestBudgetService, GNetPeerStateSyncService peerStateSyncService,
      GNetResponseValidator responseValidator, BaseDataClient baseDataClient, ObjectMapper objectMapper) {
    this.gnetJpaRepository = gnetJpaRepository;
    this.globalparametersJpaRepository = globalparametersJpaRepository;
    this.gnetExchangeLogJpaRepository = gnetExchangeLogJpaRepository;
    this.grantService = grantService;
    this.requestBudgetService = requestBudgetService;
    this.peerStateSyncService = peerStateSyncService;
    this.responseValidator = responseValidator;
    this.baseDataClient = baseDataClient;
    this.objectMapper = objectMapper;
  }

  /**
   * Determines the peers that can be asked now, in the order to ask them: by their priority, at random within the same
   * one. A change during a run takes effect with the next call; until then the check of the supplier decides.
   *
   * @param session  the run of the caller
   * @param contract the versions the caller can read
   * @return the peers with the version to use, empty when GTNet is not in use or the time of the run has passed
   */
  public <I, M> List<GNetDatasetSupplier<I, M>> suppliers(GNetDatasetSession session,
      GNetDatasetContract<I, M> contract) {
    if (session.isExpired() || !globalparametersJpaRepository.isGNetOperational()) {
      return List.of();
    }
    Integer myEntryId = globalparametersJpaRepository.getGNetMyEntryID();
    IExchangeKindType kind = contract.kind();
    List<GNet> peers = new ArrayList<>(gnetJpaRepository.findSuppliersByEntityKind(kind.getValue()));
    Collections.shuffle(peers);
    return peers.stream()
        .filter(peer -> !peer.getIdGNet().equals(myEntryId) && !session.skips(peer.getIdGNet(), contract))
        .filter(peer -> peer.getGnetConfig() != null && peer.getGnetConfig().isAuthorizedRemoteEntry())
        .filter(peer -> consumerUsage(peer, kind) > 0)
        .filter(peer -> !kind.requiresGrant() || grantService.hasGrant(peer, kind))
        .sorted(Comparator.comparingInt(peer -> consumerUsage(peer, kind)))
        .flatMap(peer -> toSupplier(peer, contract).stream()).toList();
  }

  private static <I, M> Optional<GNetDatasetSupplier<I, M>> toSupplier(GNet peer, GNetDatasetContract<I, M> contract) {
    return peer.getEntityByKind(contract.kind().getValue())
        .flatMap(
            entity -> contract.readerFor(GNetDatasetAnnouncement.versionsOf(entity.getDatasets(), contract.name())))
        .map(reader -> new GNetDatasetSupplier<>(peer, reader));
  }

  private static int consumerUsage(GNet peer, IExchangeKindType kind) {
    return peer.getEntityByKind(kind.getValue()).map(GNetEntity::getGnetConfigEntity)
        .map(GNetConfigEntity::getConsumerUsage).map(Byte::intValue).orElse(DEFAULT_CONSUMER_USAGE);
  }

  /**
   * The largest number of entries one query to this peer may contain.
   *
   * @param supplier the peer
   * @return the limit the peer published for the exchange kind
   */
  public int batchSize(GNetDatasetSupplier<?, ?> supplier) {
    return supplier.peer().getEntityByKind(supplier.reader().dataset().kind().getValue()).map(GNetEntity::getMaxLimit)
        .orElse(GNetEntity.DEFAULT_MAX_LIMIT);
  }

  /**
   * Asks one peer. Never throws because of the peer; whatever goes wrong there is a {@link Failure}, which the session
   * remembers as far as its scope reaches.
   *
   * @param session  the run of the caller
   * @param supplier the peer and the version to use
   * @param input    what the consumer wants to know; a collection counts with its size in the exchange log
   * @return the converted answer or the reason of the failure
   */
  public <I, M> GNetDatasetResult<M> ask(GNetDatasetSession session, GNetDatasetSupplier<I, M> supplier, I input) {
    GNetDatasetResult<M> result = session.isExpired()
        ? new Failure<>(Scope.QUERY, GNetDatasetFailureCodes.SESSION_EXPIRED)
        : ask(supplier.peer(), supplier.reader(), input);
    if (result instanceof Failure<M>(Scope scope, String code)) {
      session.remember(supplier.peer().getIdGNet(), supplier.reader().dataset(), scope);
      log.info("Peer {} did not answer dataset {}:{}: {}", supplier.peer().getIdGNet(),
          supplier.reader().dataset().name(), supplier.reader().dataset().version(), code);
    }
    return result;
  }

  private <I, M, Q, R> GNetDatasetResult<M> ask(GNet peer, GNetDatasetReader<I, M, Q, R> reader, I input) {
    GNetDataset<Q, R> dataset = reader.dataset();
    GNet myGNet = gnetJpaRepository.findById(globalparametersJpaRepository.getGNetMyEntryID()).orElseThrow();
    GNetDatasetQueryMsg query = new GNetDatasetQueryMsg(dataset.name(), dataset.version(),
        objectMapper.valueToTree(reader.toQuery().apply(input)));
    MessageEnvelope request = MessageEnvelope.forExchange(myGNet, GNetCoreMessageCode.GT_NET_DATASET_SEL_C.getValue(),
        objectMapper.<JsonNode>valueToTree(query));
    if (!requestBudgetService.chargeOutgoing(peer, request.messageCode)) {
      return new Failure<>(Scope.PEER, GNetDatasetFailureCodes.DAILY_LIMIT_EXCEEDED);
    }
    SendResult sent = baseDataClient.sendToMsgWithStatus(peer.getGnetConfig().getTokenRemote(),
        peer.getDomainRemoteName(), request, GNetTimeoutHelper.resolveTimeout(peer, globalparametersJpaRepository));
    synchronizePeer(peer, sent);
    if (!sent.isDelivered()) {
      return transportFailure(sent);
    }
    GNetResponseResult<GNetDatasetResponseMsg> response = responseValidator.validate(sent.response(), ACCEPTED_CODES,
        GNetDatasetResponseMsg.class, "Dataset " + dataset.name() + ":" + dataset.version());
    return switch (response) {
    case GNetResponseResult.Success<GNetDatasetResponseMsg>(var payload, var _) -> convert(peer, reader, input,
        payload);
    case GNetResponseResult.Refused<GNetDatasetResponseMsg>(var messageCode, var errorMsgCode) -> refusal(messageCode,
        errorMsgCode);
    case GNetResponseResult.Deferred<GNetDatasetResponseMsg>() -> unreadable();
    case GNetResponseResult.Failed<GNetDatasetResponseMsg>(var _) -> unreadable();
    };
  }

  /**
   * Records what the exchange says about the peer. The row is read again, because the peer of the caller may be older
   * than a decision an administrator has taken since, and saving it would undo that decision.
   */
  private void synchronizePeer(GNet peer, SendResult sent) {
    try {
      gnetJpaRepository.findById(peer.getIdGNet()).ifPresent(current -> {
        if (!sent.serverReachable()) {
          peerStateSyncService.markOfflineIfReachabilityLost(current);
        } else if (sent.isDelivered()) {
          peerStateSyncService.updateRemoteGNetFromEnvelope(current, sent.response());
        }
      });
    } catch (RuntimeException e) {
      log.warn("The state of peer {} could not be updated: {}", peer.getIdGNet(), e.getMessage());
    }
  }

  private static <M> GNetDatasetResult<M> transportFailure(SendResult sent) {
    if (!sent.serverReachable()) {
      return new Failure<>(Scope.PEER, GNetDatasetFailureCodes.UNREACHABLE);
    }
    if (sent.httpError()) {
      return new Failure<>(Scope.PEER, GNetDatasetFailureCodes.HTTP_ERROR);
    }
    return SendResult.RESPONSE_TOO_LARGE.equals(sent.failureReason())
        ? new Failure<>(Scope.SIZE, GNetDatasetFailureCodes.RESPONSE_TOO_LARGE)
        : unreadable();
  }

  private static <M> GNetDatasetResult<M> refusal(byte messageCode, String errorMsgCode) {
    String code = messageCode == GNetCoreMessageCode.GT_NET_DAILY_REQUEST_LIMIT_EXCEEDED_S.getValue()
        ? GNetDatasetFailureCodes.DAILY_LIMIT_EXCEEDED
        : Optional.ofNullable(errorMsgCode).orElse(GNetDatasetFailureCodes.UNREADABLE_RESPONSE);
    return new Failure<>(switch (code) {
    case GNetDatasetFailureCodes.DAILY_LIMIT_EXCEEDED, GNetDatasetFailureCodes.REQUESTS_BLOCKED -> Scope.PEER;
    case GNetDatasetFailureCodes.NO_GRANT, GNetDatasetFailureCodes.NOT_ACCEPTING -> Scope.KIND;
    case GNetDatasetFailureCodes.UNKNOWN_DATASET, GNetDatasetFailureCodes.UNSUPPORTED_DATASET_VERSION, GNetDatasetFailureCodes.BATCH_LIMIT_EXCEEDED -> Scope.DATASET;
    case GNetDatasetFailureCodes.RESPONSE_TOO_LARGE -> Scope.SIZE;
    default -> Scope.QUERY;
    }, code);
  }

  private <I, M, Q, R> GNetDatasetResult<M> convert(GNet peer, GNetDatasetReader<I, M, Q, R> reader, I input,
      GNetDatasetResponseMsg payload) {
    GNetDataset<Q, R> dataset = reader.dataset();
    if (payload == null || !dataset.name().equals(payload.dataset()) || dataset.version() != payload.version()
        || payload.body() == null || payload.body().isNull()) {
      return unreadable();
    }
    try {
      M model = reader.toModel().apply(objectMapper.treeToValue(payload.body(), dataset.responseType()));
      int asked = input instanceof Collection<?> entries ? entries.size() : 1;
      gnetExchangeLogJpaRepository.logExchange(peer, dataset.kind(), false, asked, 0, payload.transferred());
      log.info("Peer {} answered dataset {}:{} with {} rows for {} entries", peer.getIdGNet(), dataset.name(),
          dataset.version(), payload.transferred(), asked);
      return new Success<>(model);
    } catch (RuntimeException e) {
      log.warn("The answer of peer {} to dataset {}:{} cannot be used: {}", peer.getIdGNet(), dataset.name(),
          dataset.version(), e.getMessage());
      return unreadable();
    }
  }

  private static <M> GNetDatasetResult<M> unreadable() {
    return new Failure<>(Scope.QUERY, GNetDatasetFailureCodes.UNREADABLE_RESPONSE);
  }
}
