package grafioschtrader.connector.instrument.generic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.sun.net.httpserver.HttpServer;

import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.entities.GenericConnectorFieldMapping;
import grafioschtrader.entities.GenericConnectorHttpHeader;
import grafioschtrader.types.JsonDataStructure;
import grafioschtrader.types.NumberFormatType;
import grafioschtrader.types.ResponseFormatType;

/**
 * Where a generic connector may send a request and its API key. A local server records what really arrives; the names
 * 127.0.0.1 and localhost stand for two different hosts.
 */
class GenericConnectorHttpTest {

  private static final String KEY = "secret-key-of-the-provider";

  private final Map<String, String> redirects = new ConcurrentHashMap<>();
  private final List<String> received = new CopyOnWriteArrayList<>();
  private HttpServer server;

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext("/", exchange -> {
      String path = exchange.getRequestURI().getPath();
      received.add(path + " key=" + exchange.getRequestHeaders().getFirst("X-Api-Key"));
      String location = redirects.get(path);
      if (location != null) {
        exchange.getResponseHeaders().add("Location", location);
        exchange.sendResponseHeaders(302, -1);
      } else {
        byte[] body = "{\"last\": 12.5}".getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
      }
      exchange.close();
    });
    server.start();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
  }

  @ParameterizedTest
  @ValueSource(strings = { "127.0.0.1", "localhost", "[::1]", "[::ffff:127.0.0.1]", "0.0.0.0" })
  @DisplayName("A connector of a running installation does not reach the server's own computer")
  void loopbackRefused(String host) {
    var result = test(new GenericFeedConnector(def("http://" + host + ":" + port() + "/", "quote", false), null));

    assertFalse(result.isSuccess());
    assertTrue(result.getErrorMessage().contains("not a public address"), result.getErrorMessage());
    assertTrue(received.isEmpty());
  }

  @ParameterizedTest
  @ValueSource(strings = { "http://10.0.0.1/", "http://192.168.1.1/", "http://169.254.169.254/latest/meta-data",
      "http://[fd00::1]/" })
  @DisplayName("A redirect into a private network is refused")
  void redirectToPrivateAddressRefused(String target) {
    redirects.put("/quote", target);

    var result = test(local(def(base("127.0.0.1"), "quote", false), null));

    assertFalse(result.isSuccess());
    assertTrue(result.getErrorMessage().contains("not a public address"), result.getErrorMessage());
  }

  @Test
  @DisplayName("A redirect is followed; the API key header stays with the host of the domain URL")
  void keyHeaderStaysWithHost() {
    redirects.put("/quote", base("127.0.0.1") + "same");
    redirects.put("/same", base("localhost") + "other");

    var result = test(local(def(base("127.0.0.1"), "quote", true), KEY));

    assertTrue(result.isSuccess(), result.getErrorMessage());
    assertEquals(List.of("/quote key=" + KEY, "/same key=" + KEY, "/other key=null"), received);
  }

  @Test
  @DisplayName("An endless redirect ends with an error")
  void redirectLoop() {
    redirects.put("/quote", base("127.0.0.1") + "quote");

    assertFalse(test(local(def(base("127.0.0.1"), "quote", false), null)).isSuccess());
    assertEquals(GenericConnectorHttp.MAX_REDIRECTS + 1, received.size());
  }

  @Test
  @DisplayName("An endpoint that leads the API key to another host than the domain URL is refused")
  void keyOnlyForDomainHost() {
    String hostAndPath = base("127.0.0.1").substring("http://".length()) + "quote?key={apiKey}";
    // The domain URL names no host, so the template chooses it
    var bareScheme = test(local(def("http://", hostAndPath, true), KEY));
    // Without the slash at the end, the domain becomes the user info of another host
    var userInfo = test(local(def("http://api.example.org", "@" + hostAndPath, true), KEY));

    assertFalse(bareScheme.isSuccess());
    assertFalse(userInfo.isSuccess());
    assertFalse(bareScheme.getErrorMessage().contains(KEY));
    assertTrue(received.isEmpty());

    // Without a key, the host may stand in the template
    assertTrue(test(local(def("http://", hostAndPath.replace("{apiKey}", "none"), false), null)).isSuccess());
  }

  private int port() {
    return server.getAddress().getPort();
  }

  private String base(String host) {
    return "http://" + host + ":" + port() + "/";
  }

  private static GenericFeedConnector local(GenericConnectorDef def, String apiKey) {
    return new GenericFeedConnector(def, apiKey, GenericConnectorHttp.withLoopback());
  }

  private static GenericConnectorTestResult test(GenericFeedConnector connector) {
    return connector.testEndpoint("FS_INTRA", "SECURITY", "ABC", null, null, null, null);
  }

  private static GenericConnectorDef def(String domainUrl, String urlTemplate, boolean needsApiKey) {
    var last = new GenericConnectorFieldMapping();
    last.setTargetField("last");
    last.setSourceExpression("last");
    last.setRequired(true);
    var endpoint = new GenericConnectorEndpoint();
    endpoint.setFeedSupport("FS_INTRA");
    endpoint.setInstrumentType("SECURITY");
    endpoint.setUrlTemplate(urlTemplate);
    endpoint.setResponseFormat(ResponseFormatType.JSON);
    endpoint.setNumberFormat(NumberFormatType.PLAIN);
    endpoint.setJsonDataStructure(JsonDataStructure.SINGLE_OBJECT);
    endpoint.setFieldMappings(new ArrayList<>(List.of(last)));
    var def = new GenericConnectorDef();
    def.setShortId("fixture");
    def.setReadableName("Fixture");
    def.setDomainUrl(domainUrl);
    def.setNeedsApiKey(needsApiKey);
    def.setEndpoints(new ArrayList<>(List.of(endpoint)));
    if (needsApiKey) {
      var header = new GenericConnectorHttpHeader();
      header.setHeaderName("X-Api-Key");
      header.setHeaderValue("{apiKey}");
      def.setHttpHeaders(new ArrayList<>(List.of(header)));
    }
    return def;
  }
}
