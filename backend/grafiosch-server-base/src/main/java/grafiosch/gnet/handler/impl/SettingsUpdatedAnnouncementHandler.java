package grafiosch.gnet.handler.impl;

import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.handler.AbstractAnnouncementHandler;
import grafiosch.gnet.handler.GNetMessageContext;

/**
 * Handler for GT_NET_SETTINGS_UPDATED_ALL_C messages.
 *
 * Processes settings update announcements from remote servers. When a remote server updates their GTNet or GNetEntity
 * settings (dailyRequestLimit, acceptRequest, serverState, maxLimit), they broadcast this announcement.
 *
 * The actual settings sync happens automatically via updateRemoteGNetFromEnvelope() which processes the
 * MessageEnvelope.sourceGNet before this handler runs. This handler exists primarily to acknowledge the announcement
 * and ensure the updated remote entry is persisted.
 */
@Component
public class SettingsUpdatedAnnouncementHandler extends AbstractAnnouncementHandler {

  @Override
  public GNetMessageCode getSupportedMessageCode() {
    return GNetCoreMessageCode.GT_NET_SETTINGS_UPDATED_ALL_C;
  }

  @Override
  protected void processAnnouncementSideEffects(GNetMessageContext context, GNetMessage storedMessage) {
    GNet remoteGNet = context.getRemoteGNet();
    if (remoteGNet == null) {
      return;
    }

    // Settings are already synced via updateRemoteGNetFromEnvelope() which runs before handlers.
    // Just save the updated remote entry to ensure all changes are persisted.
    saveRemoteGNet(remoteGNet);
  }
}
