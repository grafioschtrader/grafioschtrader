package grafiosch.gnet.handler.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyByte;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetEntity;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.AcceptRequestTypes;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetServerOnlineStatusTypes;
import grafiosch.gnet.GNetServerStateTypes;
import grafiosch.gnet.SendReceivedType;
import grafiosch.gnet.handler.GNetMessageContext;
import grafiosch.gnet.handler.HandlerResult;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.repository.GNetJpaRepository;
import grafiosch.repository.GNetMaintenanceWindowJpaRepository;
import grafiosch.repository.GNetMessageJpaRepository;
import tools.jackson.databind.ObjectMapper;

class CancellationAnnouncementHandlerTest {

  private GNetMessageJpaRepository messageRepository = mock(GNetMessageJpaRepository.class);
  private GNetJpaRepository gnetRepository = mock(GNetJpaRepository.class);
  private GNetMaintenanceWindowJpaRepository windowRepository = mock(GNetMaintenanceWindowJpaRepository.class);

  @Test
  void maintenanceCancellationDropsTheWindowsOfTheCorrelatedAnnouncement() throws Exception {
    CancellationAnnouncementHandler handler = handler();
    GNet remote = remote();
    correlate(GNetCoreMessageCode.GT_NET_MAINTENANCE_ALL_C, 41);

    var result = handler.handle(context(remote, GNetCoreMessageCode.GT_NET_MAINTENANCE_CANCEL_ALL_C, 900));

    assertThat(result).isInstanceOf(HandlerResult.NoResponseNeeded.class);
    // Whether a remote is under maintenance is read from its window rows and nowhere else, so deleting them is the
    // whole of the cancellation. The per-kind server state is deliberately not touched.
    verify(windowRepository).deleteByIdGNetMessage(41);
    assertThat(remote.getGnetEntities().getFirst().getServerState()).isEqualTo(GNetServerStateTypes.SS_OPEN);
  }

  @Test
  void discontinuationCancellationRevivesAPeerThatIsAlreadyOutOfService() throws Exception {
    CancellationAnnouncementHandler handler = handler();
    GNet remote = remote();
    remote.setCloseStartDate(LocalDate.now().plusDays(30));
    remote.setServerOnline(GNetServerOnlineStatusTypes.SOS_OUT_OF_SERVICE);
    correlate(GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_ALL_C, 42);

    var result = handler.handle(context(remote, GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_CANCEL_ALL_C, 900));

    assertThat(result).isInstanceOf(HandlerResult.NoResponseNeeded.class);
    assertThat(remote.getCloseStartDate()).isNull();
    // SOS_UNKNOWN rather than SOS_ONLINE: the next status check decides whether the peer is really reachable again.
    assertThat(remote.getServerOnline()).isEqualTo(GNetServerOnlineStatusTypes.SOS_UNKNOWN);
    verify(windowRepository, never()).deleteByIdGNetMessage(any());
  }

  @Test
  void rejectsCancellationWhoseOriginalCannotBeCorrelated() throws Exception {
    CancellationAnnouncementHandler handler = handler();
    when(messageRepository.findByIdGNetAndSendRecvAndIdSourceGNetMessageAndMessageCode(any(), anyByte(), any(),
        anyByte())).thenReturn(Optional.empty());

    var result = handler.handle(context(remote(), GNetCoreMessageCode.GT_NET_MAINTENANCE_CANCEL_ALL_C, 900));

    assertThat(result).isInstanceOf(HandlerResult.ProcessingError.class);
  }

  private void correlate(GNetCoreMessageCode originalCode, int originalId) {
    GNetMessage original = new GNetMessage();
    original.setIdGNetMessage(originalId);
    when(messageRepository.findByIdGNetAndSendRecvAndIdSourceGNetMessageAndMessageCode(7,
        SendReceivedType.RECEIVED.getValue(), 900, originalCode.getValue())).thenReturn(Optional.of(original));
    when(messageRepository.saveMsg(any())).thenAnswer(invocation -> invocation.getArgument(0));
    when(messageRepository.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
  }

  private CancellationAnnouncementHandler handler() {
    CancellationAnnouncementHandler handler = new CancellationAnnouncementHandler();
    ReflectionTestUtils.setField(handler, "gnetMessageJpaRepository", messageRepository);
    ReflectionTestUtils.setField(handler, "gnetMessageJpaRepositoryFull", messageRepository);
    ReflectionTestUtils.setField(handler, "gnetJpaRepository", gnetRepository);
    ReflectionTestUtils.setField(handler, "gnetMaintenanceWindowJpaRepository", windowRepository);
    return handler;
  }

  private GNetMessageContext context(GNet remote, GNetCoreMessageCode code, Integer originalId) {
    MessageEnvelope request = new MessageEnvelope();
    request.messageCode = code.getValue();
    request.idOriginalMessage = originalId;
    request.timestamp = LocalDateTime.now();
    return new GNetMessageContext(local(), remote, request, List.of(), new ObjectMapper());
  }

  private GNet local() {
    GNet local = new GNet();
    local.setIdGNet(1);
    local.setDomainRemoteName("https://local");
    return local;
  }

  private GNet remote() {
    GNet remote = new GNet();
    remote.setIdGNet(7);
    GNetEntity entity = new GNetEntity();
    entity.setAcceptRequest(AcceptRequestTypes.AC_OPEN);
    entity.setServerState(GNetServerStateTypes.SS_OPEN);
    remote.setGnetEntities(new java.util.ArrayList<>(List.of(entity)));
    return remote;
  }
}
