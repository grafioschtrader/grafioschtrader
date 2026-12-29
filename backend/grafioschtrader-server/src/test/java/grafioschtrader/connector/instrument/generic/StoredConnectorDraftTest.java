package grafioschtrader.connector.instrument.generic;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.RecordComponent;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import grafioschtrader.connector.instrument.generic.ConnectorDraft.Endpoint;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.FieldMapping;
import grafioschtrader.entities.GenericConnectorDef;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Whether a stored connector reads as the draft it was saved from, so that an update loses nothing. */
class StoredConnectorDraftTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** Together these two drafts set every field a draft knows. */
  private static final List<String> DRAFTS = List.of("""
      {"shortId": "first", "readableName": "First", "domainUrl": "https://api.example.com/",
       "description": {"de": "Kurse", "en": "Prices"}, "needsApiKey": true, "rateLimitType": "TOKEN_BUCKET",
       "rateLimitRequests": 5, "rateLimitPeriodSec": 60, "intradayDelaySeconds": 0, "regexUrlPattern": "[A-Z]+",
       "needHistoryGapFiller": true, "gbxDividerEnabled": true, "supportedCategories": ["EQUITIES", "ETF"],
       "geoRestrictions": "US XSWX:-ETF", "httpHeaders": [{"name": "X-Key", "value": "{apiKey}"}],
       "endpoints": [
        {"feedSupport": "FS_HISTORY", "instrumentType": "SECURITY", "urlTemplate": "h/{ticker}?n={limit}",
         "responseFormat": "JSON", "numberFormat": "SWISS", "dateFormatType": "PATTERN",
         "dateFormatPattern": "yyyyMMdd", "jsonDataStructure": "COLUMN_ROW_ARRAYS", "jsonDataPath": "data.rows",
         "jsonColumnNamesPath": "data.names", "jsonStatusPath": "status", "jsonStatusOkValue": "ok",
         "tickerUppercase": false, "urlExtensionTemplate": "{ticker}", "maxDataPoints": 500,
         "options": ["SKIP_WEEKEND_DATA", "REMOVE_DUPLICATE_DATES"],
         "fieldMappings": [{"targetField": "date", "source": "d"},
                           {"targetField": "close", "source": "c", "dividerExpression": "100"},
                           {"targetField": "volume", "source": "v", "required": true}]}]}""",
      """
          {"shortId": "second", "domainUrl": "https://api.example.com/", "rateLimitType": "SEMAPHORE",
           "rateLimitConcurrent": 2, "endpoints": [
            {"feedSupport": "FS_HISTORY", "instrumentType": "CURRENCY", "urlTemplate": "h/{ticker}",
             "responseFormat": "CSV", "csvDelimiter": ";", "csvSkipHeaderLines": 0, "tickerBuildStrategy": "CURRENCY_PAIR",
             "currencyPairSeparator": "/", "currencyPairSuffix": "=X",
             "fieldMappings": [{"targetField": "date", "csvColumnIndex": 0}, {"targetField": "close", "csvColumnIndex": 4}]},
            {"feedSupport": "FS_INTRA", "instrumentType": "SECURITY", "urlTemplate": "q/{ticker}",
             "responseFormat": "HTML", "htmlCssSelector": "span.price", "htmlExtractMode": "REGEX_GROUPS",
             "htmlTextCleanup": "[A-Z]", "htmlExtractRegex": "([0-9.]+)", "htmlSplitDelimiter": "\\\\s+",
             "fieldMappings": [{"targetField": "last", "source": "1"}]}]}""");

  @Test
  @DisplayName("A connector saved from a draft gives back every field of it")
  void everyFieldComesBack() {
    Set<String> covered = new HashSet<>();
    try (ValidatorFactory factory = Validation.buildDefaultValidatorFactory()) {
      ConnectorDraftValidator validator = new ConnectorDraftValidator(factory.getValidator());
      for (String json : DRAFTS) {
        ConnectorDraft draft = ConnectorDraftReader.readDraft(ConnectorDraftValidatorTest.map(json));
        GenericConnectorDef def = validator.toDefinition(draft);

        ConnectorDraft read = StoredConnectorDraft.toDraft(def);

        assertContains(JSON.valueToTree(read), JSON.readTree(json), "draft");
        assertThat(StoredConnectorDraft.toDraft(validator.toDefinition(read))).isEqualTo(read);
        addSetFields(draft, covered);
        draft.endpoints().forEach(endpoint -> addSetFields(endpoint, covered));
        draft.endpoints().stream().flatMap(endpoint -> endpoint.fieldMappings().stream())
            .forEach(mapping -> addSetFields(mapping, covered));
      }
    }
    assertThat(covered).as("a new field of a draft belongs into one of the drafts above")
        .containsExactlyInAnyOrderElementsOf(Stream.of(ConnectorDraft.class, Endpoint.class, FieldMapping.class)
            .flatMap(StoredConnectorDraftTest::fields).collect(Collectors.toSet()));
  }

  /** What the draft leaves out may appear with its default, but nothing it names may differ. */
  private static void assertContains(JsonNode actual, JsonNode expected, String path) {
    if (expected.isObject()) {
      expected.propertyNames().forEach(name -> {
        assertThat(actual.has(name)).as(path + "." + name).isTrue();
        assertContains(actual.get(name), expected.get(name), path + "." + name);
      });
    } else if (expected.isArray()) {
      assertThat(actual.size()).as(path).isEqualTo(expected.size());
      for (int i = 0; i < expected.size(); i++) {
        assertContains(actual.get(i), expected.get(i), path + "[" + i + "]");
      }
    } else {
      assertThat(actual).as(path).isEqualTo(expected);
    }
  }

  private static Stream<String> fields(Class<?> type) {
    return Stream.of(type.getRecordComponents()).map(component -> type.getSimpleName() + "." + component.getName());
  }

  private static void addSetFields(Record value, Set<String> covered) {
    for (RecordComponent component : value.getClass().getRecordComponents()) {
      try {
        if (component.getAccessor().invoke(value) != null) {
          covered.add(value.getClass().getSimpleName() + "." + component.getName());
        }
      } catch (ReflectiveOperationException e) {
        throw new AssertionError(e);
      }
    }
  }
}
