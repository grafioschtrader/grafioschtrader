package grafioschtrader.connector.instrument.generic;

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import grafioschtrader.connector.instrument.IFeedConnector.AssetclassCategory;
import grafioschtrader.types.DateFormatType;
import grafioschtrader.types.EndpointOption;
import grafioschtrader.types.HtmlExtractMode;
import grafioschtrader.types.JsonDataStructure;
import grafioschtrader.types.NumberFormatType;
import grafioschtrader.types.RateLimitType;
import grafioschtrader.types.ResponseFormatType;
import grafioschtrader.types.TickerBuildStrategy;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * The draft of a generic connector as an assistant or a user hands it over. It deliberately is not the entity
 * {@code GenericConnectorDef}: what a draft must not set, such as the activation, a token configuration or the API key
 * itself, does not exist here, and an unknown field is refused by {@link ConnectorDraftReader}.
 *
 * <p>
 * The descriptions are the only documentation a language model gets, so they carry the rules it needs for a first
 * draft. Every optional field is marked with {@code @JsonProperty(required = false)}, because the schema generator
 * would otherwise declare it as mandatory.
 * </p>
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
@Schema(description = "Draft of a generic connector to one data provider")
public record ConnectorDraft(
    @Schema(description = "Unique short id: 2 to 23 characters of a-z, 0-9, _ and -") String shortId,
    @JsonProperty(required = false) @Schema(description = "Name shown to the users, at most 100 characters") String readableName,
    @Schema(description = """
        Start of every URL, for example https://api.example.com/. Only 'https://' without a host is allowed when the \
        endpoints use different hosts and no API key is needed""") String domainUrl,
    @JsonProperty(required = false) @Schema(description = """
        Description per language, for example {"de": "...", "en": "..."}: what the provider offers and where to find the \
        URL extension of an instrument""") Map<String, String> description,
    @JsonProperty(required = false) @Schema(description = """
        True when the provider needs an API key. The key itself is never part of the draft; it is written as {apiKey} \
        in the URL or in a header""") Boolean needsApiKey, @JsonProperty(required = false) RateLimitType rateLimitType,
    @JsonProperty(required = false) @Schema(description = "Requests per period for TOKEN_BUCKET") Integer rateLimitRequests,
    @JsonProperty(required = false) @Schema(description = "Period in seconds for TOKEN_BUCKET") Integer rateLimitPeriodSec,
    @JsonProperty(required = false) @Schema(description = "Requests at the same time for SEMAPHORE") Integer rateLimitConcurrent,
    @JsonProperty(required = false) @Schema(description = "Delay of the last price in seconds, default 900") Integer intradayDelaySeconds,
    @JsonProperty(required = false) @Schema(description = "Java regular expression the whole URL extension must match") String regexUrlPattern,
    @JsonProperty(required = false) @Schema(description = "True to fill missing trading days of the history") Boolean needHistoryGapFiller,
    @JsonProperty(required = false) @Schema(description = """
        True when the provider quotes in pence or cents on exchanges such as London; GT then divides these prices by \
        100""") Boolean gbxDividerEnabled,
    @JsonProperty(required = false) @Schema(description = "Kinds of instruments the provider offers; none means all") List<AssetclassCategory> supportedCategories,
    @JsonProperty(required = false) @Schema(description = """
        Exchanges the provider covers, separated by a space: country codes such as CH or MICs such as XSWX; \
        XSWX:-ETF excludes a category there""") String geoRestrictions,
    @JsonProperty(required = false) @Schema(description = """
        Additional request headers. Not allowed: Cookie, Proxy-Authorization, Accept-Encoding, Host and other headers \
        of the connection""") List<HttpHeader> httpHeaders,
    @Schema(description = "One endpoint per combination of feedSupport and instrumentType") List<Endpoint> endpoints) {

  /** Historical prices or the last price. */
  public enum Feed {
    FS_HISTORY, FS_INTRA
  }

  /** The kind of instrument an endpoint serves. */
  public enum InstrumentType {
    SECURITY, CURRENCY
  }

  @Schema(description = "A request header")
  public record HttpHeader(String name,
      @Schema(description = "Value; {apiKey} stands for the API key, for example 'Bearer {apiKey}'") String value) {
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  @Schema(description = "One request of the provider and how its response is read")
  public record Endpoint(@Schema(description = "FS_HISTORY: daily closes; FS_INTRA: last price") Feed feedSupport,
      InstrumentType instrumentType, @Schema(description = """
          Appended to domainUrl. Placeholders: {ticker}, {apiKey}, {limit} (maxDataPoints), {fromCurrency}, \
          {toCurrency}, {fromDate}, {toDate} (formatted with dateFormatType), {fromUnix}, {toUnix}, {fromUnixMs}, \
          {toUnixMs}, {fromDay}, {fromMonth}, {fromYear}, {toDay}, {toMonth}, {toYear}""") String urlTemplate,
      @Schema(description = "HTML only for FS_INTRA") ResponseFormatType responseFormat,
      @JsonProperty(required = false) @Schema(description = """
          PLAIN (default) for 1234.56, US for 1,234.56, GERMAN for 1.234,56, SWISS for 1'234.56""") NumberFormatType numberFormat,
      @JsonProperty(required = false) @Schema(description = """
          Format of the dates in the response and of {fromDate} and {toDate}, default ISO_DATE""") DateFormatType dateFormatType,
      @JsonProperty(required = false) @Schema(description = "Java date pattern for PATTERN, for example yyyyMMdd") String dateFormatPattern,
      @JsonProperty(required = false) @Schema(description = """
          Mandatory for JSON. ARRAY_OF_OBJECTS: one object per day; PARALLEL_ARRAYS: one array per field; \
          COLUMN_ROW_ARRAYS: rows as arrays with the column names elsewhere; SINGLE_OBJECT: only for \
          FS_INTRA""") JsonDataStructure jsonDataStructure,
      @JsonProperty(required = false) @Schema(description = "Path to the data separated by dots, array positions as numbers, for example chart.result.0") String jsonDataPath,
      @JsonProperty(required = false) @Schema(description = "Path to the array with the column names for COLUMN_ROW_ARRAYS") String jsonColumnNamesPath,
      @JsonProperty(required = false) @Schema(description = "Path to a status field of the response") String jsonStatusPath,
      @JsonProperty(required = false) @Schema(description = "Value of the status field that means success") String jsonStatusOkValue,
      @JsonProperty(required = false) @Schema(description = "Separator of CSV, default comma") String csvDelimiter,
      @JsonProperty(required = false) @Schema(description = "Header lines of CSV to skip, default 1") Integer csvSkipHeaderLines,
      @JsonProperty(required = false) @Schema(description = "CSS selector of the element with the price") String htmlCssSelector,
      @JsonProperty(required = false) @Schema(description = """
          Mandatory for HTML. REGEX_GROUPS: groups of htmlExtractRegex; SPLIT_POSITIONS: parts of the text; \
          MULTI_SELECTOR: a CSS selector per field""") HtmlExtractMode htmlExtractMode,
      @JsonProperty(required = false) @Schema(description = "Regular expression of the text to remove before reading") String htmlTextCleanup,
      @JsonProperty(required = false) String htmlExtractRegex,
      @JsonProperty(required = false) @Schema(description = "Regular expression that separates the parts for SPLIT_POSITIONS") String htmlSplitDelimiter,
      @JsonProperty(required = false) @Schema(description = """
          URL_EXTEND (default): {ticker} is the URL extension entered at the instrument; CURRENCY_PAIR: it is built \
          from both currency codes""") TickerBuildStrategy tickerBuildStrategy,
      @JsonProperty(required = false) @Schema(description = "Between the currency codes, for example /") String currencyPairSeparator,
      @JsonProperty(required = false) @Schema(description = "After the currency codes, for example =X") String currencyPairSuffix,
      @JsonProperty(required = false) @Schema(description = "Whether {ticker} is written in capitals, default true") Boolean tickerUppercase,
      @JsonProperty(required = false) @Schema(description = """
          Rule that derives the URL extension of a security from {isin}, {ticker}, {currency}, {mic} or \
          {valorCH}""") String urlExtensionTemplate, @JsonProperty(required = false) @Schema(description = """
          Rows the provider returns at most per request. GT then asks for the days after the last row until the end \
          date is reached""") Integer maxDataPoints, @JsonProperty(required = false) @Schema(description = """
          FS_HISTORY: SKIP_WEEKEND_DATA (not for cryptocurrencies, which trade on weekends), \
          REMOVE_DUPLICATE_DATES; FS_INTRA: INTRADAY_USE_LAST_BAR takes the last \
          instead of the first element""") List<EndpointOption> options,
      @JsonProperty(required = false) @Schema(description = """
          Fields of the response. Empty to see only what GT receives from the address""") List<FieldMapping> fieldMappings) {
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  @Schema(description = "Where a value stands in the response")
  public record FieldMapping(
      @Schema(description = """
          FS_HISTORY: date, open, high, low, close, volume (date and close are mandatory); FS_INTRA: last, open, high, low, \
          volume, prevClose, changePercentage, timestamp (last is mandatory; timestamp only with JSON and as ISO 8601 with \
          offset)""") String targetField,
      @JsonProperty(required = false) @Schema(description = """
          JSON: name or path within a row; REGEX_GROUPS: number of the group; MULTI_SELECTOR: CSS selector. Not for \
          CSV""") String source,
      @JsonProperty(required = false) @Schema(description = "Position from 0 for CSV and SPLIT_POSITIONS") Integer csvColumnIndex,
      @JsonProperty(required = false) @Schema(description = "Number the value is divided by") String dividerExpression,
      @JsonProperty(required = false) @Schema(description = """
          Whether a row without this value is an error; default true for date, close and last, otherwise false""") Boolean required) {
  }
}
