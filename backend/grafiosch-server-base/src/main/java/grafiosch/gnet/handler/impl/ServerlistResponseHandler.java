package grafiosch.gnet.handler.impl;

import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.handler.AbstractResponseHandler;
import grafiosch.gnet.handler.GNetMessageContext;
import grafiosch.gnet.handler.GNetServerListImporter;

/**
 * Handler for server list response messages (accept and reject).
 *
 * Processes both GT_NET_UPDATE_SERVERLIST_ACCEPT_S and GT_NET_UPDATE_SERVERLIST_REJECTED_S responses.
 *
 * When accepted, the response includes a list of known servers in the payload, which {@link GNetServerListImporter}
 * merges into the local GTNet table.
 */
@Component
public class ServerlistResponseHandler extends AbstractResponseHandler {

  private static final Logger log = LoggerFactory.getLogger(ServerlistResponseHandler.class);

  @Autowired
  private GNetServerListImporter serverListImporter;

  @Override
  public GNetMessageCode getSupportedMessageCode() {
    return GNetCoreMessageCode.GT_NET_UPDATE_SERVERLIST_ACCEPT_S;
  }

  @Override
  public Set<? extends GNetMessageCode> getSupportedMessageCodes() {
    return Set.of(GNetCoreMessageCode.GT_NET_UPDATE_SERVERLIST_ACCEPT_S,
        GNetCoreMessageCode.GT_NET_UPDATE_SERVERLIST_REJECTED_S);
  }

  @Override
  protected void processResponseSideEffects(GNetMessageContext context, GNetMessage storedMessage) {
    byte messageCodeValue = context.getMessageCodeValue();

    if (messageCodeValue == GNetCoreMessageCode.GT_NET_UPDATE_SERVERLIST_ACCEPT_S.getValue()) {
      log.info("Server list request accepted by {} - message stored with id {}", context.getSourceDomain(),
          storedMessage.getIdGNetMessage());
      serverListImporter.importServerList(context.getMyGNet(), context.getSourceDomain(), context.getPayload(),
          context.getObjectMapper());
    } else {
      log.info("Server list request rejected by {} - message stored with id {}", context.getSourceDomain(),
          storedMessage.getIdGNetMessage());
    }
  }
}
