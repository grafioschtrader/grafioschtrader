package grafiosch.gnet.handler.impl;

import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import grafiosch.entities.GNet;
import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.IExchangeKindType;
import grafiosch.gnet.handler.AbstractDataRequestAcceptHandler;
import grafiosch.gnet.handler.GNetMessageContext;

/**
 * Handler for GT_NET_DATA_REQUEST_ACCEPT_S messages.
 *
 * Processes acceptance responses to our data exchange requests. The remote server has accepted our request to exchange
 * data. Updates the local GNetConfigEntity exchange status to add RECEIVE capability for the accepted entity kinds.
 */
@Component
public class DataRequestAcceptHandler extends AbstractDataRequestAcceptHandler {

  private static final Logger log = LoggerFactory.getLogger(DataRequestAcceptHandler.class);

  @Override
  public GNetMessageCode getSupportedMessageCode() {
    return GNetCoreMessageCode.GT_NET_DATA_REQUEST_ACCEPT_S;
  }

  @Override
  protected void processResponseSideEffects(GNetMessageContext context, GNetMessage storedMessage) {
    log.info("Data request accepted by {} - message stored with id {}", context.getSourceDomain(),
        storedMessage.getIdGNetMessage());

    GNet remoteGNet = context.getRemoteGNet();
    if (remoteGNet == null) {
      log.warn("No remote GTNet found for accept response from {}", context.getSourceDomain());
      return;
    }

    Set<IExchangeKindType> acceptedKinds = getRespondedEntityKinds(context);

    if (acceptedKinds.isEmpty()) {
      // Nothing is granted on a decision whose subject cannot be read. Widening this to every syncable kind is
      // exactly the over-grant the accept path used to perform.
      log.warn("No entity kinds found in original request for accept from {}, granting nothing",
          context.getSourceDomain());
      return;
    }

    for (IExchangeKindType kind : acceptedKinds) {
      updateEntityForReceive(remoteGNet, kind);
    }

    saveRemoteGNet(remoteGNet);
    log.info("Created GNetConfigEntity with RECEIVE capability for {} entity kinds from {}", acceptedKinds.size(),
        context.getSourceDomain());

    triggerExchangeSyncTask(context);
  }
}
