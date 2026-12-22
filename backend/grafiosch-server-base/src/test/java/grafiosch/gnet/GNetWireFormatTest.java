package grafiosch.gnet;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafiosch.config.JacksonConfig;
import grafiosch.entities.GNet;
import grafiosch.entities.GNetEntity;
import grafiosch.entities.GNetMessage.GNetMessageParam;
import grafiosch.gnet.m2m.model.GNetEntityPublicDTO;
import grafiosch.gnet.m2m.model.GNetPublicDTO;
import grafiosch.gnet.m2m.model.MessageEnvelope;
import grafiosch.gnet.model.msg.ApplicationInfo;
import grafiosch.gnet.model.msg.DataRequestMsg;
import grafiosch.gnet.model.msg.DiscontinuedMsg;
import grafiosch.gnet.model.msg.FirstHandshakeMsg;
import grafiosch.gnet.model.msg.MaintenanceMsg;
import grafiosch.gnet.model.msg.RevokeMsg;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

/**
 * Guards the GTNet machine-to-machine JSON wire format in both directions against accidental field or type drift.
 *
 * <p>
 * Fixtures under {@code /gnet/*.json} capture the wire representation of the envelope, the shared server list and every
 * library payload model. Peers of earlier versions exchange these exact property names and JSON types over
 * {@code /m2m/gtnet}.
 * </p>
 */
class GNetWireFormatTest {

  enum WireExchangeKind implements IExchangeKindType {
    STREAM_A((byte) 0), LOOKUP_B((byte) 1);

    private final Byte value;

    WireExchangeKind(Byte value) {
      this.value = value;
    }

    @Override
    public Byte getValue() {
      return value;
    }
  }

  private final ObjectMapper objectMapper = JsonMapper.builder().addModule(new JacksonConfig().localDateTimeModule())
      .disable(SerializationFeature.FAIL_ON_EMPTY_BEANS).build();

  private final ObjectMapper abstractKindMapper = JsonMapper.builder()
      .addModule(new JacksonConfig().localDateTimeModule())
      .addModule(new SimpleModule().addAbstractTypeMapping(IExchangeKindType.class, WireExchangeKind.class))
      .disable(SerializationFeature.FAIL_ON_EMPTY_BEANS).build();

