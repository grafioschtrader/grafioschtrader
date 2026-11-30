package grafiosch.gnet.handler.impl;

import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.GNetServerOnlineStatusTypes;
import grafiosch.gnet.GNetServerStateTypes;
import grafiosch.gnet.handler.AbstractAnnouncementHandler;
import grafiosch.gnet.handler.GNetMessageContext;

/**
 * Handler for GT_NET_OFFLINE_ALL_C messages.
 *
 * Processes offline announcements from remote servers. The remote server has gone offline and it is unknown when it
 * will be back online. This may be a restart or a shutdown.
 *
 * Records the remote as offline and closes every entity kind, so a graceful shutdown is visible before the next
 * outbound send fails.
 */
@Component
public class OfflineAnnouncementHandler extends AbstractAnnouncementHandler {

  @Override
  public GNetMessageCode getSupportedMessageCode() {
    return GNetCoreMessageCode.GT_NET_OFFLINE_ALL_C;
  }

  @Override
  protected void processAnnouncementSideEffects(GNetMessageContext context, GNetMessage storedMessage) {
    GNet remoteGNet = context.getRemoteGNet();
    if (remoteGNet == null) {
      return;
    }

    // Both halves are needed. Closing the entity kinds alone left the peer recorded as online with everything closed,
    // because the status synchronization that runs ahead of every handler had already forced SOS_ONLINE - the peer had
    // after all just communicated. That synchronization now skips this code, so the announcement is what decides.
    remoteGNet.setServerOnline(GNetServerOnlineStatusTypes.SOS_OFFLINE);
    remoteGNet.getGnetEntities().forEach(entity -> entity.setServerState(GNetServerStateTypes.SS_CLOSED));
    saveRemoteGNet(remoteGNet);
  }
}
