package grafiosch.gnet.handler.impl;

import java.time.LocalDateTime;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMaintenanceWindow;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.MessageParamDateParser;
import grafiosch.gnet.handler.AbstractAnnouncementHandler;
import grafiosch.gnet.handler.GNetMessageContext;
import grafiosch.repository.GNetMaintenanceWindowJpaRepository;

/**
 * Handler for GT_NET_MAINTENANCE_ALL_C messages.
 *
 * <p>
 * Records the announced window as a {@link GNetMaintenanceWindow} of the sending remote. It does not change the
 * remote's server state: the announcement usually arrives long before the window starts, and a state written now would
 * be both premature and short-lived, because the next status check and the remote's next message overwrite it. Every
 * place that would contact the peer asks instead whether the current time falls into one of its windows, so the effect
 * begins exactly at {@code fromDateTime} and ends by itself at {@code toDateTime}.
 * </p>
 *
 * <p>
 * A remote may announce several windows. Re-delivery of the same announcement is an update of the existing row, keyed
 * by remote and the two window bounds.
 * </p>
 */
@Component
public class MaintenanceAnnouncementHandler extends AbstractAnnouncementHandler {

  @Autowired
  private GNetMaintenanceWindowJpaRepository gnetMaintenanceWindowJpaRepository;

  @Override
  public GNetMessageCode getSupportedMessageCode() {
    return GNetCoreMessageCode.GT_NET_MAINTENANCE_ALL_C;
  }

  @Override
  protected void processAnnouncementSideEffects(GNetMessageContext context, GNetMessage storedMessage) {
    GNet remoteGNet = context.getRemoteGNet();
    if (remoteGNet == null) {
      return;
    }
    LocalDateTime fromDateTime = MessageParamDateParser.parseDateTime(context.getParams(), "fromDateTime");
    LocalDateTime toDateTime = MessageParamDateParser.parseDateTime(context.getParams(), "toDateTime");
    if (fromDateTime == null || toDateTime == null || !toDateTime.isAfter(fromDateTime)) {
      // A window we cannot read is not turned into an outage: the message stays visible to the administrator.
      return;
    }
    GNetMaintenanceWindow window = gnetMaintenanceWindowJpaRepository
        .findByIdGNetAndFromDateTimeAndToDateTime(remoteGNet.getIdGNet(), fromDateTime, toDateTime)
        .orElseGet(() -> new GNetMaintenanceWindow(remoteGNet.getIdGNet(), storedMessage.getIdGNetMessage(),
            fromDateTime, toDateTime));
    window.setIdGNetMessage(storedMessage.getIdGNetMessage());
    gnetMaintenanceWindowJpaRepository.save(window);
  }
}