  @Test
  @DisplayName("MessageEnvelope serializes to and deserializes from the recorded M2M wire JSON")
  void messageEnvelopeRoundTripMatchesWireFixture() throws Exception {
    MessageEnvelope out = sampleEnvelope();
    JsonNode recorded = readFixture("message-envelope.json");

    JsonNode serialized = objectMapper.readTree(objectMapper.writeValueAsString(out));
    assertStructurallyEqual("$", serialized, recorded);

    MessageEnvelope in = objectMapper.treeToValue(recorded, MessageEnvelope.class);
    assertThat(in.sourceDomain).isEqualTo("https://peer-a.example.org:8080");
    assertThat(in.idSourceGNetMessage).isEqualTo(101);
    assertThat(in.idOriginalMessage).isEqualTo(77);
    assertThat(in.timestamp).isEqualTo(LocalDateTime.of(2026, 6, 15, 14, 30, 45));
    assertThat(in.messageCode).isEqualTo(GNetCoreMessageCode.GT_NET_DATA_REQUEST_SEL_RR_C.getValue());
    assertThat(in.gnetMessageParamMap).hasSize(2);
    assertThat(in.gnetMessageParamMap.get("entityKinds").getParamValue()).isEqualTo("STREAM_A,LOOKUP_B");
    assertThat(in.gnetMessageParamMap.get("tokenThis").getParamValue()).isEqualTo("tok-abc-123");
    assertThat(in.serverBusy).isTrue();
    assertThat(in.message).isEqualTo("Requesting stream exchange");
    assertStructurallyEqual("$.payload", in.payload, recorded.get("payload"));
    assertThat(in.replyToSourceId).isEqualTo(88);
    assertThat(in.waitDaysApply).isEqualTo((short) 7);
    assertThat(in.visibility).isEqualTo(MessageVisibility.ADMIN_ONLY.getValue());
    assertThat(in.errorMsgCode).isEqualTo("DAILY_REQUEST_LIMIT_EXCEEDED");

    GNetPublicDTO source = in.sourceGNet;
    assertThat(source).isNotNull();
    assertThat(source.getIdGNet()).isEqualTo(11);
    assertThat(source.getDomainRemoteName()).isEqualTo("https://peer-a.example.org:8080");
    assertThat(source.getTimeZone()).isEqualTo("Europe/Zurich");
    assertThat(source.isSpreadCapability()).isTrue();
    assertThat(source.getDailyRequestLimit()).isEqualTo(500);
    assertThat(source.isServerBusy()).isTrue();
    assertThat(source.getServerOnline()).isEqualTo(GNetServerOnlineStatusTypes.SOS_ONLINE);
    assertThat(source.isAllowServerCreation()).isTrue();
    assertThat(source.getLastModifiedTime()).isEqualTo(LocalDateTime.of(2026, 6, 15, 12, 0, 0));
    assertThat(source.getGnetEntities()).hasSize(2);

    GNetEntityPublicDTO firstEntity = source.getGnetEntities().get(0);
    assertThat(firstEntity.getEntityKind()).isEqualTo((byte) 0);
    assertThat(firstEntity.getAcceptRequest()).isEqualTo(AcceptRequestTypes.AC_PUSH_OPEN);
    assertThat(firstEntity.getServerState()).isEqualTo(GNetServerStateTypes.SS_OPEN);
    assertThat(firstEntity.getMaxLimit()).isEqualTo((short) 300);
    assertThat(firstEntity.isAccepting()).isTrue();
    assertThat(firstEntity.getDatasets()).containsExactly("stream-a:1", "stream-a:2");

    GNetEntityPublicDTO secondEntity = source.getGnetEntities().get(1);
    assertThat(secondEntity.getEntityKind()).isEqualTo((byte) 1);
    assertThat(secondEntity.getAcceptRequest()).isEqualTo(AcceptRequestTypes.AC_CLOSED);
    assertThat(secondEntity.getServerState()).isEqualTo(GNetServerStateTypes.SS_CLOSED);
    assertThat(secondEntity.getMaxLimit()).isEqualTo((short) 150);
    assertThat(secondEntity.isAccepting()).isFalse();
  }

  @Test
  @DisplayName("Server-list payload serializes to and deserializes from the recorded M2M wire JSON")
  void serverListPayloadMatchesWireFixture() throws Exception {
    List<GNetPublicDTO> out = sampleServerList();
    JsonNode recorded = readFixture("server-list.json");

    JsonNode serialized = objectMapper.readTree(objectMapper.writeValueAsString(out));
    assertStructurallyEqual("$", serialized, recorded);

    GNetPublicDTO[] in = objectMapper.treeToValue(recorded, GNetPublicDTO[].class);
    assertThat(in).hasSize(2);

    assertThat(in[0].getIdGNet()).isEqualTo(21);
    assertThat(in[0].getDomainRemoteName()).isEqualTo("https://peer-b.example.org:8080");
    assertThat(in[0].getTimeZone()).isEqualTo("UTC");
    assertThat(in[0].isSpreadCapability()).isTrue();
    assertThat(in[0].getDailyRequestLimit()).isEqualTo(250);
    assertThat(in[0].isServerBusy()).isFalse();
    assertThat(in[0].getServerOnline()).isEqualTo(GNetServerOnlineStatusTypes.SOS_ONLINE);
    assertThat(in[0].isAllowServerCreation()).isFalse();
    assertThat(in[0].getLastModifiedTime()).isEqualTo(LocalDateTime.of(2026, 6, 14, 9, 15, 30));
    assertThat(in[0].getGnetEntities()).hasSize(1);
    assertThat(in[0].getGnetEntities().get(0).getEntityKind()).isEqualTo((byte) 0);
    assertThat(in[0].getGnetEntities().get(0).getAcceptRequest()).isEqualTo(AcceptRequestTypes.AC_OPEN);
    assertThat(in[0].getGnetEntities().get(0).getServerState()).isEqualTo(GNetServerStateTypes.SS_OPEN);
    assertThat(in[0].getGnetEntities().get(0).getMaxLimit()).isEqualTo((short) 200);

    assertThat(in[1].getIdGNet()).isEqualTo(22);
    assertThat(in[1].getDomainRemoteName()).isEqualTo("https://peer-c.example.org:8443");
    assertThat(in[1].getTimeZone()).isEqualTo("America/New_York");
    assertThat(in[1].isSpreadCapability()).isTrue();
    assertThat(in[1].getDailyRequestLimit()).isNull();
    assertThat(in[1].isServerBusy()).isTrue();
    assertThat(in[1].getServerOnline()).isEqualTo(GNetServerOnlineStatusTypes.SOS_OFFLINE);
    assertThat(in[1].isAllowServerCreation()).isTrue();
    assertThat(in[1].getLastModifiedTime()).isEqualTo(LocalDateTime.of(2026, 6, 10, 18, 45, 0));
    assertThat(in[1].getGnetEntities()).isEmpty();
  }

