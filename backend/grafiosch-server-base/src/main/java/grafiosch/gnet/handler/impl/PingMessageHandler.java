package grafiosch.gnet.handler.impl;

import org.springframework.stereotype.Component;

import grafiosch.entities.GNetMessage;
import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.GNetMessageCode;
import grafiosch.gnet.GNetTime;
import grafiosch.gnet.MessageCategory;
import grafiosch.gnet.SendReceivedType;
import grafiosch.gnet.handler.AbstractGNetMessageHandler;
import grafiosch.gnet.handler.GNetMessageContext;
import grafiosch.gnet.handler.HandlerResult;
import grafiosch.gnet.m2m.model.MessageEnvelope;

/**
 * Handler for GT_NET_PING messages.
 *
 * Ping is a lightweight health check that always returns an immediate response and is not persisted. It uses normal
 * GTNet token authentication; only the first-handshake request bypasses incoming-token validation.
 */
@Component
public class PingMessageHandler extends AbstractGNetMessageHandler {

  @Override
  public GNetMessageCode getSupportedMessageCode() {
    return GNetCoreMessageCode.GT_NET_PING;
  }

  @Override
  public MessageCategory getCategory() {
    return MessageCategory.REQUEST;
  }

  @Override
  public HandlerResult<GNetMessage, MessageEnvelope> handle(GNetMessageContext context) {
    // Ping is special: no persistence, immediate response
    GNetMessage responseMsg = new GNetMessage(null, GNetTime.now(), SendReceivedType.ANSWER.getValue(), null,
        GNetCoreMessageCode.GT_NET_PING.getValue(), null, null);

    MessageEnvelope response = new MessageEnvelope(context.getMyGNet(), responseMsg);
    return new HandlerResult.ImmediateResponse<>(response);
  }
}
