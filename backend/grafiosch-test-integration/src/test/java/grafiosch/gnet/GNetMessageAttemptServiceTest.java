package grafiosch.gnet;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import grafiosch.entities.GNetMessageAttempt;

class GNetMessageAttemptServiceTest {

  @Test
  void actualFailuresRemainRetryableAndObservable() {
    GNetMessageAttempt attempt = new GNetMessageAttempt(2, 7);

    attempt.recordFailedTry("Peer unreachable");

    assertThat(attempt.getAttemptStatus()).isEqualTo(GNetMessageAttemptStatus.RETRYABLE_FAILURE);
    assertThat(attempt.getTryCount()).isEqualTo(1);
    assertThat(attempt.getLastAttemptTimestamp()).isNotNull();
    assertThat(attempt.getLastError()).isEqualTo("Peer unreachable");
    assertThat(GNetMessageAttemptService.determineDeliveryStatus(List.of(attempt))).isEqualTo(DeliveryStatus.PENDING);
  }

  @Test
  void skippedHandshakeDoesNotCountAsATry() {
    GNetMessageAttempt attempt = new GNetMessageAttempt(2, 7);

    attempt.markWaitingForHandshake();

    assertThat(attempt.getAttemptStatus()).isEqualTo(GNetMessageAttemptStatus.WAITING_HANDSHAKE);
    assertThat(attempt.getTryCount()).isZero();
    assertThat(attempt.getLastAttemptTimestamp()).isNull();
    assertThat(GNetMessageAttemptService.determineDeliveryStatus(List.of(attempt))).isEqualTo(DeliveryStatus.PENDING);
  }

  @Test
  void allTerminalFailuresMakeTheMessageFailed() {
    GNetMessageAttempt retired = new GNetMessageAttempt(2, 7);
    retired.markPeerOutOfService();
    GNetMessageAttempt expired = new GNetMessageAttempt(3, 7);
    expired.markExpired();

    assertThat(GNetMessageAttemptService.determineDeliveryStatus(List.of(retired, expired)))
        .isEqualTo(DeliveryStatus.FAILED);
  }

  @Test
  void anyDeliveredTargetKeepsTheAggregateDelivered() {
    GNetMessageAttempt delivered = new GNetMessageAttempt(2, 7);
    delivered.recordSuccessfulTry();
    GNetMessageAttempt retired = new GNetMessageAttempt(3, 7);
    retired.markPeerOutOfService();

    assertThat(GNetMessageAttemptService.determineDeliveryStatus(List.of(delivered, retired)))
        .isEqualTo(DeliveryStatus.DELIVERED);
    assertThat(delivered.isHasSend()).isTrue();
    assertThat(delivered.getTryCount()).isEqualTo(1);
    assertThat(delivered.getSendTimestamp()).isNotNull();
  }

  @Test
  void aMessageWithoutTargetsRemainsPending() {
    assertThat(GNetMessageAttemptService.determineDeliveryStatus(List.of())).isEqualTo(DeliveryStatus.PENDING);
  }
}