  @Test
  @DisplayName("Every library payload class serializes to and deserializes from its recorded wire JSON")
  void libraryPayloadClassesMatchWireFixtures() throws Exception {
    ApplicationInfo appInfoOut = new ApplicationInfo();
    appInfoOut.name = "grafioschtrader";
    appInfoOut.description = "Portfolio management peer";
    appInfoOut.version = "0.40.3";
    JsonNode appInfoRecorded = readFixture("application-info.json");
    assertStructurallyEqual("$", objectMapper.readTree(objectMapper.writeValueAsString(appInfoOut)), appInfoRecorded);
    ApplicationInfo appInfoIn = objectMapper.treeToValue(appInfoRecorded, ApplicationInfo.class);
    assertThat(appInfoIn.name).isEqualTo("grafioschtrader");
    assertThat(appInfoIn.description).isEqualTo("Portfolio management peer");
    assertThat(appInfoIn.version).isEqualTo("0.40.3");

    DataRequestMsg dataReqOut = new DataRequestMsg();
    dataReqOut.entityKinds = EnumSet.of(WireExchangeKind.STREAM_A, WireExchangeKind.LOOKUP_B);
    JsonNode dataReqRecorded = readFixture("data-request-msg.json");
    assertStructurallyEqual("$", objectMapper.readTree(objectMapper.writeValueAsString(dataReqOut)), dataReqRecorded);
    DataRequestMsg dataReqIn = abstractKindMapper.treeToValue(dataReqRecorded, DataRequestMsg.class);
    assertThat(dataReqIn.entityKinds).isEqualTo(Set.of(WireExchangeKind.STREAM_A, WireExchangeKind.LOOKUP_B));

    DiscontinuedMsg discontinuedOut = new DiscontinuedMsg();
    discontinuedOut.closeStartDate = LocalDate.of(2026, 12, 31);
    JsonNode discontinuedRecorded = readFixture("discontinued-msg.json");
    assertStructurallyEqual("$", objectMapper.readTree(objectMapper.writeValueAsString(discontinuedOut)),
        discontinuedRecorded);
    DiscontinuedMsg discontinuedIn = objectMapper.treeToValue(discontinuedRecorded, DiscontinuedMsg.class);
    assertThat(discontinuedIn.closeStartDate).isEqualTo(LocalDate.of(2026, 12, 31));

    FirstHandshakeMsg handshakeOut = new FirstHandshakeMsg("f47ac10b-58cc-4372-a567-0e02b2c3d479");
    JsonNode handshakeRecorded = readFixture("first-handshake-msg.json");
    assertStructurallyEqual("$", objectMapper.readTree(objectMapper.writeValueAsString(handshakeOut)),
        handshakeRecorded);
    FirstHandshakeMsg handshakeIn = objectMapper.treeToValue(handshakeRecorded, FirstHandshakeMsg.class);
    assertThat(handshakeIn.tokenThis).isEqualTo("f47ac10b-58cc-4372-a567-0e02b2c3d479");

    MaintenanceMsg maintenanceOut = new MaintenanceMsg();
    maintenanceOut.fromDateTime = LocalDateTime.of(2026, 7, 1, 2, 0);
    maintenanceOut.toDateTime = LocalDateTime.of(2026, 7, 1, 4, 30);
    JsonNode maintenanceRecorded = readFixture("maintenance-msg.json");
    assertStructurallyEqual("$", objectMapper.readTree(objectMapper.writeValueAsString(maintenanceOut)),
        maintenanceRecorded);
    MaintenanceMsg maintenanceIn = objectMapper.treeToValue(maintenanceRecorded, MaintenanceMsg.class);
    assertThat(maintenanceIn.fromDateTime).isEqualTo(LocalDateTime.of(2026, 7, 1, 2, 0));
    assertThat(maintenanceIn.toDateTime).isEqualTo(LocalDateTime.of(2026, 7, 1, 4, 30));

    RevokeMsg revokeOut = new RevokeMsg();
    revokeOut.entityKinds = EnumSet.of(WireExchangeKind.STREAM_A);
    JsonNode revokeRecorded = readFixture("revoke-msg.json");
    assertStructurallyEqual("$", objectMapper.readTree(objectMapper.writeValueAsString(revokeOut)), revokeRecorded);
    RevokeMsg revokeIn = abstractKindMapper.treeToValue(revokeRecorded, RevokeMsg.class);
    assertThat(revokeIn.entityKinds).isEqualTo(Set.of(WireExchangeKind.STREAM_A));
  }

