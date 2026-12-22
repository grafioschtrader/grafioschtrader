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
import grafioschtrader.gtnet.model.EquitySectorDatasetV1.Equity;
import grafioschtrader.gtnet.model.EquitySectorDatasetV1.Query;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1;
import grafioschtrader.gtnet.model.FundInventoryDatasetV1;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The switches of the sector datasets at the running peer B. The content of an answer is covered by
 * {@code PeerClassificationIntegrationTest} and {@code PeerCompositionIntegrationTest}.
 */
class GTNetAppEquitySectorDatasetTest {

  private static final String SYNTHETIC_DOMAIN = "http://sector-probe.example:8099";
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
    GTNetAppPeerFixture.setOwnAcceptRequest(GNetPeerTestSupport.PEER_B, jwtB, "SECTOR_DATA", "AC_OPEN");
    if (synthetic != null) {
      synthetic.disconnect(jwtB);
    }
  }

  @Test
  @DisplayName("Closed sector data is refused, open data needs an agreement of its own and is answered once it is accepted")
  void needsAnAgreementOfItsOwn() throws Exception {
    // The bootstrap opens every kind of both peers
    GTNetAppPeerFixture.setOwnAcceptRequest(GNetPeerTestSupport.PEER_B, jwtB, "SECTOR_DATA", "AC_CLOSED");
    assertThat(ask().toString()).as("closed until an administrator opens it").contains("NOT_ACCEPTING");
    GTNetAppPeerFixture.setOwnAcceptRequest(GNetPeerTestSupport.PEER_B, jwtB, "SECTOR_DATA", "AC_OPEN");
    synthetic.grantDataExchange(jwtB, "LAST_PRICE");
    assertThat(ask().toString()).as("an agreement for prices is not enough").contains("NO_GRANT");

    synthetic.grantDataExchange(jwtB, "SECTOR_DATA");
    JsonNode reply = ask();
    assertThat(reply.path("messageCode").asInt()).as(reply.toString())
        .isEqualTo(GNetCoreMessageCode.GT_NET_DATASET_RESPONSE_S.getValue());
    assertThat(reply.path("payload").toString()).contains("\"results\":");

    // The same agreement covers the funds, and the fixture instruments have no published composition
    String isin = fixture.securities().getFirst().isin();
    reply = ask("fund-inventory", new FundInventoryDatasetV1.Query(List.of(isin)));
    assertThat(reply.path("payload").toString()).as(reply.toString()).contains("\"offers\":[]");
    reply = ask("fund-composition", new FundCompositionDatasetV1.Query(isin));
    assertThat(reply.path("messageCode").asInt()).as(reply.toString())
        .isEqualTo(GNetCoreMessageCode.GT_NET_DATASET_RESPONSE_S.getValue());
    assertThat(reply.path("payload").toString()).doesNotContain("\"composition\"");
  }

  private static JsonNode ask() throws Exception {
    return ask("equity-sector", new Query(List.of(new Equity(fixture.securities().getFirst().isin(), null, null))));
  }

  private static JsonNode ask(String dataset, Object query) throws Exception {
    return synthetic.sendDatasetQuery(new GNetDatasetQueryMsg(dataset, 1, MAPPER.valueToTree(query)));
  }
}
