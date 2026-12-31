package grafioschtrader.gtnet.peer;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.gnet.GNetCoreMessageCode;
import grafiosch.gnet.dataset.GNetDatasetQueryMsg;
import grafiosch.test.gnet.GNetPeerTestSupport;
import grafiosch.test.gnet.SyntheticPeer;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Query;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The dataset generic-connector over the running peer B, where the test offers a connector. The content of an answer
 * and its use are covered in detail by {@code GenericConnectorPeerIntegrationTest}.
 */
class GTNetAppGenericConnectorDatasetTest {

  private static final String SYNTHETIC_DOMAIN = "http://connector-probe.example:8096";
  private static final String KIND = "CONNECTOR_DEFINITION";
  private static final String SHORT_ID = "peerprobe";
  private static final String PATH = "/api/genericconnector";
  private static final ObjectMapper MAPPER = JsonMapper.builder().build();
  private static final String CONNECTOR = """
      {"shortId": "peerprobe", "readableName": "Private name", "domainUrl": "https://api.example.com/",
       "descriptionNLS": {"map": {"de": "Kurse", "en": "Prices"}}, "needsApiKey": false, "rateLimitType": "NONE",
       "intradayDelaySeconds": 900, "supportsSecurity": true, "supportsCurrency": false, "needHistoryGapFiller": false,
       "gbxDividerEnabled": false, "gtNetSendAllowed": true, "supportedCategories": "EQUITIES", "httpHeaders": [],
       "endpoints": [{"feedSupport": "FS_HISTORY", "instrumentType": "SECURITY", "urlTemplate": "h/{ticker}",
       "httpMethod": "GET", "responseFormat": "JSON", "numberFormat": "PLAIN", "dateFormatType": "ISO_DATE",
       "jsonDataStructure": "ARRAY_OF_OBJECTS", "tickerBuildStrategy": "URL_EXTEND", "tickerUppercase": true,
       "endpointOptions": [], "fieldMappings": [
        {"targetField": "date", "sourceExpression": "d", "required": true},
        {"targetField": "close", "sourceExpression": "c", "required": true}]}]}""";

  private static SyntheticPeer synthetic;
  private static String jwtB;

  @BeforeAll
  static void connect() throws Exception {
    jwtB = GTNetAppPeerFixture.loginAdmin(GNetPeerTestSupport.PEER_B);
    removeConnector();
    int id = post(PATH, CONNECTOR).path("idGenericConnector").asInt();
    post(PATH + "/activate/" + id, "null");
    post("/api/gtnet-peer-test/genericconnector/" + id + "/used/FS_HISTORY/SECURITY", "null");
    JsonNode preview = require(
        GNetPeerTestSupport.getApi(GNetPeerTestSupport.PEER_B, PATH + "/" + id + "/gtnetoffer", jwtB));
    assertThat(preview.path("reason").isNull()).as(preview.toString()).isTrue();
    post(PATH + "/" + id + "/gtnetoffer",
        "{\"offered\": true, \"fingerprint\": \"" + preview.path("fingerprint").asString() + "\"}");
    synthetic = SyntheticPeer.connect(GNetPeerTestSupport.PEER_B, SYNTHETIC_DOMAIN);
  }

  @AfterAll
  static void restorePeerB() throws Exception {
    GTNetAppPeerFixture.setOwnAcceptRequest(GNetPeerTestSupport.PEER_B, jwtB, KIND, "AC_OPEN");
    removeConnector();
    if (synthetic != null) {
      synthetic.disconnect(jwtB);
    }
  }

  @Test
  @DisplayName("No definition leaves a closed peer or one without an agreement for generic connectors")
  void needsAnAgreementOfItsOwn() throws Exception {
    // The bootstrap opens every kind of both peers
    GTNetAppPeerFixture.setOwnAcceptRequest(GNetPeerTestSupport.PEER_B, jwtB, KIND, "AC_CLOSED");
    assertThat(ask(1).toString()).contains("NOT_ACCEPTING").doesNotContain("urlTemplate");
    GTNetAppPeerFixture.setOwnAcceptRequest(GNetPeerTestSupport.PEER_B, jwtB, KIND, "AC_OPEN");
    synthetic.grantDataExchange(jwtB, "LAST_PRICE");
    assertThat(ask(1).toString()).as("an agreement for prices is not enough").contains("NO_GRANT")
        .doesNotContain("urlTemplate");

    synthetic.grantDataExchange(jwtB, KIND);
    assertThat(ask(99).toString()).contains("UNSUPPORTED_DATASET_VERSION");
    JsonNode reply = ask(1);
    assertThat(reply.path("messageCode").asInt()).as(reply.toString())
        .isEqualTo(GNetCoreMessageCode.GT_NET_DATASET_RESPONSE_S.getValue());
    JsonNode offers = reply.path("payload").path("body").path("offers");
    assertThat(offers.size()).as(reply.toString()).isEqualTo(1);
    assertThat(offers.path(0).path("connector").path("shortId").asString()).isEqualTo(SHORT_ID);
    assertThat(reply.toString()).contains("h/{ticker}").doesNotContain("Private name");
  }

  private static JsonNode ask(int version) throws Exception {
    return synthetic.sendDatasetQuery(
        new GNetDatasetQueryMsg("generic-connector", version, MAPPER.valueToTree(new Query(SHORT_ID, null))));
  }

  private static JsonNode post(String path, String json) throws Exception {
    return require(GNetPeerTestSupport.postApi(GNetPeerTestSupport.PEER_B, path, jwtB, json));
  }

  private static JsonNode require(HttpResponse<String> response) {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return MAPPER.readTree(response.body());
  }

  /** Removes the connector of this test, also one an interrupted run left. */
  private static void removeConnector() throws Exception {
    for (JsonNode connector : require(GNetPeerTestSupport.getApi(GNetPeerTestSupport.PEER_B, PATH, jwtB))) {
      if (SHORT_ID.equals(connector.path("shortId").asString())) {
        GNetPeerTestSupport.deleteApi(GNetPeerTestSupport.PEER_B,
            PATH + "/" + connector.path("idGenericConnector").asInt(), jwtB);
      }
    }
  }
}
