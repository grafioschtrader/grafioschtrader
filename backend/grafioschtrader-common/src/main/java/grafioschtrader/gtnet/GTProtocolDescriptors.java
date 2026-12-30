package grafioschtrader.gtnet;

import java.util.List;

import grafiosch.gnet.GNetProtocolDescriptor;
import grafioschtrader.gtnet.model.msg.HistoryquoteCoverageQueryMsg;
import grafioschtrader.gtnet.model.msg.HistoryquoteCoverageResponseMsg;
import grafioschtrader.gtnet.model.msg.SecurityBatchLookupMsg;
import grafioschtrader.gtnet.model.msg.SecurityBatchLookupResponseMsg;
import grafioschtrader.gtnet.model.msg.SecurityLookupMsg;

/**
 * The descriptors of the Grafioschtrader payload protocol, codes 60 and above.
 *
 * <p>
 * These codes are machine-to-machine throughout: a background task or a service sends them, the answer comes back in
 * the same HTTP response, and none of them is offered in the message dialog. None therefore stays open across requests,
 * and none carries {@code requiresResponse}.
 * </p>
 *
 * <p>
 * Every one of them is a {@code transientSend()}: the sending service builds the envelope itself and writes no
 * {@code g_net_message} row, so the envelope names no sender-local message and the receiver must not demand one.
 * </p>
 *
 * <p>
 * The list is static so that a test can build the whole protocol without a Spring context; {@code GTStartUp} registers
 * it into the shared registry at start-up.
 * </p>
 *
 * @see grafiosch.gnet.CoreProtocolDescriptors for the codes 0 to 54
 */
public abstract class GTProtocolDescriptors {

  private GTProtocolDescriptors() {
  }

