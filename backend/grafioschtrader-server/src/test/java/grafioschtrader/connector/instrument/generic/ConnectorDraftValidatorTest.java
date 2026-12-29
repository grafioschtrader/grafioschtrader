package grafioschtrader.connector.instrument.generic;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.types.NumberFormatType;
import jakarta.validation.Validation;
import jakarta.validation.ValidatorFactory;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Which drafts of a generic connector are refused, and with the path of which field. */
class ConnectorDraftValidatorTest {

  static final String DRAFT = """
      {"shortId": "example", "domainUrl": "https://api.example.com/", "needsApiKey": true,
       "description": {"en": "Shares of the USA"}, "rateLimitType": "TOKEN_BUCKET", "rateLimitRequests": 5,
       "rateLimitPeriodSec": 60, "supportedCategories": ["EQUITIES", "ETF"], "geoRestrictions": "US XSWX:-ETF",
       "regexUrlPattern": "[A-Z.]+", "httpHeaders": [{"name": "Authorization", "value": "Bearer {apiKey}"}],
       "endpoints": [
        {"feedSupport": "FS_HISTORY", "instrumentType": "SECURITY",
         "urlTemplate": "h/{ticker}?from={fromDate}&to={toDate}&n={limit}", "responseFormat": "JSON",
         "jsonDataStructure": "ARRAY_OF_OBJECTS", "maxDataPoints": 5000, "options": ["SKIP_WEEKEND_DATA"],
         "fieldMappings": [{"targetField": "date", "source": "d"}, {"targetField": "close", "source": "c"},
                           {"targetField": "volume", "source": "v"}]},
        {"feedSupport": "FS_INTRA", "instrumentType": "CURRENCY",
         "urlTemplate": "q/{ticker}", "responseFormat": "HTML", "tickerBuildStrategy": "CURRENCY_PAIR",
         "htmlCssSelector": "span.price", "htmlExtractMode": "REGEX_GROUPS", "htmlExtractRegex": "([0-9.]+)",
         "fieldMappings": [{"targetField": "last", "source": "1"}]}]}""";

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static ValidatorFactory factory;

  @BeforeAll
  static void createValidator() {
    factory = Validation.buildDefaultValidatorFactory();
  }

  @AfterAll
  static void closeValidator() {
    factory.close();
  }

  @Test
  @DisplayName("A complete draft becomes an inactive definition with the defaults of the user interface")
  void completeDraft() {
    GenericConnectorDef def = validate(DRAFT);

    assertThat(def.isActivated()).isFalse();
    assertThat(def.isGtNetSendAllowed()).isFalse();
    assertThat(def.isSupportsSecurity()).isTrue();
    assertThat(def.isSupportsCurrency()).isTrue();
    assertThat(def.getReadableName()).isEqualTo("example");
    assertThat(def.getSupportedCategories()).isEqualTo("EQUITIES,ETF");
    GenericConnectorEndpoint history = def.getEndpoints().getFirst();
    assertThat(history.getNumberFormat()).isEqualTo(NumberFormatType.PLAIN);
    assertThat(history.isTickerUppercase()).isTrue();
    assertThat(history.getFieldMappings()).extracting(mapping -> mapping.isRequired()).containsExactly(true, true,
        false);
  }

