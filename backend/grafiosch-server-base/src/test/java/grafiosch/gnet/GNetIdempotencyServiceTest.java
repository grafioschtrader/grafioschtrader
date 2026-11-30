package grafiosch.gnet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMessage;
import grafiosch.entities.GNetMessage.GNetMessageParam;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.repository.GNetMessageJpaRepository;

/**
 * Guards how a repeated delivery is recognized and answered. Redelivery is a normal event: both delivery tasks re-send
 * the same persisted message and the envelope carries its id unchanged, so a retry after a lost response is
 * byte-identical.
 */
class GNetIdempotencyServiceTest {

  private static final byte DATA_REQUEST = GNetCoreMessageCode.GT_NET_DATA_REQUEST_SEL_RR_C.getValue();
  private static final byte MAINTENANCE = GNetCoreMessageCode.GT_NET_MAINTENANCE_ALL_C.getValue();
  private static final byte TOKEN_REFRESH_ACCEPT = GNetCoreMessageCode.GT_NET_TOKEN_REFRESH_ACCEPT_S.getValue();
  private static final Integer ID_PEER = 7;
  private static final Integer SENDER_LOCAL_ID = 11;
  private static final Integer OUR_LOCAL_ID = 500;

  private final GNetMessageJpaRepository messageRepository = mock(GNetMessageJpaRepository.class);
  /** The real registry, because what a code is has to be the protocol's answer and not a stub's. */
  private final GNetMessageCodeRegistry messageCodeRegistry = new GNetMessageCodeRegistry();
  private final GNetIdempotencyService idempotencyService = new GNetIdempotencyService(messageRepository,
      messageCodeRegistry);

  @Test
  void answersARepeatedRequestWithTheAnswerItAlreadyGot() {
    GNetMessage previous = receivedRow(DATA_REQUEST);
    GNetMessage answer = sentAnswer(TOKEN_REFRESH_ACCEPT, Map.of("tokenThis", new GNetMessageParam("abc")));
    when(messageRepository.findByReplyTo(OUR_LOCAL_ID)).thenReturn(List.of(answer));

    MessageEnvelope replay = idempotencyService.replayOutcome(myGNet(), previous, DATA_REQUEST);

    // The parameters come back with it, which is what makes a repeated token refresh return the same token pair
    // instead of rotating again.
    assertThat(replay.messageCode).isEqualTo(TOKEN_REFRESH_ACCEPT);
    assertThat(replay.gnetMessageParamMap.get("tokenThis").getParamValue()).isEqualTo("abc");
  }

  @Test
  void acknowledgesARepeatedAnnouncementWithoutRepeatingIt() {
    when(messageRepository.findByReplyTo(anyInt())).thenReturn(List.of());

    MessageEnvelope replay = idempotencyService.replayOutcome(myGNet(), receivedRow(MAINTENANCE), MAINTENANCE);

    assertThat(replay.messageCode).isEqualTo(GNetCoreMessageCode.GT_NET_ACK_S.getValue());
    assertThat(replay.errorMsgCode).isEqualTo(GNetIdempotencyService.DUPLICATE_DELIVERY);
  }

  @Test
  void ignoresAnInboundRowWhenLookingForTheAnswerWeSent() {
    // findByReplyTo returns whatever hangs off the request; only the row we sent is the answer the peer received.
    GNetMessage inboundNoise = receivedRow(DATA_REQUEST);
    when(messageRepository.findByReplyTo(anyInt())).thenReturn(List.of(inboundNoise));

    MessageEnvelope replay = idempotencyService.replayOutcome(myGNet(), receivedRow(DATA_REQUEST), DATA_REQUEST);

    assertThat(replay.messageCode).isEqualTo(GNetCoreMessageCode.GT_NET_DEFERRED_S.getValue());
  }

  private static GNetMessage receivedRow(byte messageCode) {
    GNetMessage message = new GNetMessage(ID_PEER, LocalDateTime.now(ZoneOffset.UTC),
        SendReceivedType.RECEIVED.getValue(), null, messageCode, null, null);
    message.setIdGNetMessage(OUR_LOCAL_ID);
    message.setIdSourceGNetMessage(SENDER_LOCAL_ID);
    return message;
  }

  private static GNetMessage sentAnswer(byte messageCode, Map<String, GNetMessageParam> params) {
    return new GNetMessage(ID_PEER, LocalDateTime.now(ZoneOffset.UTC), SendReceivedType.SEND.getValue(), OUR_LOCAL_ID,
        messageCode, null, params);
  }

  private static GNet myGNet() {
    GNet myGNet = new GNet();
    myGNet.setIdGNet(1);
    myGNet.setDomainRemoteName("http://192.0.2.20:8080");
    return myGNet;
  }

}
