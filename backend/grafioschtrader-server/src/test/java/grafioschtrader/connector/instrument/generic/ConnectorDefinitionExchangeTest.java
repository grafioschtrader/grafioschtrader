package grafioschtrader.connector.instrument.generic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.connector.instrument.generic.ConnectorDefinitionExchange.ConspicuousPlace;
import grafioschtrader.connector.instrument.generic.ConnectorDefinitionExchange.Content;
import grafioschtrader.connector.instrument.generic.ConnectorDefinitionExchange.Difference;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Connector;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Which definitions have a content, when two of them are equal, and what in them could be a secret. */
class ConnectorDefinitionExchangeTest {

  private static final JsonMapper JSON = JsonMapper.builder().disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
      .build();
  private static final ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();

  private static final String CONNECTOR = """
      {"shortId": "peer", "domainUrl": "https://api.example.com/", "rateLimitType": "NONE",
       "supportedCategories": ["EQUITIES"],
       "httpHeaders": [{"name": "Accept", "value": "application/json"}, {"name": "User-Agent", "value": "gt"}],
       "endpoints": [{"feedSupport": "FS_HISTORY", "instrumentType": "SECURITY", "urlTemplate": "h/{ticker}",
       "responseFormat": "JSON", "jsonDataStructure": "ARRAY_OF_OBJECTS",
       "fieldMappings": [{"targetField": "date", "source": "d"}, {"targetField": "close", "source": "c"}]}]}""";
  private static final String INTRADAY = """
      {"feedSupport": "FS_INTRA", "instrumentType": "SECURITY", "urlTemplate": "q/{ticker}",
       "responseFormat": "JSON", "jsonDataStructure": "SINGLE_OBJECT",
       "fieldMappings": [{"targetField": "last", "source": "l"}]}""";

  private final ConnectorDraftValidator validator = new ConnectorDraftValidator(FACTORY.getValidator());
  private final ConnectorDefinitionExchange exchange = new ConnectorDefinitionExchange(validator);

  @AfterAll
  static void close() {
    FACTORY.close();
  }

  @Test
  @DisplayName("Real connectors have a content that exchanging it leaves unchanged, except two that cannot be expressed")
  void realConnectors() throws IOException {
    List<String> withContent = new ArrayList<>();
    try (InputStream in = getClass().getResourceAsStream("/testdata/generic-connectors.json")) {
      for (GenericConnectorDef def : JSON.readValue(in, GenericConnectorDef[].class)) {
        exchange.findContent(def).ifPresent(content -> {
          withContent.add(def.getShortId());
          String sent = JSON.writeValueAsString(ConnectorDefinitionExchange.toConnector(content));
          assertThat(sent).doesNotContain(def.getReadableName(), "description");
          assertThat(exchange.read(JSON.readValue(sent, Connector.class))).isEqualTo(content);
        });
      }
    }
    // gettex has a token configuration, sixgroup no field mapping for the date
    assertThat(withContent).containsExactlyInAnyOrder("bxswiss", "fuw", "fxubc_gen", "otcx");
  }

  @Test
  @DisplayName("The order of the parts and what has no effect make no difference")
  void sameContent() {
    Content own = read(Map.of());
    Content other = read(ConnectorDraftValidatorTest.map("""
        {"rateLimitRequests": 5, "rateLimitPeriodSec": 60,
         "httpHeaders": [{"name": "User-Agent", "value": "gt"}, {"name": "Accept", "value": "application/json"}],
         "endpoints": [{"feedSupport": "FS_HISTORY", "instrumentType": "SECURITY", "urlTemplate": "h/{ticker}",
         "responseFormat": "JSON", "jsonDataStructure": "ARRAY_OF_OBJECTS",
         "fieldMappings": [{"targetField": "close", "source": "c"}, {"targetField": "date", "source": "d"}]}]}"""));

    assertThat(exchange.differences(own, other)).isEmpty();
    assertThat(other.fingerprint()).isEqualTo(own.fingerprint());
  }

