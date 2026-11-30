package grafioschtrader.gtnet.handler.impl;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import grafiosch.entities.GNetMessage;
import grafiosch.gnet.handler.AbstractResponseHandler;
import grafiosch.gnet.handler.GNetMessageContext;
import grafioschtrader.gtnet.GTNetMessageCodeType;
import grafioschtrader.gtnet.model.msg.LastpriceExchangeMsg;

/**
 * Handler for GT_NET_LASTPRICE_PUSH_ACK_S responses.
 *
 * Processes acknowledgments from remote servers after we pushed intraday price data to them. The acknowledgment
 * contains the count of records the remote server accepted.
 *
 * This completes the push flow:
 * <ol>
 * <li>We sent EXCHANGE request and received "want to receive" markers</li>
 * <li>We sent PUSH with intraday prices</li>
 * <li>Remote server responds with this ACK containing acceptedCount</li>
 * </ol>
 *
 * @see GTNetMessageCodeType#GT_NET_LASTPRICE_PUSH_ACK_S
 * @see LastpricePushHandler
 */
@Component
public class LastpricePushAckHandler extends AbstractResponseHandler {

  private static final Logger log = LoggerFactory.getLogger(LastpricePushAckHandler.class);

  @Override
  public GTNetMessageCodeType getSupportedMessageCode() {
    return GTNetMessageCodeType.GT_NET_LASTPRICE_PUSH_ACK_S;
  }

  @Override
  protected void processResponseSideEffects(GNetMessageContext context, GNetMessage storedMessage) {
    Integer acceptedCount = null;
    String remoteDomain = context.getRemoteGNet() != null ? context.getRemoteGNet().getDomainRemoteName() : "unknown";

    if (context.hasPayload()) {
      try {
        LastpriceExchangeMsg ackPayload = context.getPayloadAs(LastpriceExchangeMsg.class);
        if (ackPayload != null) {
          acceptedCount = ackPayload.acceptedCount;
        }
      } catch (Exception e) {
        log.warn("Failed to parse lastprice push ACK payload from {}: {}", remoteDomain, e.getMessage());
      }
    }

    if (acceptedCount != null) {
      log.info("Lastprice push to {} acknowledged: {} records accepted", remoteDomain, acceptedCount);
    } else {
      log.info("Lastprice push to {} acknowledged (no count in response)", remoteDomain);
    }
  }
}