  private MessageEnvelope sampleEnvelope() {
    GNet sender = new GNet();
    sender.setIdGNet(11);
    sender.setDomainRemoteName("https://peer-a.example.org:8080");
    sender.setTimeZone("Europe/Zurich");
    sender.setSpreadCapability(true);
    sender.setDailyRequestLimit(500);
    sender.setServerBusy(true);
    sender.setServerOnline(GNetServerOnlineStatusTypes.SOS_ONLINE);
    sender.setAllowServerCreation(true);
    sender.setLastModifiedTime(LocalDateTime.of(2026, 6, 15, 12, 0, 0));

    GNetEntity e0 = new GNetEntity();
    e0.setEntityKindValue((byte) 0);
    e0.setAcceptRequest(AcceptRequestTypes.AC_PUSH_OPEN);
    e0.setServerState(GNetServerStateTypes.SS_OPEN);
    e0.setMaxLimit((short) 300);
    e0.setDatasets("stream-a:1,stream-a:2");

    GNetEntity e1 = new GNetEntity();
    e1.setEntityKindValue((byte) 1);
    e1.setAcceptRequest(AcceptRequestTypes.AC_CLOSED);
    e1.setServerState(GNetServerStateTypes.SS_CLOSED);
    e1.setMaxLimit((short) 150);
    sender.setGnetEntities(List.of(e0, e1));

    Map<String, GNetMessageParam> params = new LinkedHashMap<>();
    params.put("entityKinds", new GNetMessageParam("STREAM_A,LOOKUP_B"));
    params.put("tokenThis", new GNetMessageParam("tok-abc-123"));

    DataRequestMsg payloadModel = new DataRequestMsg();
    payloadModel.entityKinds = EnumSet.of(WireExchangeKind.STREAM_A, WireExchangeKind.LOOKUP_B);

    MessageEnvelope env = new MessageEnvelope();
    env.sourceDomain = sender.getDomainRemoteName();
    env.idSourceGNetMessage = 101;
    env.idOriginalMessage = 77;
    env.timestamp = LocalDateTime.of(2026, 6, 15, 14, 30, 45);
    env.messageCode = GNetCoreMessageCode.GT_NET_DATA_REQUEST_SEL_RR_C.getValue();
    env.gnetMessageParamMap = params;
    env.serverBusy = true;
    env.message = "Requesting stream exchange";
    env.payload = objectMapper.valueToTree(payloadModel);
    env.sourceGNet = new GNetPublicDTO(sender);
    env.replyToSourceId = 88;
    env.waitDaysApply = 7;
    env.visibility = MessageVisibility.ADMIN_ONLY.getValue();
    env.errorMsgCode = "DAILY_REQUEST_LIMIT_EXCEEDED";
    return env;
  }

