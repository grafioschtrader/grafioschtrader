package grafiosch.gnet.handler.impl;

import java.util.Set;

import org.springframework.stereotype.Component;

import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.handler.AbstractAnnouncementHandler;
import grafiosch.gnet.handler.GNetMessageContext;

/**
 * Handler for admin-to-admin messages (GT_NET_ADMIN_MESSAGE_SEL_C).
 *
 * Admin messages are informational communications between GTNet administrators. They are stored for viewing but do not
 * trigger any automatic side effects. The visibility of these messages is controlled by the {@code visibility} field on
 * the GNetMessage entity.
 *
 * <p>
 * GT_NET_ADMIN_MESSAGE_SEL_C (30) - Targeted message to a specific GTNet domain. Multi-target delivery is handled via
 * GNetMessageAttempt entries and background processing.
 * </p>
 */
@Component
public class AdminMessageAnnouncementHandler extends AbstractAnnouncementHandler {

  @Override
  public GNetMessageCode getSupportedMessageCode() {
    return GNetCoreMessageCode.GT_NET_ADMIN_MESSAGE_SEL_C;
  }

  @Override
  public Set<? extends GNetMessageCode> getSupportedMessageCodes() {
    return Set.of(GNetCoreMessageCode.GT_NET_ADMIN_MESSAGE_SEL_C);
  }

  @Override
  protected void processAnnouncementSideEffects(GNetMessageContext context, GNetMessage storedMessage) {
    // Admin messages are purely informational - no side effects needed.
    // The message is stored by AbstractAnnouncementHandler.storeIncomingMessage() and can be viewed by admins.
  }
}
