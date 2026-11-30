package grafiosch.gnet.handler.impl;

import java.time.LocalDate;

import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.MessageParamDateParser;
import grafiosch.gnet.handler.AbstractAnnouncementHandler;
import grafiosch.gnet.handler.GNetMessageContext;

/**
 * Handler for GT_NET_OPERATION_DISCONTINUED_ALL_C messages.
 *
 * <p>
 * Records the announced shutdown date on the sending remote. The peer keeps being used until that date — the
 * announcement is validated as lying in the future and may precede the shutdown by months, so closing the peer on
 * receipt would throw away a working data source for the whole notice period. From the announced day on,
 * {@code GNetFutureMessageDeliveryTask} sets the remote to {@code SOS_OUT_OF_SERVICE}, which is terminal: it is not
 * lifted by a status check or by an inbound message, and the administrator can then delete the peer.
 * </p>
 */
@Component
public class OperationDiscontinuedHandler extends AbstractAnnouncementHandler {

  @Override
  public GNetMessageCode getSupportedMessageCode() {
    return GNetCoreMessageCode.GT_NET_OPERATION_DISCONTINUED_ALL_C;
  }

  @Override
  protected void processAnnouncementSideEffects(GNetMessageContext context, GNetMessage storedMessage) {
    GNet remoteGNet = context.getRemoteGNet();
    if (remoteGNet == null) {
      return;
    }
    LocalDate closeStartDate = MessageParamDateParser.parseDate(context.getParams(), "closeStartDate");
    if (closeStartDate == null) {
      // Without a readable date nothing can be scheduled; the message stays visible to the administrator.
      return;
    }
    remoteGNet.setCloseStartDate(closeStartDate);
    saveRemoteGNet(remoteGNet);
  }
}
