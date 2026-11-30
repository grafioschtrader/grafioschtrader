package grafiosch.gnet;

import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.repository.GNetMessageJpaRepository;

/**
 * Recognizes a message that has already been delivered and answers it from what the first delivery produced.
 *
 * <p>
 * Redelivery is a normal event rather than an attack: both delivery tasks re-send the same persisted
 * {@code GNetMessage}, and the envelope carries its id unchanged, so a retry after a lost response is byte-identical.
 * Without this the second delivery would insert a second row, repeat the handler's side effects and charge the peer's
 * daily budget again.
 * </p>
 *
 * <p>
 * The identity is the peer-scoped triple {@code (id_g_net, send_recv, id_source_g_net_message)}, backed by the unique
 * key {@code uk_g_net_message_source}. The sender-local id alone is not an identity: it is only unique within the
 * sending instance.
 * </p>
 *
 * <p>
 * The first handshake is outside this mechanism. It has no peer row and no stored message until it is accepted, so
 * there is nothing to key on; a repeat is refused deterministically by the handler's own
 * {@code HANDSHAKE_ALREADY_ESTABLISHED}, which is its idempotency.
 * </p>
 */
@Service
public class GNetIdempotencyService {

  /** Marks every answer that was produced by recognizing a repeat rather than by processing it again. */
  public static final String DUPLICATE_DELIVERY = "DUPLICATE_DELIVERY";

  private final GNetMessageJpaRepository gnetMessageJpaRepository;

  private final GNetMessageCodeRegistry messageCodeRegistry;

  /**
   * @param gnetMessageJpaRepository the message repository
   * @param messageCodeRegistry       the protocol registry, which answers what kind of message a code is
   */
  public GNetIdempotencyService(GNetMessageJpaRepository gnetMessageJpaRepository,
      GNetMessageCodeRegistry messageCodeRegistry) {
    this.gnetMessageJpaRepository = gnetMessageJpaRepository;
    this.messageCodeRegistry = messageCodeRegistry;
  }

  /**
   * The row an earlier delivery of this envelope created.
   *
   * @param remoteGNet the local entry of the sending peer, null when the peer is not known yet
   * @param me          the received envelope
   * @return the row of the first delivery, empty when this envelope has not been seen before
   */
  public Optional<GNetMessage> findPreviousDelivery(GNet remoteGNet, MessageEnvelope me) {
    if (remoteGNet == null || me.idSourceGNetMessage == null) {
      return Optional.empty();
    }
    return gnetMessageJpaRepository.findByIdGNetAndSendRecvAndIdSourceGNetMessage(remoteGNet.getIdGNet(),
        SendReceivedType.RECEIVED.getValue(), me.idSourceGNetMessage);
  }

  /**
   * Rebuilds the answer the peer was given the first time.
   *
   * <p>
   * A request that was answered has its answer stored with {@code reply_to} pointing at the request row, so the answer
   * is reproduced from that row — parameters included, which is what makes a repeated token refresh return the same
   * token pair. A request that is still awaiting an administrator gets the same deferred acknowledgement it got the
   * first time, and an announcement gets an acknowledgement carrying {@link #DUPLICATE_DELIVERY}, so the sender can
   * tell a recognized repeat apart from a fresh receipt.
   * </p>
   *
   * <p>
   * What cannot be reproduced is the optional JSON payload of the original answer: {@code g_net_message} stores no
   * payload. That is why a handler whose answer carries one declares itself a side-effect-free query and is run again
   * instead of replayed.
   * </p>
   *
   * @param myGNet      the local GTNet entry
   * @param previousRow  the row the first delivery created
   * @param originalCode the message code of the delivery being repeated
   * @return the envelope to answer the repeat with
   */
  public MessageEnvelope replayOutcome(GNet myGNet, GNetMessage previousRow, byte originalCode) {
    List<GNetMessage> answers = gnetMessageJpaRepository.findByReplyTo(previousRow.getIdGNetMessage());
    Optional<GNetMessage> storedAnswer = answers.stream()
        .filter(answer -> answer.getSendRecv() == SendReceivedType.SEND).findFirst();

    if (storedAnswer.isPresent()) {
      // Returned as it stands, including its own errorMsgCode: the peer must see the same decision it was given the
      // first time, not a marker that overwrites the reason for it.
      return new MessageEnvelope(myGNet, storedAnswer.get());
    }

    GNetProtocolDescriptor originalDescriptor = messageCodeRegistry.getDescriptor(originalCode);
    boolean awaitingDecision = originalDescriptor != null && originalDescriptor.category() == MessageCategory.REQUEST;
    GNetMessageCode answerCode = awaitingDecision ? GNetCoreMessageCode.GT_NET_DEFERRED_S
        : GNetCoreMessageCode.GT_NET_ACK_S;
    GNetMessage answer = new GNetMessage(previousRow.getIdGNet(), GNetTime.now(), SendReceivedType.ANSWER.getValue(),
        null, answerCode.getValue(),
        awaitingDecision ? "Already received, still awaiting a decision" : "Already received", null);
    answer.setErrorMsgCode(DUPLICATE_DELIVERY);
    return new MessageEnvelope(myGNet, answer);
  }

  /**
   * Whether this code prefers to run again over being replayed from the store.
   *
   * @param messageCode the code of the repeated delivery
   * @return true when the protocol declares the code a side-effect-free query
   * @see GNetProtocolDescriptor#reprocessable()
   */
  public boolean prefersReprocessing(byte messageCode) {
    GNetProtocolDescriptor descriptor = messageCodeRegistry.getDescriptor(messageCode);
    return descriptor != null && descriptor.reprocessable();
  }
}
