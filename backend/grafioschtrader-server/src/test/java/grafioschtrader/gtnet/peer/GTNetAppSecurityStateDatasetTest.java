package grafioschtrader.gtnet.peer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.dataset.GNetDatasetQueryMsg;
import grafiosch.test.gnet.GNetPeerTestSupport;
import grafiosch.test.gnet.SyntheticPeer;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.Listing;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.Query;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The dataset security-state over the running peer B, which carries the fixture instruments; the content of an answer
 * is covered in detail by {@code SecurityStatePeerIntegrationTest}.
 */
class GTNetAppSecurityStateDatasetTest {

  private static final String SYNTHETIC_DOMAIN = "http://state-probe.example:8098";
  private static final ObjectMapper MAPPER = JsonMapper.builder().build();

  private static GTNetAppPeerFixture fixture;
  private static SyntheticPeer synthetic;
  private static String jwtB;

  @BeforeAll
  static void connect() throws Exception {
    fixture = GTNetAppPeerFixture.load();
    jwtB = GTNetAppPeerFixture.loginAdmin(GNetPeerTestSupport.PEER_B);
    synthetic = SyntheticPeer.connect(GNetPeerTestSupport.PEER_B, SYNTHETIC_DOMAIN);
  }

  @AfterAll
  static void restorePeerB() throws Exception {
    GTNetAppPeerFixture.setOwnAcceptRequest(GNetPeerTestSupport.PEER_B, jwtB, "SECURITY_METADATA", "AC_OPEN");
    if (synthetic != null) {
      synthetic.disconnect(jwtB);
    }
  }

  @Test
  @DisplayName("A peer without an agreement gets an answer, another version and a closed kind are refused")
  void answersWithoutAnAgreement() throws Exception {
    JsonNode reply = ask(1);
    assertThat(reply.path("messageCode").asInt()).as(reply.toString())
        .isEqualTo(GNetCoreMessageCode.GT_NET_DATASET_RESPONSE_S.getValue());
    assertThat(reply.path("payload").toString())
        .contains("\"isin\":\"" + fixture.securities().getFirst().isin() + "\"", "\"mic\":").doesNotContain("\"note\"");

    assertThat(ask(99).toString()).contains("UNSUPPORTED_DATASET_VERSION");
    GTNetAppPeerFixture.setOwnAcceptRequest(GNetPeerTestSupport.PEER_B, jwtB, "SECURITY_METADATA", "AC_CLOSED");
    assertThat(ask(1).toString()).contains("NOT_ACCEPTING");
    GTNetAppPeerFixture.setOwnAcceptRequest(GNetPeerTestSupport.PEER_B, jwtB, "SECURITY_METADATA", "AC_OPEN");
  }

  private static JsonNode ask(int version) throws Exception {
    return synthetic.sendDatasetQuery(new GNetDatasetQueryMsg("security-state", version, MAPPER.valueToTree(new Query(
        List.of(new Listing(fixture.securities().getFirst().isin(), fixture.securities().getFirst().currency()))))));
  }
}
