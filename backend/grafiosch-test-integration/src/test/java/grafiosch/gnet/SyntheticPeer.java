package grafiosch.gnet;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import com.sun.net.httpserver.HttpServer;

import grafiosch.entities.GNet;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.rest.RequestMappings;
import tools.jackson.databind.ObjectMapper;

/**
 * Another GTNet instance played by the test: a real HTTP server on the loopback address that answers each envelope as
 * the test wants. The transport, its limits and its time-outs are thus those of the production client.
 */
class SyntheticPeer implements AutoCloseable {

  /** What the peer publishes about itself with every answer. */
  final GNet published = new GNet();

  /** Every envelope that arrived. */
  final List<MessageEnvelope> received = new ArrayList<>();

  /** Builds the answer of the peer; {@link #answer} is the usual way to do so. */
  Function<MessageEnvelope, MessageEnvelope> behaviour;

  private final HttpServer server;

  SyntheticPeer(ObjectMapper objectMapper) throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(RequestMappings.GTNET_M2M_MAP, exchange -> {
      try (exchange) {
        MessageEnvelope request = objectMapper.readValue(exchange.getRequestBody().readAllBytes(),
            MessageEnvelope.class);
        received.add(request);
        byte[] body = objectMapper.writeValueAsBytes(behaviour.apply(request));
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
      }
    });
    server.start();
    published.setDomainRemoteName(domain());
    published.setTimeZone("UTC");
    published.setDailyRequestLimit(1000);
    published.setServerOnline(GNetServerOnlineStatusTypes.SOS_ONLINE);
  }

  String domain() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  /** Publishes an open exchange kind with the given datasets. */
  void offer(IExchangeKindType kind, String datasets) {
    var entity = published.getOrCreateEntityByKind(kind.getValue());
    entity.setAcceptRequest(AcceptRequestTypes.AC_OPEN);
    entity.setServerState(GNetServerStateTypes.SS_OPEN);
    entity.setDatasets(datasets);
  }

  /** An answer of this peer, with its published state. */
  MessageEnvelope answer(GNetMessageCode code, String errorMsgCode, Object payload, ObjectMapper objectMapper) {
    MessageEnvelope envelope = MessageEnvelope.forExchange(published, code.getValue(),
        payload == null ? null : objectMapper.valueToTree(payload));
    envelope.errorMsgCode = errorMsgCode;
    return envelope;
  }

  @Override
  public void close() {
    server.stop(0);
  }
}
