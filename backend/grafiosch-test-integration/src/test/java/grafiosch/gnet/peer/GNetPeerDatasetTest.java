package grafiosch.gnet.peer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.integration.gnet.IntegrationExchangeKindType;
import grafiosch.test.gnet.GNetPeerTestSupport;
import grafiosch.test.gnet.SyntheticPeer;
import tools.jackson.databind.JsonNode;

/**
 * The dataset exchange between two running instances: what one of them announces reaches the other, and a query is
 * answered over the production path. The rules of the exchange themselves are covered by
 * {@code GNetDatasetExchangeTest}.
 */
class GNetPeerDatasetTest {

  private static final String SYNTHETIC_DOMAIN = "http://dataset-probe.example:8099";

  private static String jwtA;
  private static String jwtB;
  private static int remoteB;
  private static SyntheticPeer synthetic;

  @BeforeAll
  static void connect() throws Exception {
    jwtA = GNetPeerTestSupport.loginAdmin(GNetPeerTestSupport.PEER_A);
    jwtB = GNetPeerTestSupport.loginAdmin(GNetPeerTestSupport.PEER_B);
    String urlOfB = System.getenv("GTNET_PEER_B_OWN_URL");
    assertThat(urlOfB).as("GTNET_PEER_B_OWN_URL").isNotBlank();
    remoteB = GNetPeerTestSupport.remoteId(GNetPeerTestSupport.readGNet(GNetPeerTestSupport.PEER_A, jwtA), urlOfB);
    synthetic = SyntheticPeer.connect(GNetPeerTestSupport.PEER_B, SYNTHETIC_DOMAIN);
  }

  @AfterAll
  static void disconnect() throws Exception {
    if (synthetic != null) {
      synthetic.disconnect(jwtB);
    }
  }

  @Test
  @DisplayName("A ping copies the announced datasets of the other instance")
  void announcedDatasetsReachThePeer() throws Exception {
    var ping = GNetPeerTestSupport.postApi(GNetPeerTestSupport.PEER_A, "/api/gtnet/" + remoteB + "/checkstatus", jwtA,
        "null");
    assertThat(ping.statusCode()).as(ping.body()).isBetween(200, 299);
    int lookupKind = IntegrationExchangeKindType.INTEGRATION_LOOKUP.getValue();
    String stored = GNetPeerTestSupport.readGNet(GNetPeerTestSupport.PEER_A, jwtA).path("gnetList").valueStream()
        .filter(entry -> entry.path("idGNet").asInt() == remoteB)
        .flatMap(entry -> entry.path("gnetEntities").valueStream())
        .filter(entity -> entity.path("entityKind").asInt(-1) == lookupKind)
        .map(entity -> entity.path("datasets").asString()).findFirst().orElseThrow();
    assertThat(stored).isEqualTo("integration-open-echo:1");
  }

  @Test
  @DisplayName("A dataset without an agreement is answered, one that needs an agreement is refused")
  void answersOnlyWhatNeedsNoAgreement() throws Exception {
    assertThat(ask("integration-open-echo").path("messageCode").asInt())
        .isEqualTo(GNetCoreMessageCode.GT_NET_DATASET_RESPONSE_S.getValue());
    assertThat(ask("integration-echo").path("messageCode").asInt())
        .isNotEqualTo(GNetCoreMessageCode.GT_NET_DATASET_RESPONSE_S.getValue());
  }

  private static JsonNode ask(String dataset) throws Exception {
    return synthetic.sendDatasetQuery(
        Map.of("dataset", dataset, "version", 1, "body", Map.of("keys", List.of("a", "b"), "textLength", 3)));
  }
}
