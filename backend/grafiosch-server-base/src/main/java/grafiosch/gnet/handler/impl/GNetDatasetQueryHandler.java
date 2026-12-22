package grafiosch.gnet.handler.impl;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import grafiosch.entities.GNetEntity;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.GNetProtocolLimits;
import grafiosch.gnet.GNetTime;
import grafiosch.gnet.IExchangeKindType;
import grafiosch.gnet.MessageCategory;
import grafiosch.gnet.SendReceivedType;
import grafiosch.gnet.dataset.GNetDatasetAnswer;
import grafiosch.gnet.dataset.GNetDatasetFailureCodes;
import grafiosch.gnet.dataset.GNetDatasetQueryMsg;
import grafiosch.gnet.dataset.GNetDatasetRegistry;
import grafiosch.gnet.dataset.GNetDatasetResponseMsg;
import grafiosch.gnet.dataset.IGNetDatasetProvider;
import grafiosch.gnet.handler.AbstractGNetMessageHandler;
import grafiosch.gnet.handler.GNetMessageContext;
import grafiosch.gnet.handler.HandlerResult;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.repository.GNetExchangeLogJpaRepository;
import tools.jackson.databind.JsonNode;

/**
 * Answers every dataset query. All checks are made here and none in a provider, so a new dataset cannot forget the
 * grant or a limit. Each refusal reaches the peer as {@code GT_NET_ERROR_S} with one of the stable codes of
 * {@link GNetDatasetFailureCodes}.
 */
@Component
public class GNetDatasetQueryHandler extends AbstractGNetMessageHandler {

  private static final Logger log = LoggerFactory.getLogger(GNetDatasetQueryHandler.class);

  @Autowired
  private GNetDatasetRegistry datasetRegistry;

  @Autowired
  private GNetProtocolLimits protocolLimits;

  @Autowired
  private GNetExchangeLogJpaRepository gnetExchangeLogJpaRepository;

  @Autowired
  private PlatformTransactionManager transactionManager;

  @Override
  public GNetMessageCode getSupportedMessageCode() {
    return GNetCoreMessageCode.GT_NET_DATASET_SEL_C;
  }

  @Override
  public MessageCategory getCategory() {
    return MessageCategory.REQUEST;
  }

  @Override
  public HandlerResult<GNetMessage, MessageEnvelope> handle(GNetMessageContext context) throws Exception {
    if (context.getMyGNet() == null) {
      return refuse(GNetDatasetFailureCodes.NO_LOCAL_GTNET, "Local GTNet configuration not found");
    }
    // The consumer sends no message id, so every query is charged. With an id a peer could repeat it for free.
    GNetDatasetQueryMsg query = context.getIdSourceGNetMessage() == null
        ? read(context, context.getPayload(), GNetDatasetQueryMsg.class)
        : null;
    if (query == null || query.dataset() == null) {
      return invalidPayload();
    }
    Map<Integer, IGNetDatasetProvider<?, ?>> versions = datasetRegistry.findAvailable(query.dataset());
    if (versions.isEmpty()) {
      return refuse(GNetDatasetFailureCodes.UNKNOWN_DATASET, "This dataset is not offered");
    }
    IGNetDatasetProvider<?, ?> provider = versions.get(query.version());
    return provider == null
        ? refuse(GNetDatasetFailureCodes.UNSUPPORTED_DATASET_VERSION, "This version of the dataset is not offered")
        : handle(context, query, provider);
  }

