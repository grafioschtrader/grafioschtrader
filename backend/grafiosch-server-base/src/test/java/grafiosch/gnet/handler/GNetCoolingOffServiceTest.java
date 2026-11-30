package grafiosch.gnet.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCodeRegistry;
import grafiosch.repository.GNetMessageJpaRepository;

class GNetCoolingOffServiceTest {

  private final GNetMessageJpaRepository messageRepository = mock(GNetMessageJpaRepository.class);
  private final GNetMessageCodeRegistry codeRegistry = new GNetMessageCodeRegistry();
  private final GNetCoolingOffService service = new GNetCoolingOffService(messageRepository, codeRegistry);

  @Test
  void returnsOriginalRejectionAndCeilingOfRemainingDays() {
    GNet remote = remote(7);
    GNetMessage response = response(LocalDateTime.now(ZoneOffset.UTC).minusHours(12), (short) 2);
    when(messageRepository.findLatestCoolingOffResponse(7, GNetCoreMessageCode.GT_NET_DATA_REQUEST_SEL_RR_C.getValue(),
        (byte) 1, (byte) 0)).thenReturn(response);

    var period = service.findActive(remote, GNetCoreMessageCode.GT_NET_DATA_REQUEST_SEL_RR_C.getValue());

    assertThat(period).isPresent();
    assertThat(period.orElseThrow().responseCode()).isEqualTo(GNetCoreMessageCode.GT_NET_DATA_REQUEST_REJECTED_S);
    assertThat(period.orElseThrow().remainingDays()).isEqualTo(2);
  }

  @Test
  void ignoresWaitDaysStoredWithAnAcceptance() {
    GNet remote = remote(7);
    GNetMessage response = response(LocalDateTime.now(ZoneOffset.UTC).minusHours(1), (short) 10);
    response.setMessageCode(GNetCoreMessageCode.GT_NET_UPDATE_SERVERLIST_ACCEPT_S);
    when(messageRepository.findLatestCoolingOffResponse(7,
        GNetCoreMessageCode.GT_NET_UPDATE_SERVERLIST_SEL_RR_C.getValue(), (byte) 1, (byte) 0)).thenReturn(response);

    assertThat(service.findActive(remote, GNetCoreMessageCode.GT_NET_UPDATE_SERVERLIST_SEL_RR_C.getValue())).isEmpty();
  }

  @Test
  void ignoresExpiredPeriod() {
    GNet remote = remote(7);
    GNetMessage response = response(LocalDateTime.now(ZoneOffset.UTC).minusDays(2), (short) 1);
    when(messageRepository.findLatestCoolingOffResponse(7, GNetCoreMessageCode.GT_NET_DATA_REQUEST_SEL_RR_C.getValue(),
        (byte) 1, (byte) 0)).thenReturn(response);

    assertThat(service.findActive(remote, GNetCoreMessageCode.GT_NET_DATA_REQUEST_SEL_RR_C.getValue())).isEmpty();
  }

  private GNet remote(Integer id) {
    GNet gnet = new GNet();
    gnet.setIdGNet(id);
    return gnet;
  }

  private GNetMessage response(LocalDateTime timestamp, short waitDays) {
    GNetMessage response = new GNetMessage();
    response.setTimestamp(timestamp);
    response.setMessageCode(GNetCoreMessageCode.GT_NET_DATA_REQUEST_REJECTED_S);
    response.setWaitDaysApply(waitDays);
    return response;
  }
}