  @Test
  @DisplayName("Each difference is named by its path, an additional own endpoint is none")
  void differences() {
    Content own = read(Map.of("endpoints", List.of(endpoint(Map.of()), ConnectorDraftValidatorTest.map(INTRADAY))));

    assertThat(exchange.differences(own, read(Map.of()))).isEmpty();
    assertThat(ConnectorDefinitionExchange.endpointsNotOffered(own, read(Map.of())))
        .containsExactly("FS_INTRA/SECURITY");
    assertThat(exchange.differences(own, read(Map.of("endpoints", List.of(endpoint(Map.of("urlTemplate", "x/{ticker}")))))))
        .containsExactly(new Difference("endpoints[FS_HISTORY/SECURITY].urlTemplate", "h/{ticker}", "x/{ticker}"));
    assertThat(exchange.differences(own, read(Map.of("httpHeaders", List.of(Map.of("name", "Accept", "value", "a/b"))))))
        .containsExactlyInAnyOrder(new Difference("httpHeaders[Accept]", "application/json", "a/b"),
            new Difference("httpHeaders[User-Agent]", "gt", null));
    assertThat(exchange.differences(read(Map.of()), own))
        .containsExactly(new Difference("endpoints[FS_INTRA/SECURITY]", null, "q/{ticker}"));
  }

  @Test
  @DisplayName("An offer that breaks a rule is refused with the field")
  void refusedOffers() {
    assertRefused("endpoints[0].responseFormat",
        Map.of("endpoints", List.of(endpoint(Map.of("responseFormat", "PARQUET")))));
    assertRefused("httpHeaders[1].name", Map.of("httpHeaders",
        List.of(Map.of("name", "Accept", "value", "a"), Map.of("name", "accept", "value", "b"))));
    assertRefused("domainUrl", Map.of("domainUrl", "https://"));
    assertThatThrownBy(() -> exchange.read(null)).isInstanceOf(ConnectorDraftException.class);
  }

  @Test
  @DisplayName("A fixed key or token is reported, a placeholder and a harmless header are not")
  void conspicuousPlaces() {
    Map<String, Object> url = endpoint(Map.of("urlTemplate", "h/{ticker}?token=abc&range=max"));
    assertThat(ConnectorDefinitionExchange.conspicuousPlaces(read(Map.of("endpoints", List.of(url), "httpHeaders",
        List.of(Map.of("name", "X-Api-Key", "value", "secret"), Map.of("name", "User-Agent", "value", "gt"))))))
            .containsExactlyInAnyOrder(new ConspicuousPlace("httpHeaders[X-Api-Key]", "secret"),
                new ConspicuousPlace("endpoints[FS_HISTORY/SECURITY].urlTemplate?token", "abc"));

    Map<String, Object> placeholder = endpoint(Map.of("urlTemplate", "h/{ticker}?token={apiKey}"));
    assertThat(ConnectorDefinitionExchange.conspicuousPlaces(read(Map.of("needsApiKey", true, "endpoints",
        List.of(placeholder), "httpHeaders", List.of(Map.of("name", "X-Api-Key", "value", "{apiKey}")))))).isEmpty();
  }

  // ------------------------------------------------ Helpers ----------------------------------------------

  private Content read(Map<String, Object> changes) {
    return exchange.read(connector(changes));
  }

  private void assertRefused(String path, Map<String, Object> changes) {
    ConnectorDraftException refusal = catchThrowableOfType(ConnectorDraftException.class, () -> read(changes));
    assertThat(refusal).as(path).isNotNull();
    assertThat(refusal.getPath()).isEqualTo(path);
  }

  static Connector connector(Map<String, Object> changes) {
    Map<String, Object> connector = new HashMap<>(ConnectorDraftValidatorTest.map(CONNECTOR));
    connector.putAll(changes);
    return JSON.convertValue(connector, Connector.class);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> endpoint(Map<String, Object> changes) {
    Map<String, Object> endpoint = new HashMap<>(
        ((List<Map<String, Object>>) ConnectorDraftValidatorTest.map(CONNECTOR).get("endpoints")).getFirst());
    endpoint.putAll(changes);
    return endpoint;
  }
}
