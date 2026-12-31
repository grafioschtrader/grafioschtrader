package grafioschtrader.gtnet.model;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

import grafiosch.gnet.dataset.GNetDataset;
import grafioschtrader.gtnet.GTNetExchangeKindType;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Version 1 of the dataset {@code generic-connector}: definitions of generic connectors an administrator offers. The
 * names of the fields are those of a connector draft, but the records are separate, because a draft is the contract of
 * the assistant tools and changes with them.
 *
 * <p>
 * Every new field of {@link Connector} needs a new version, also an optional one: a receiver ignores what it does not
 * know and would store a connector that works differently from the one offered.
 * </p>
 */
public final class GenericConnectorDatasetV1 {

  /** Most connectors of one page. */
  public static final int PAGE_SIZE = 20;

  public static final GNetDataset<Query, Answer> DATASET = new GNetDataset<>("generic-connector", 1,
      GTNetExchangeKindType.CONNECTOR_DEFINITION, Query.class, Answer.class);

  @JsonInclude(JsonInclude.Include.NON_NULL)
  @Schema(description = """
      Either one connector, or the page of all offered connectors that follows a short id. The first page has neither
      of them""")
  public record Query(String shortId, String afterShortId) {
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  @Schema(description = "Offered connectors by short id. One that is unknown or not offered is missing")
  public record Answer(List<Offer> offers, @Schema(description = """
      Value of afterShortId for the next page, missing after the last one""") String nextShortId) {
  }

  public record Offer(Connector connector, @Schema(description = """
      Whether the supplier shares the prices of this provider. For information only""") boolean pricesMayBeSent,
      @Schema(description = "At most one per instrument type, to try the connector with") List<Example> examples) {
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  @Schema(description = "A public instrument the supplier loads through the connector")
  public record Example(String instrumentType, @Schema(description = """
      FS_HISTORY and FS_INTRA, as far as the supplier loads them for this instrument""") List<String> feeds, String isin,
      String currency, String fromCurrency, String toCurrency, String historyExtension, String intraExtension) {
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  @Schema(description = """
      The definition without its name and description, which are texts of a user. An API key appears only as the
      placeholder {apiKey}""")
  public record Connector(String shortId, String domainUrl, Boolean needsApiKey, String rateLimitType,
      Integer rateLimitRequests, Integer rateLimitPeriodSec, Integer rateLimitConcurrent, Integer intradayDelaySeconds,
      String regexUrlPattern, Boolean needHistoryGapFiller, Boolean gbxDividerEnabled, List<String> supportedCategories,
      String geoRestrictions, List<HttpHeader> httpHeaders, List<Endpoint> endpoints) {
  }

  public record HttpHeader(String name, String value) {
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record Endpoint(String feedSupport, String instrumentType, String urlTemplate, String responseFormat,
      String numberFormat, String dateFormatType, String dateFormatPattern, String jsonDataStructure, String jsonDataPath,
      String jsonColumnNamesPath, String jsonStatusPath, String jsonStatusOkValue, String csvDelimiter,
      Integer csvSkipHeaderLines, String htmlCssSelector, String htmlExtractMode, String htmlTextCleanup,
      String htmlExtractRegex, String htmlSplitDelimiter, String tickerBuildStrategy, String currencyPairSeparator,
      String currencyPairSuffix, Boolean tickerUppercase, String urlExtensionTemplate, Integer maxDataPoints,
      List<String> options, List<FieldMapping> fieldMappings) {
  }

  @JsonInclude(JsonInclude.Include.NON_NULL)
  public record FieldMapping(String targetField, String source, Integer csvColumnIndex, String dividerExpression,
      Boolean required) {
  }

  private GenericConnectorDatasetV1() {
  }
}