  private List<GNetPublicDTO> sampleServerList() {
    GNet peerB = new GNet();
    peerB.setIdGNet(21);
    peerB.setDomainRemoteName("https://peer-b.example.org:8080");
    peerB.setTimeZone("UTC");
    peerB.setSpreadCapability(true);
    peerB.setDailyRequestLimit(250);
    peerB.setServerBusy(false);
    peerB.setServerOnline(GNetServerOnlineStatusTypes.SOS_ONLINE);
    peerB.setAllowServerCreation(false);
    peerB.setLastModifiedTime(LocalDateTime.of(2026, 6, 14, 9, 15, 30));

    GNetEntity bEntity = new GNetEntity();
    bEntity.setEntityKindValue((byte) 0);
    bEntity.setAcceptRequest(AcceptRequestTypes.AC_OPEN);
    bEntity.setServerState(GNetServerStateTypes.SS_OPEN);
    bEntity.setMaxLimit((short) 200);
    peerB.setGnetEntities(List.of(bEntity));

    GNet peerC = new GNet();
    peerC.setIdGNet(22);
    peerC.setDomainRemoteName("https://peer-c.example.org:8443");
    peerC.setTimeZone("America/New_York");
    peerC.setSpreadCapability(true);
    peerC.setDailyRequestLimit(null);
    peerC.setServerBusy(true);
    peerC.setServerOnline(GNetServerOnlineStatusTypes.SOS_OFFLINE);
    peerC.setAllowServerCreation(true);
    peerC.setLastModifiedTime(LocalDateTime.of(2026, 6, 10, 18, 45, 0));

    return List.of(new GNetPublicDTO(peerB), new GNetPublicDTO(peerC));
  }

  private JsonNode readFixture(String fileName) throws IOException {
    try (InputStream in = getClass().getResourceAsStream("/gnet/" + fileName)) {
      assertThat(in).as("wire fixture /gnet/" + fileName).isNotNull();
      return objectMapper.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    }
  }

  private static void assertStructurallyEqual(String path, JsonNode actual, JsonNode expected) {
    assertThat(actual).as(path).isNotNull();
    assertThat(actual.getNodeType()).as(path + " nodeType").isEqualTo(expected.getNodeType());
    switch (expected.getNodeType()) {
    case OBJECT -> {
      var actualFields = actual.propertyNames();
      var expectedFields = expected.propertyNames();
      assertThat(actualFields).as(path + " properties").containsExactlyInAnyOrderElementsOf(expectedFields);
      for (String field : expectedFields) {
        assertStructurallyEqual(path + "." + field, actual.get(field), expected.get(field));
      }
    }
    case ARRAY -> {
      assertThat(actual.size()).as(path + " length").isEqualTo(expected.size());
      for (int i = 0; i < expected.size(); i++) {
        assertStructurallyEqual(path + "[" + i + "]", actual.get(i), expected.get(i));
      }
    }
    case NUMBER -> {
      assertThat(actual.isIntegralNumber()).as(path + " integral").isEqualTo(expected.isIntegralNumber());
      assertThat(actual.decimalValue()).as(path).isEqualByComparingTo(expected.decimalValue());
    }
    default -> assertThat(actual).as(path).isEqualTo(expected);
    }
  }
}
