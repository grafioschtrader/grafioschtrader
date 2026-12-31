package grafioschtrader.gtnet.peer;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.StreamSupport;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.dataset.GNetDatasetQueryMsg;
import grafiosch.test.gnet.GNetPeerTestSupport;
import grafiosch.test.gnet.SyntheticPeer;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1.Listing;
import grafioschtrader.gtnet.model.SecurityDividendDatasetV1.Query;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The dataset security-dividend over the running peer B, whose fixture instruments have dividends of a connector. The
 * content of an answer and its use are covered in detail by {@code SecurityDividendPeerIntegrationTest}.
 */
class GTNetAppSecurityDividendDatasetTest {

  private static final String SYNTHETIC_DOMAIN = "http://dividend-probe.example:8097";
  private static final ObjectMapper MAPPER = JsonMapper.builder().build();
  /** A dividend of the first fixture instrument in the Flyway test data. */
  private static final String EX_DATE = "2023-03-09";
  private static final double AMOUNT = 0.54;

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
    GTNetAppPeerFixture.setOwnAcceptRequest(GNetPeerTestSupport.PEER_B, jwtB, "DIVIDEND_DATA", "AC_OPEN");
    if (synthetic != null) {
      synthetic.disconnect(jwtB);
    }
  }

  @Test
  @DisplayName("No dividend leaves a closed peer or one without an agreement for dividends")
  void needsAnAgreementOfItsOwn() throws Exception {
    // The bootstrap opens every kind of both peers
    GTNetAppPeerFixture.setOwnAcceptRequest(GNetPeerTestSupport.PEER_B, jwtB, "DIVIDEND_DATA", "AC_CLOSED");
    assertThat(ask(1).toString()).contains("NOT_ACCEPTING").doesNotContain("exDate");
    GTNetAppPeerFixture.setOwnAcceptRequest(GNetPeerTestSupport.PEER_B, jwtB, "DIVIDEND_DATA", "AC_OPEN");
    synthetic.grantDataExchange(jwtB, "LAST_PRICE");
    assertThat(ask(1).toString()).as("an agreement for prices is not enough").contains("NO_GRANT")
        .doesNotContain("exDate");

    synthetic.grantDataExchange(jwtB, "DIVIDEND_DATA");
    assertThat(ask(99).toString()).contains("UNSUPPORTED_DATASET_VERSION");
    JsonNode reply = ask(1);
    assertThat(reply.path("messageCode").asInt()).as(reply.toString())
        .isEqualTo(GNetCoreMessageCode.GT_NET_DATASET_RESPONSE_S.getValue());
    JsonNode payments = reply.path("payload").path("body").path("series").path(0).path("payments");
    assertThat(StreamSupport.stream(payments.spliterator(), false)
        .filter(payment -> EX_DATE.equals(payment.path("exDate").asString()))).as(reply.toString()).singleElement()
            .satisfies(payment -> {
              assertThat(payment.path("amount").asDouble()).isEqualTo(AMOUNT);
              assertThat(payment.path("currency").asString()).isEqualTo("CHF");
            });
  }

  private static JsonNode ask(int version) throws Exception {
    return synthetic
        .sendDatasetQuery(new GNetDatasetQueryMsg("security-dividend", version, MAPPER.valueToTree(new Query(List
            .of(new Listing(fixture.securities().getFirst().isin(), fixture.securities().getFirst().currency()))))));
  }
}