  /**
   * The descriptor of every application message code, in code order.
   *
   * @return the immutable list of application descriptors
   */
  public static List<GNetProtocolDescriptor> all() {
    return List.of(

        // Lastprice exchange (60-64). Reading prices changes nothing on this side, so a redelivery of the query is
        // simply answered again; the push does write and is therefore replayed from its stored outcome.
        GNetProtocolDescriptor.request(GTNetMessageCodeType.GT_NET_LASTPRICE_EXCHANGE_SEL_C).transientSend()
            .reprocessable()
            .responses(GTNetMessageCodeType.GT_NET_LASTPRICE_EXCHANGE_RESPONSE_S,
                GTNetMessageCodeType.GT_NET_LASTPRICE_MAX_LIMIT_EXCEEDED_S)
            .build(),
        GNetProtocolDescriptor.response(GTNetMessageCodeType.GT_NET_LASTPRICE_EXCHANGE_RESPONSE_S).transientSend()
            .systemOnlyAnswer().build(),
        GNetProtocolDescriptor.request(GTNetMessageCodeType.GT_NET_LASTPRICE_PUSH_SEL_C).transientSend()
            .responses(GTNetMessageCodeType.GT_NET_LASTPRICE_PUSH_ACK_S).build(),
        GNetProtocolDescriptor.response(GTNetMessageCodeType.GT_NET_LASTPRICE_PUSH_ACK_S).transientSend()
            .inboundDispatch().systemOnlyAnswer().build(),
        GNetProtocolDescriptor.response(GTNetMessageCodeType.GT_NET_LASTPRICE_MAX_LIMIT_EXCEEDED_S).transientSend()
            .systemOnlyAnswer().build(),

        // Exchange configuration sync (70-71). The answer comes back in the same HTTP call, so a request without one was
        // refused and never gets one. It must not count as open, or it could never be deleted.
        GNetProtocolDescriptor.request(GTNetMessageCodeType.GT_NET_EXCHANGE_SYNC_SEL_RR_C).transientSend()
            .reprocessable().responses(GTNetMessageCodeType.GT_NET_EXCHANGE_SYNC_RESPONSE_S).build(),
        GNetProtocolDescriptor.response(GTNetMessageCodeType.GT_NET_EXCHANGE_SYNC_RESPONSE_S).transientSend()
            .systemOnlyAnswer().build(),

        // Historyquote exchange (80-86).
        GNetProtocolDescriptor.request(GTNetMessageCodeType.GT_NET_HISTORYQUOTE_EXCHANGE_SEL_C).transientSend()
            .reprocessable()
            .responses(GTNetMessageCodeType.GT_NET_HISTORYQUOTE_EXCHANGE_RESPONSE_S,
                GTNetMessageCodeType.GT_NET_HISTORYQUOTE_MAX_LIMIT_EXCEEDED_S)
            .build(),
        GNetProtocolDescriptor.response(GTNetMessageCodeType.GT_NET_HISTORYQUOTE_EXCHANGE_RESPONSE_S).transientSend()
            .systemOnlyAnswer().build(),
        GNetProtocolDescriptor.request(GTNetMessageCodeType.GT_NET_HISTORYQUOTE_PUSH_SEL_C).transientSend()
            .responses(GTNetMessageCodeType.GT_NET_HISTORYQUOTE_PUSH_ACK_S).build(),
        GNetProtocolDescriptor.response(GTNetMessageCodeType.GT_NET_HISTORYQUOTE_PUSH_ACK_S).transientSend()
            .inboundDispatch().systemOnlyAnswer().build(),
        GNetProtocolDescriptor.response(GTNetMessageCodeType.GT_NET_HISTORYQUOTE_MAX_LIMIT_EXCEEDED_S).transientSend()
            .systemOnlyAnswer().build(),
        GNetProtocolDescriptor.request(GTNetMessageCodeType.GT_NET_HISTORYQUOTE_COVERAGE_SEL_C).transientSend()
            .reprocessable().internalModel(HistoryquoteCoverageQueryMsg.class)
            .responses(GTNetMessageCodeType.GT_NET_HISTORYQUOTE_COVERAGE_RESPONSE_S,
                GTNetMessageCodeType.GT_NET_HISTORYQUOTE_MAX_LIMIT_EXCEEDED_S)
            .build(),
        GNetProtocolDescriptor.response(GTNetMessageCodeType.GT_NET_HISTORYQUOTE_COVERAGE_RESPONSE_S).transientSend()
            .internalModel(HistoryquoteCoverageResponseMsg.class).systemOnlyAnswer().build(),

        // Security metadata lookup (90-95).
        GNetProtocolDescriptor.request(GTNetMessageCodeType.GT_NET_SECURITY_LOOKUP_SEL_C).transientSend()
            .reprocessable().formModel(SecurityLookupMsg.class)
            .responses(GTNetMessageCodeType.GT_NET_SECURITY_LOOKUP_RESPONSE_S,
                GTNetMessageCodeType.GT_NET_SECURITY_LOOKUP_NOT_FOUND_S,
                GTNetMessageCodeType.GT_NET_SECURITY_LOOKUP_REJECTED_S)
            .build(),
        GNetProtocolDescriptor.response(GTNetMessageCodeType.GT_NET_SECURITY_LOOKUP_RESPONSE_S).transientSend()
            .systemOnlyAnswer().build(),
        GNetProtocolDescriptor.response(GTNetMessageCodeType.GT_NET_SECURITY_LOOKUP_NOT_FOUND_S).transientSend()
            .systemOnlyAnswer().build(),
        GNetProtocolDescriptor.response(GTNetMessageCodeType.GT_NET_SECURITY_LOOKUP_REJECTED_S).transientSend()
            .systemOnlyAnswer().rejection().build(),
        GNetProtocolDescriptor.request(GTNetMessageCodeType.GT_NET_SECURITY_BATCH_LOOKUP_SEL_C).transientSend()
            .reprocessable().internalModel(SecurityBatchLookupMsg.class)
            .responses(GTNetMessageCodeType.GT_NET_SECURITY_BATCH_LOOKUP_RESPONSE_S).build(),
        GNetProtocolDescriptor.response(GTNetMessageCodeType.GT_NET_SECURITY_BATCH_LOOKUP_RESPONSE_S).transientSend()
            .internalModel(SecurityBatchLookupResponseMsg.class).systemOnlyAnswer().build());
  }
}
