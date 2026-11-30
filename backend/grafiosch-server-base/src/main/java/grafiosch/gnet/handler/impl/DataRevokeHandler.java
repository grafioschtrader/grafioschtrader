package grafiosch.gnet.handler.impl;

import java.util.Set;

import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.IExchangeKindType;
import grafiosch.gnet.handler.AbstractDataRevokeHandler;
import grafiosch.gnet.handler.GNetMessageContext;

/**
 * Handler for GT_NET_DATA_REVOKE_SEL_C messages.
 *
 * Processes revocations for any combination of syncable data types via the entityKinds parameter. A revoke without a
 * readable entityKinds parameter revokes nothing, see {@link AbstractDataRevokeHandler}; the sender refuses to send
 * one.
 */
@Component
public class DataRevokeHandler extends AbstractDataRevokeHandler {

  @Override
  public GNetMessageCode getSupportedMessageCode() {
    return GNetCoreMessageCode.GT_NET_DATA_REVOKE_SEL_C;
  }

  @Override
  protected void processAnnouncementSideEffects(GNetMessageContext context, GNetMessage storedMessage) {
    GNet remoteGNet = context.getRemoteGNet();
    if (remoteGNet == null) {
      return;
    }

    Set<IExchangeKindType> revokedKinds = getRevokedEntityKinds(context);

    for (IExchangeKindType kind : revokedKinds) {
      updateEntityForRevoke(remoteGNet, kind);
    }

    saveRemoteGNet(remoteGNet);
  }
}
