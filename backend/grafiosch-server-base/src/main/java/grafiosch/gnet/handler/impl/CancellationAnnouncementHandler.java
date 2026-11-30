package grafiosch.gnet.handler.impl;

import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.GNetServerOnlineStatusTypes;
import grafiosch.gnet.SendReceivedType;
import grafiosch.gnet.handler.AbstractAnnouncementHandler;
import grafiosch.gnet.handler.GNetMessageContext;
import grafiosch.gnet.handler.ValidationResult;
import grafiosch.repository.GNetMaintenanceWindowJpaRepository;
import grafiosch.repository.GNetMessageJpaRepository;

/**
 * Handles maintenance and operation-discontinuation cancellations.
 *
 * <p>
 * Both codes undo exactly what their announcement recorded: a maintenance cancellation deletes the windows its
 * announcement created, a discontinuation cancellation drops the announced shutdown date and, if the peer has already
 * gone out of service, puts it back to {@code SOS_UNKNOWN} so the next status check re-probes it rather than assuming
 * it is up.
 * </p>
 */
@Component
public class CancellationAnnouncementHandler extends AbstractAnnouncementHandler {

  private static final String ORIGINAL_MESSAGE = "originalMessage";

  @Autowired
  private GNetMessageJpaRepository gnetMessageJpaRepositoryFull;

  @Autowired
  private GNetMaintenanceWindowJpaRepository gnetMaintenanceWindowJpaRepository;

  @Override
  public GNetMessageCode getSupportedMessageCode() {
    return GNetCoreMessageCode.GT_NET_MAINTENANCE_CANCEL_ALL_C;
  }

  @Override
  public Set<? extends GNetMessageCode> getSupportedMessageCodes() {
    return Set.of(GNetCoreMessageCode.GT_NET_MAINTENANCE_CANCEL_ALL_C,
        GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_CANCEL_ALL_C);
  }

  @Override
  protected ValidationResult validateAnnouncement(GNetMessageContext context) {
    GNet remoteGNet = context.getRemoteGNet();
    if (remoteGNet == null) {
      return ValidationResult.invalid("UNKNOWN_REMOTE", "Cancellation from unknown domain");
    }
    if (context.getIdOriginalMessage() == null) {
      return ValidationResult.invalid("MISSING_ORIGINAL_MESSAGE", "Cancellation does not reference an announcement");
    }

    byte originalCode = context.getMessageCodeValue() == GNetCoreMessageCode.GT_NET_MAINTENANCE_CANCEL_ALL_C.getValue()
        ? GNetCoreMessageCode.GT_NET_MAINTENANCE_ALL_C.getValue()
        : GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_ALL_C.getValue();
    GNetMessage original = gnetMessageJpaRepositoryFull
        .findByIdGNetAndSendRecvAndIdSourceGNetMessageAndMessageCode(remoteGNet.getIdGNet(),
            SendReceivedType.RECEIVED.getValue(), context.getIdOriginalMessage(), originalCode)
        .orElse(null);
    if (original == null) {
      return ValidationResult.invalid("ORIGINAL_MESSAGE_NOT_FOUND",
          "The referenced announcement was not received from this domain");
    }
    context.setHandlerData(ORIGINAL_MESSAGE, original);
    return ValidationResult.ok();
  }

  @Override
  protected GNetMessage storeIncomingMessage(GNetMessageContext context) {
    GNetMessage cancellation = super.storeIncomingMessage(context);
    GNetMessage original = context.getHandlerData(ORIGINAL_MESSAGE, GNetMessage.class);
    cancellation.setIdOriginalMessage(original.getIdGNetMessage());
    return gnetMessageJpaRepositoryFull.save(cancellation);
  }

  @Override
  protected void processAnnouncementSideEffects(GNetMessageContext context, GNetMessage storedMessage) {
    GNetMessage original = context.getHandlerData(ORIGINAL_MESSAGE, GNetMessage.class);
    if (context.getMessageCodeValue() == GNetCoreMessageCode.GT_NET_MAINTENANCE_CANCEL_ALL_C.getValue()) {
      // The windows the cancelled announcement created disappear with it, which is all it takes: whether a remote is
      // under maintenance is evaluated from those rows and nowhere else.
      gnetMaintenanceWindowJpaRepository.deleteByIdGNetMessage(original.getIdGNetMessage());
      return;
    }
    // Discontinuation cancelled. Drop a shutdown that has not taken effect yet, and revive a peer that is already out
    // of service: SOS_UNKNOWN rather than SOS_ONLINE, so the next status check decides whether it is really reachable.
    GNet remoteGNet = context.getRemoteGNet();
    remoteGNet.setCloseStartDate(null);
    if (remoteGNet.isOutOfService()) {
      remoteGNet.setServerOnline(GNetServerOnlineStatusTypes.SOS_UNKNOWN);
    }
    saveRemoteGNet(remoteGNet);
  }
}