  /** Each row changes one field of the complete draft; the value is JSON, and "-" removes the field. */
  @ParameterizedTest
  @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
      shortId                                    | "Example"          | shortId                     | short.id
      shortId                                    | "abcdefghijklmnopqrstuvwx" | shortId             | short.id
      activated                                  | true               | activated                   | unknown.field
      needsApiKey                                | "yes"              | needsApiKey                 | wrong.type
      supportedCategories                        | ["SHARES"]         | supportedCategories[0]      | allowed.values
      geoRestrictions                            | "US Switzerland"   | geoRestrictions             | geo
      geoRestrictions                            | "XSWX:-SHARES"     | geoRestrictions             | geo
      regexUrlPattern                            | "[A-Z"             | regexUrlPattern             | regex
      rateLimitRequests                          | -                  | rateLimitRequests           | required
      needsApiKey                                | false              | httpHeaders[0].value        | api.key.not.needed
      domainUrl                                  | "ftp://example.com/" | domainUrl                 | url.invalid
      domainUrl                                  | "https://me@example.com/" | domainUrl            | url.invalid
      domainUrl                                  | "https://"         | domainUrl                   | domain.host.missing
      domainUrl                                  | "https://example.com" | endpoints[0].urlTemplate | url.other.host
      httpHeaders/0/name                         | "Cookie"           | httpHeaders[0].name         | header.refused
      httpHeaders/0/name                         | "Host"             | httpHeaders[0].name         | header.refused
      httpHeaders/0/name                         | "A B"              | httpHeaders[0].name         | header.invalid
      httpHeaders/0/value                        | "Bearer abc123"    | httpHeaders[0].value        | header.authorization
      endpoints                                  | []                 | endpoints                   | required
      endpoints/0/feedSupport                    | "FS_DIVIDEND"      | endpoints[0].feedSupport    | allowed.values
      endpoints/0/responseFormat                 | 1                  | endpoints[0].responseFormat | allowed.values
      endpoints/0/responseFormat                 | "HTML"             | endpoints[0].responseFormat | history.html
      endpoints/0/jsonDataStructure              | "SINGLE_OBJECT"    | endpoints[0].jsonDataStructure | single.object
      endpoints/0/jsonDataStructure              | -                  | endpoints[0].jsonDataStructure | required
      endpoints/0/jsonDataStructure              | "COLUMN_ROW_ARRAYS" | endpoints[0].jsonColumnNamesPath | required
      endpoints/0/maxDataPoints                  | 0                  | endpoints[0].maxDataPoints  | number.range
      endpoints/0/maxDataPoints                  | -                  | endpoints[0].urlTemplate    | url.placeholder
      endpoints/0/urlTemplate                    | "h/{symbol}"       | endpoints[0].urlTemplate    | url.placeholder
      endpoints/0/urlTemplate                    | "h/{fromCurrency}" | endpoints[0].urlTemplate    | url.placeholder
      endpoints/0/tickerBuildStrategy            | "CURRENCY_PAIR"    | endpoints[0].tickerBuildStrategy | allowed.values
      endpoints/0/dateFormatType                 | "PATTERN"          | endpoints[0].dateFormatPattern | required
      endpoints/0/options                        | ["INTRADAY_USE_LAST_BAR"] | endpoints[0].options | allowed.values
      endpoints/0/fieldMappings/1/targetField    | "last"             | endpoints[0].fieldMappings[1].targetField | allowed.values
      endpoints/0/fieldMappings/1/targetField    | "date"             | endpoints[0].fieldMappings[1].targetField | duplicate.target
      endpoints/0/fieldMappings/1/targetField    | "open"             | endpoints[0].fieldMappings  | target.missing
      endpoints/0/fieldMappings/0/targetFeld     | "date"             | endpoints[0].fieldMappings[0].targetFeld | unknown.field
      endpoints/0/fieldMappings/1/source         | -                  | endpoints[0].fieldMappings[1].source | required
      endpoints/0/fieldMappings/1/dividerExpression | "0"             | endpoints[0].fieldMappings[1].dividerExpression | divider
      endpoints/1/feedSupport                    | "FS_HISTORY"       | endpoints[1].responseFormat | history.html
      endpoints/1/htmlCssSelector                | "span[["           | endpoints[1].htmlCssSelector | css.selector
      endpoints/1/htmlExtractRegex               | -                  | endpoints[1].htmlExtractRegex | required
      endpoints/1/fieldMappings/0/source         | "price"            | endpoints[1].fieldMappings[0].source | number.range
      """)
  void refused(String field, String value, String path, String messageKey) {
    ObjectNode draft = (ObjectNode) JSON.readTree(DRAFT);
    change(draft, field, value);

    assertRefused(draft.toString(), path, messageKey);
  }

  @Test
  @DisplayName("A pattern with a time is refused only where it would have to fill a date in the URL")
  void datePatternWithTime() {
    ObjectNode draft = (ObjectNode) JSON.readTree(DRAFT);
    change(draft, "endpoints/0/dateFormatType", "\"PATTERN\"");
    change(draft, "endpoints/0/dateFormatPattern", "\"yyyyMMddHHmmss\"");
    assertRefused(draft.toString(), "endpoints[0].dateFormatPattern", "date.pattern.url");

    change(draft, "endpoints/0/urlTemplate", "\"h/{ticker}?from={fromUnix}&n={limit}\"");
    validate(draft.toString());
  }

  @Test
  @DisplayName("The host may not depend on a placeholder, and a text longer than its column is refused")
  void hostAndLength() {
    ObjectNode draft = (ObjectNode) JSON.readTree(DRAFT);
    change(draft, "domainUrl", "\"https://example.com\"");
    change(draft, "endpoints/0/urlTemplate", "\"{ticker}/h\"");
    change(draft, "endpoints/1/urlTemplate", "\"/q\"");
    assertRefused(draft.toString(), "endpoints[0].urlTemplate", "url.other.host");

    draft = (ObjectNode) JSON.readTree(DRAFT);
    change(draft, "readableName", "\"" + "n".repeat(101) + "\"");
    ConnectorDraftException refusal = assertRefused(draft.toString(), "readableName", "max.length");
    assertThat(refusal.getMessageArgs()).containsExactly(100);
  }

  @Test
  @DisplayName("Endpoints on different hosts are possible without an API key")
  void differentHosts() {
    ObjectNode draft = (ObjectNode) JSON.readTree(DRAFT);
    change(draft, "domainUrl", "\"https://\"");
    change(draft, "needsApiKey", "false");
    change(draft, "httpHeaders", "-");
    change(draft, "endpoints/0/urlTemplate", "\"a.example.com/{ticker}\"");
    change(draft, "endpoints/1/urlTemplate", "\"b.example.com/{ticker}\"");
    validate(draft.toString());

    change(draft, "endpoints/1/urlTemplate", "\"a.example.com/{ticker}\"");
    assertRefused(draft.toString(), "domainUrl", "domain.host.missing");
  }

  @Test
  @DisplayName("The same kind of endpoint cannot appear twice")
  void duplicateEndpoint() {
    ObjectNode draft = (ObjectNode) JSON.readTree(DRAFT);
    ArrayNode endpoints = (ArrayNode) draft.get("endpoints");
    endpoints.add(endpoints.get(0).deepCopy());

    assertRefused(draft.toString(), "endpoints[2]", "duplicate.endpoint");
  }

  static GenericConnectorDef validate(String json) {
    return new ConnectorDraftValidator(factory.getValidator()).toDefinition(ConnectorDraftReader.readDraft(map(json)));
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> map(String json) {
    return JSON.readValue(json, Map.class);
  }

  private static ConnectorDraftException assertRefused(String json, String path, String messageKey) {
    ConnectorDraftException refusal = catchThrowableOfType(ConnectorDraftException.class, () -> validate(json));
    assertThat(refusal).isNotNull();
    assertThat(List.of(refusal.getPath(), refusal.getMessageKey())).containsExactly(path,
        "gt.connector.draft." + messageKey);
    return refusal;
  }

  /** Sets the field at a path such as {@code endpoints/0/urlTemplate}. */
  private static void change(ObjectNode draft, String field, String value) {
    int slash = field.lastIndexOf('/');
    ObjectNode parent = slash < 0 ? draft : (ObjectNode) draft.at("/" + field.substring(0, slash));
    String name = field.substring(slash + 1);
    if ("-".equals(value)) {
      parent.remove(name);
    } else {
      parent.set(name, JSON.readTree(value));
    }
  }
}