  private <Q, R> HandlerResult<GNetMessage, MessageEnvelope> handle(GNetMessageContext context,
      GNetDatasetQueryMsg message, IGNetDatasetProvider<Q, R> provider) throws Exception {
    IExchangeKindType kind = provider.dataset().kind();
    Optional<GNetEntity> myEntity = context.getMyGNet().getEntityByKind(kind.getValue());
    if (myEntity.isEmpty() || !myEntity.get().isAccepting()) {
      return refuse(GNetDatasetFailureCodes.NOT_ACCEPTING, "This server is not accepting requests for " + kind.name());
    }
    if (kind.requiresGrant() && !hasExchangeGrant(context, kind)) {
      return noGrantResult(kind);
    }
    GNetMessage storedRequest = storeIncomingMessage(context);
    if (isBlockedByRequestViolations(context)) {
      return refuse(GNetDatasetFailureCodes.REQUESTS_BLOCKED, "Too many requests exceeded a limit");
    }
    Q query = read(context, message.body(), provider.dataset().queryType());
    if (query == null) {
      return invalidPayload();
    }
    int entries;
    try {
      entries = provider.entryCount(query);
    } catch (RuntimeException e) {
      // A query without its mandatory list, which only the provider can judge
      return invalidPayload();
    }
    Short maxLimit = myEntity.get().getMaxLimit();
    if (maxLimit != null && entries > maxLimit) {
      recordLimitViolation(context);
      return refuse(GNetDatasetFailureCodes.BATCH_LIMIT_EXCEEDED,
          "%d entries requested, limit is %d".formatted(entries, maxLimit));
    }
    return answer(context, storedRequest, provider, query, entries);
  }

  private <Q, R> HandlerResult<GNetMessage, MessageEnvelope> answer(GNetMessageContext context,
      GNetMessage storedRequest, IGNetDatasetProvider<Q, R> provider, Q query, int entries) {
    TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
    readOnly.setReadOnly(true);
    GNetDatasetAnswer<R> answer = readOnly.execute(_ -> provider.answer(query));
    GNetDatasetResponseMsg payload = new GNetDatasetResponseMsg(provider.dataset().name(), provider.dataset().version(),
        answer.transferred(), objectMapper.valueToTree(answer.body()));

    // Measured before the answer is stored and logged, so that a refusal does not appear as a delivery. The envelope
    // carries no message id: the consumer keeps no row to correlate, and the measured text is exactly the one sent.
    GNetMessage unsaved = new GNetMessage(null, GNetTime.now(), SendReceivedType.SEND.getValue(), null,
        GNetCoreMessageCode.GT_NET_DATASET_RESPONSE_S.getValue(), null, null);
    MessageEnvelope envelope = createResponseEnvelopeWithPayload(context, unsaved, payload);
    int size = objectMapper.writeValueAsString(envelope).getBytes(StandardCharsets.UTF_8).length;
    if (size > protocolLimits.getMaxResponseBytes()) {
      log.warn("The answer to {}:{} with {} entries has {} bytes and is not sent", provider.dataset().name(),
          provider.dataset().version(), entries, size);
      return refuse(GNetDatasetFailureCodes.RESPONSE_TOO_LARGE, "The answer is too large, ask for fewer entries");
    }
    storeResponseMessage(context, GNetCoreMessageCode.GT_NET_DATASET_RESPONSE_S, null, null, storedRequest);
    gnetExchangeLogJpaRepository.logExchange(context.getRemoteGNet(), provider.dataset().kind(), true, entries,
        answer.found(), answer.transferred());
    log.info("Answered dataset {}:{} for peer {}: {} entries, {} found, {} rows", provider.dataset().name(),
        provider.dataset().version(), context.getRemoteGNet().getIdGNet(), entries, answer.found(),
        answer.transferred());
    return new HandlerResult.ImmediateResponse<>(envelope);
  }

  private <T> T read(GNetMessageContext context, JsonNode tree, Class<T> type) {
    if (tree == null || tree.isNull()) {
      return null;
    }
    try {
      return objectMapper.treeToValue(tree, type);
    } catch (RuntimeException e) {
      log.info("Peer {} sent an unreadable dataset query: {}", context.getRemoteGNet().getIdGNet(), e.getMessage());
      return null;
    }
  }

  private static HandlerResult<GNetMessage, MessageEnvelope> invalidPayload() {
    return refuse(GNetDatasetFailureCodes.INVALID_PAYLOAD, "The dataset query cannot be read");
  }

  private static HandlerResult<GNetMessage, MessageEnvelope> refuse(String code, String reason) {
    return new HandlerResult.ProcessingError<>(code, reason);
  }
}
