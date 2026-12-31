package grafioschtrader.connector.instrument.generic;

import static grafioschtrader.connector.instrument.generic.ConnectorDraftException.invalid;

import java.net.URI;
import java.net.http.HttpRequest;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

import org.jsoup.select.QueryParser;
import org.springframework.stereotype.Component;

import grafiosch.common.UiLanguages;
import grafiosch.entities.MultilanguageString;
import grafioschtrader.connector.instrument.IFeedConnector.AssetclassCategory;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.Endpoint;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.Feed;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.FieldMapping;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.HttpHeader;
import grafioschtrader.connector.instrument.generic.ConnectorDraft.InstrumentType;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.entities.GenericConnectorFieldMapping;
import grafioschtrader.entities.GenericConnectorHttpHeader;
import grafioschtrader.types.DateFormatType;
import grafioschtrader.types.EndpointOption;
import grafioschtrader.types.HtmlExtractMode;
import grafioschtrader.types.JsonDataStructure;
import grafioschtrader.types.NumberFormatType;
import grafioschtrader.types.RateLimitType;
import grafioschtrader.types.ResponseFormatType;
import grafioschtrader.types.TickerBuildStrategy;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;

/**
 * Checks the draft of a generic connector without a request and turns it into an unsaved definition. The user interface
 * leaves most of these rules to the first failing download; a draft written by a language model is refused earlier and
 * with the path of the wrong field, so that it can be corrected without another round.
 */
@Component
public class ConnectorDraftValidator {

  static final int MAX_ENDPOINTS = 4;
  static final int MAX_HTTP_HEADERS = 20;
  static final int MAX_FIELD_MAPPINGS = 40;

  private static final Pattern SHORT_ID = Pattern.compile("[a-z0-9_-]{2,23}");
  private static final Pattern SCHEME_ONLY = Pattern.compile("(?i)https?://");
  private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^{}]*)\\}");
  private static final Pattern AUTHORIZATION = Pattern.compile("([A-Za-z][A-Za-z0-9_-]* )?\\{apiKey\\}");
  private static final Pattern GEO_RESTRICTION = Pattern.compile("([A-Z]{2}|[A-Z0-9]{4})(:-([A-Z_]+))?");
  private static final Set<String> DATE_PLACEHOLDERS = Set.of("fromDate", "toDate", "fromUnix", "toUnix", "fromUnixMs",
      "toUnixMs", "fromDay", "fromMonth", "fromYear", "toDay", "toMonth", "toYear");
  /** The client does not decompress a response, and the last five are reserved by the JDK. */
  private static final Set<String> REFUSED_HEADERS = Set.of("cookie", "proxy-authorization", "accept-encoding",
      "connection", "content-length", "expect", "host", "upgrade");
  private static final List<String> HISTORY_FIELDS = List.of("date", "open", "high", "low", "close", "volume");
  private static final List<String> INTRA_FIELDS = List.of("last", "open", "high", "low", "volume", "prevClose",
      "changePercentage");
  private static final Set<String> MANDATORY_FIELDS = Set.of("date", "close", "last");
  /** Fields whose name in the draft differs from the one of the entity. */
  private static final Map<String, String> DRAFT_NAMES = Map.of("sourceExpression", "source", "headerName", "name",
      "headerValue", "value");

  private final Validator validator;

  public ConnectorDraftValidator(Validator validator) {
    this.validator = validator;
  }

  /**
   * Checks a draft and creates the definition a connector is built from. Whether the short id is still free is not
   * checked here, see {@link ConnectorDraftCheckService#checkShortId}.
   *
   * @param draft the draft as {@link ConnectorDraftReader} read it
   * @return an unsaved, inactive definition that does not share its prices over GTNet
   * @throws ConnectorDraftException for the first rule that is broken
   */
  public GenericConnectorDef toDefinition(ConnectorDraft draft) {
    if (draft.shortId() == null || !SHORT_ID.matcher(draft.shortId()).matches()) {
      throw invalid("shortId", "gt.connector.draft.short.id");
    }
    require(draft.domainUrl(), "domainUrl");
    GenericConnectorDef def = new GenericConnectorDef();
    def.setShortId(draft.shortId());
    def.setReadableName(isBlank(draft.readableName()) ? draft.shortId() : draft.readableName().strip());
    def.setDomainUrl(draft.domainUrl());
    def.setNeedsApiKey(Boolean.TRUE.equals(draft.needsApiKey()));
    def.setActivated(false);
    def.setGtNetSendAllowed(false);
    def.setNeedHistoryGapFiller(Boolean.TRUE.equals(draft.needHistoryGapFiller()));
    def.setGbxDividerEnabled(Boolean.TRUE.equals(draft.gbxDividerEnabled()));
    if (draft.intradayDelaySeconds() != null) {
      def.setIntradayDelaySeconds(range(draft.intradayDelaySeconds(), 0, 7 * 86_400, "intradayDelaySeconds"));
    }
    def.setRegexUrlPattern(regex(draft.regexUrlPattern(), "regexUrlPattern"));
    setRateLimit(def, draft);
    def.setSupportedCategories(categories(draft.supportedCategories()));
    def.setGeoRestrictions(geoRestrictions(draft.geoRestrictions()));
    checkConstraints(def, "");
    // Only saving needs the description in every language of the user interface, which is a constraint of the entity
    def.setDescriptionNLS(description(draft.description()));
    def.setHttpHeaders(headers(def, draft));
    def.setEndpoints(endpoints(def, draft));
    def.setSupportsSecurity(serves(def, InstrumentType.SECURITY));
    def.setSupportsCurrency(serves(def, InstrumentType.CURRENCY));
    checkHosts(def);
    return def;
  }

  /**
   * Turns a draft into a definition that can be saved. In contrast to a check, every user sees the result, so it needs
   * a name and a description in every language of the user interface.
   *
   * @param draft the draft as {@link ConnectorDraftReader} read it
   * @return an unsaved, inactive definition that does not share its prices over GTNet
   * @throws ConnectorDraftException for the first rule that is broken
   */
  public GenericConnectorDef toSavableDefinition(ConnectorDraft draft) {
    GenericConnectorDef def = toDefinition(draft);
    require(draft.readableName(), "readableName");
    Map<String, String> texts = require(draft.description(), "description");
    for (String language : UiLanguages.codes()) {
      def.getDescriptionNLS().getMap().put(language, require(texts.get(language), "description." + language).strip());
    }
    return def;
  }

  private static boolean serves(GenericConnectorDef def, InstrumentType type) {
    return def.getEndpoints().stream().anyMatch(endpoint -> type.name().equals(endpoint.getInstrumentType()));
  }

  private static MultilanguageString description(Map<String, String> texts) {
    if (texts == null || texts.isEmpty()) {
      return null;
    }
    MultilanguageString description = new MultilanguageString();
    texts.forEach((language, text) -> {
      if (!UiLanguages.codes().contains(language)) {
        throw invalid("description", "gt.connector.draft.allowed.values", String.join(", ", UiLanguages.codes()));
      }
      if (text != null && text.length() > 2000) {
        throw invalid("description." + language, "gt.connector.draft.max.length", 2000);
      }
      description.getMap().put(language, text);
    });
    return description;
  }

  private static void setRateLimit(GenericConnectorDef def, ConnectorDraft draft) {
    RateLimitType type = draft.rateLimitType() == null ? RateLimitType.NONE : draft.rateLimitType();
    def.setRateLimitType(type);
    if (type == RateLimitType.TOKEN_BUCKET) {
      def.setRateLimitRequests(positiveShort(draft.rateLimitRequests(), "rateLimitRequests"));
      def.setRateLimitPeriodSec(positiveShort(draft.rateLimitPeriodSec(), "rateLimitPeriodSec"));
    } else if (type == RateLimitType.SEMAPHORE) {
      def.setRateLimitConcurrent(positiveShort(draft.rateLimitConcurrent(), "rateLimitConcurrent"));
    }
  }

  private static String categories(List<AssetclassCategory> categories) {
    if (categories == null || categories.isEmpty()) {
      return null;
    }
    checkNoNull(categories, "supportedCategories");
    return EnumSet.copyOf(categories).stream().map(Enum::name).collect(Collectors.joining(","));
  }

  private static String geoRestrictions(String notation) {
    if (isBlank(notation)) {
      return null;
    }
    for (String token : notation.strip().split("\\s+")) {
      Matcher matcher = GEO_RESTRICTION.matcher(token);
      boolean valid = matcher.matches();
      if (valid && matcher.group(3) != null) {
        valid = List.of(AssetclassCategory.values()).stream().anyMatch(c -> c.name().equals(matcher.group(3)));
      }
      if (!valid) {
        throw invalid("geoRestrictions", "gt.connector.draft.geo", token);
      }
    }
    return notation.strip();
  }

  // ------------------------------------------------ Headers ------------------------------------------------

  private List<GenericConnectorHttpHeader> headers(GenericConnectorDef def, ConnectorDraft draft) {
    List<GenericConnectorHttpHeader> headers = new ArrayList<>();
    List<HttpHeader> drafts = draft.httpHeaders() == null ? List.of() : draft.httpHeaders();
    if (drafts.size() > MAX_HTTP_HEADERS) {
      throw invalid("httpHeaders", "gt.connector.http.header.too.many", MAX_HTTP_HEADERS);
    }
    Set<String> names = new HashSet<>();
    for (int i = 0; i < drafts.size(); i++) {
      String path = "httpHeaders[" + i + "]";
      HttpHeader header = require(drafts.get(i), path);
      checkHeader(def, header, path);
      // Of two headers with the same name only the last one would be sent
      if (!names.add(header.name().toLowerCase(Locale.ROOT))) {
        throw invalid(path + ".name", "gt.connector.draft.duplicate.header");
      }
      GenericConnectorHttpHeader entity = new GenericConnectorHttpHeader();
      entity.setGenericConnectorDef(def);
      entity.setHeaderName(header.name());
      entity.setHeaderValue(header.value());
      checkConstraints(entity, path + ".");
      headers.add(entity);
    }
    return headers;
  }

  static void checkHeader(GenericConnectorDef def, HttpHeader header, String path) {
    String name = require(header.name(), path + ".name").toLowerCase(Locale.ROOT);
    String value = require(header.value(), path + ".value");
    if (REFUSED_HEADERS.contains(name)) {
      throw invalid(path + ".name", "gt.connector.draft.header.refused");
    }
    if ("authorization".equals(name) && !AUTHORIZATION.matcher(value).matches()) {
      throw invalid(path + ".value", "gt.connector.draft.header.authorization");
    }
    if (value.contains("{apiKey}") && !def.isNeedsApiKey()) {
      throw invalid(path + ".value", "gt.connector.draft.api.key.not.needed");
    }
    try {
      HttpRequest.newBuilder().setHeader(header.name(), value);
    } catch (IllegalArgumentException _) {
      throw invalid(path + ".name", "gt.connector.draft.header.invalid");
    }
  }

  // ------------------------------------------------ Endpoints ----------------------------------------------

  private List<GenericConnectorEndpoint> endpoints(GenericConnectorDef def, ConnectorDraft draft) {
    if (draft.endpoints() == null || draft.endpoints().isEmpty()) {
      throw invalid("endpoints", "gt.connector.draft.required");
    }
    if (draft.endpoints().size() > MAX_ENDPOINTS) {
      throw invalid("endpoints", "gt.connector.endpoint.too.many", MAX_ENDPOINTS);
    }
    List<GenericConnectorEndpoint> endpoints = new ArrayList<>();
    Set<String> kinds = new HashSet<>();
    for (int i = 0; i < draft.endpoints().size(); i++) {
      String path = "endpoints[" + i + "]";
      Endpoint endpoint = require(draft.endpoints().get(i), path);
      GenericConnectorEndpoint entity = endpoint(def, endpoint, path + ".");
      if (!kinds.add(entity.getFeedSupport() + entity.getInstrumentType())) {
        throw invalid(path, "gt.connector.draft.duplicate.endpoint");
      }
      checkConstraints(entity, path + ".");
      endpoints.add(entity);
    }
    return endpoints;
  }

  private GenericConnectorEndpoint endpoint(GenericConnectorDef def, Endpoint draft, String path) {
    GenericConnectorEndpoint endpoint = new GenericConnectorEndpoint();
    endpoint.setGenericConnectorDef(def);
    endpoint.setFeedSupport(require(draft.feedSupport(), path + "feedSupport").name());
    endpoint.setInstrumentType(require(draft.instrumentType(), path + "instrumentType").name());
    endpoint.setUrlTemplate(require(draft.urlTemplate(), path + "urlTemplate"));
    endpoint.setResponseFormat(require(draft.responseFormat(), path + "responseFormat"));
    endpoint.setNumberFormat(Objects.requireNonNullElse(draft.numberFormat(), NumberFormatType.PLAIN));
    endpoint.setTickerBuildStrategy(
        Objects.requireNonNullElse(draft.tickerBuildStrategy(), TickerBuildStrategy.URL_EXTEND));
    if (endpoint.getTickerBuildStrategy() == TickerBuildStrategy.CURRENCY_PAIR
        && draft.instrumentType() != InstrumentType.CURRENCY) {
      throw invalid(path + "tickerBuildStrategy", "gt.connector.draft.allowed.values", TickerBuildStrategy.URL_EXTEND);
    }
    endpoint.setCurrencyPairSeparator(draft.currencyPairSeparator());
    endpoint.setCurrencyPairSuffix(draft.currencyPairSuffix());
    endpoint.setTickerUppercase(draft.tickerUppercase() == null || draft.tickerUppercase());
    if (draft.maxDataPoints() != null) {
      endpoint.setMaxDataPoints(range(draft.maxDataPoints(), 1, 1_000_000, path + "maxDataPoints"));
      endpoint.setPaginationEnabled(true);
    }
    setUrlExtensionTemplate(endpoint, draft, path);
    setDateFormat(endpoint, draft, path);
    setOptions(endpoint, draft, path);
    setFormat(endpoint, draft, path);
    checkPlaceholders(def, endpoint, path);
    endpoint.setFieldMappings(fieldMappings(endpoint, draft, path));
    return endpoint;
  }

  private static void setUrlExtensionTemplate(GenericConnectorEndpoint endpoint, Endpoint draft, String path) {
    if (isBlank(draft.urlExtensionTemplate())) {
      return;
    }
    if (draft.instrumentType() != InstrumentType.SECURITY) {
      throw invalid(path + "urlExtensionTemplate", "gt.connector.url.extension.template.not.applicable");
    }
    if (!GenericUrlExtensionTemplate.isValid(draft.urlExtensionTemplate().strip())) {
      throw invalid(path + "urlExtensionTemplate", "gt.connector.url.extension.template.invalid",
          draft.urlExtensionTemplate());
    }
    endpoint.setUrlExtensionTemplate(draft.urlExtensionTemplate().strip());
  }

  private static void setDateFormat(GenericConnectorEndpoint endpoint, Endpoint draft, String path) {
    endpoint.setDateFormatType(Objects.requireNonNullElse(draft.dateFormatType(), DateFormatType.ISO_DATE));
    endpoint.setDateFormatPattern(draft.dateFormatPattern());
    if (endpoint.getDateFormatType() != DateFormatType.PATTERN) {
      return;
    }
    DateTimeFormatter formatter;
    try {
      formatter = DateTimeFormatter.ofPattern(require(draft.dateFormatPattern(), path + "dateFormatPattern"));
    } catch (IllegalArgumentException _) {
      throw invalid(path + "dateFormatPattern", "gt.connector.draft.date.pattern");
    }
    if (draft.urlTemplate().contains("{fromDate}") || draft.urlTemplate().contains("{toDate}")) {
      try {
        LocalDate.EPOCH.format(formatter);
      } catch (DateTimeException _) {
        throw invalid(path + "dateFormatPattern", "gt.connector.draft.date.pattern.url");
      }
    }
  }

  private static void setOptions(GenericConnectorEndpoint endpoint, Endpoint draft, String path) {
    if (draft.options() == null || draft.options().isEmpty()) {
      return;
    }
    List<EndpointOption> applicable = EndpointOption.getApplicableOptions(endpoint.getFeedSupport());
    if (!applicable.containsAll(draft.options())) {
      throw invalid(path + "options", "gt.connector.draft.allowed.values", names(applicable));
    }
    endpoint.setEndpointOptions(EnumSet.copyOf(draft.options()));
  }

  /** The fields of the response format. They are mandatory only when something is to be read from the response. */
  private static void setFormat(GenericConnectorEndpoint endpoint, Endpoint draft, String path) {
    boolean history = draft.feedSupport() == Feed.FS_HISTORY;
    boolean read = draft.fieldMappings() != null && !draft.fieldMappings().isEmpty();
    endpoint.setJsonDataStructure(draft.jsonDataStructure());
    endpoint.setJsonDataPath(blankToNull(draft.jsonDataPath()));
    endpoint.setJsonColumnNamesPath(blankToNull(draft.jsonColumnNamesPath()));
    endpoint.setJsonStatusPath(blankToNull(draft.jsonStatusPath()));
    endpoint.setJsonStatusOkValue(draft.jsonStatusOkValue());
    endpoint.setCsvDelimiter(draft.csvDelimiter());
    if (draft.csvSkipHeaderLines() != null) {
      endpoint.setCsvSkipHeaderLines((byte) range(draft.csvSkipHeaderLines(), 0, 100, path + "csvSkipHeaderLines"));
    }
    endpoint.setHtmlExtractMode(draft.htmlExtractMode());
    endpoint.setHtmlCssSelector(cssSelector(draft.htmlCssSelector(), path + "htmlCssSelector"));
    endpoint.setHtmlTextCleanup(regex(draft.htmlTextCleanup(), path + "htmlTextCleanup"));
    endpoint.setHtmlExtractRegex(regex(draft.htmlExtractRegex(), path + "htmlExtractRegex"));
    endpoint.setHtmlSplitDelimiter(regex(draft.htmlSplitDelimiter(), path + "htmlSplitDelimiter"));
    if (history && draft.responseFormat() == ResponseFormatType.HTML) {
      throw invalid(path + "responseFormat", "gt.connector.draft.history.html");
    }
    if (history && draft.jsonDataStructure() == JsonDataStructure.SINGLE_OBJECT) {
      throw invalid(path + "jsonDataStructure", "gt.connector.draft.single.object");
    }
    if (read && draft.responseFormat() == ResponseFormatType.JSON) {
      require(draft.jsonDataStructure(), path + "jsonDataStructure");
      if (draft.jsonDataStructure() == JsonDataStructure.COLUMN_ROW_ARRAYS) {
        require(endpoint.getJsonColumnNamesPath(), path + "jsonColumnNamesPath");
      }
    } else if (read && draft.responseFormat() == ResponseFormatType.HTML) {
      require(draft.htmlExtractMode(), path + "htmlExtractMode");
      if (draft.htmlExtractMode() != HtmlExtractMode.MULTI_SELECTOR) {
        require(endpoint.getHtmlCssSelector(), path + "htmlCssSelector");
      }
      if (draft.htmlExtractMode() == HtmlExtractMode.REGEX_GROUPS) {
        require(endpoint.getHtmlExtractRegex(), path + "htmlExtractRegex");
      }
    }
  }

  // ------------------------------------------------ Field mappings -----------------------------------------

  private List<GenericConnectorFieldMapping> fieldMappings(GenericConnectorEndpoint endpoint, Endpoint draft,
      String path) {
    List<GenericConnectorFieldMapping> mappings = new ArrayList<>();
    List<FieldMapping> drafts = draft.fieldMappings() == null ? List.of() : draft.fieldMappings();
    if (drafts.size() > MAX_FIELD_MAPPINGS) {
      throw invalid(path + "fieldMappings", "gt.connector.field.mapping.too.many", MAX_FIELD_MAPPINGS);
    }
    List<String> allowed = new ArrayList<>(draft.feedSupport() == Feed.FS_HISTORY ? HISTORY_FIELDS : INTRA_FIELDS);
    if (draft.feedSupport() == Feed.FS_INTRA && draft.responseFormat() == ResponseFormatType.JSON) {
      allowed.add("timestamp");
    }
    Set<String> targets = new HashSet<>();
    for (int i = 0; i < drafts.size(); i++) {
      String mappingPath = path + "fieldMappings[" + i + "]";
      FieldMapping mapping = require(drafts.get(i), mappingPath);
      if (!allowed.contains(require(mapping.targetField(), mappingPath + ".targetField"))) {
        throw invalid(mappingPath + ".targetField", "gt.connector.draft.allowed.values", String.join(", ", allowed));
      }
      if (!targets.add(mapping.targetField())) {
        throw invalid(mappingPath + ".targetField", "gt.connector.draft.duplicate.target");
      }
      GenericConnectorFieldMapping entity = fieldMapping(endpoint, mapping, mappingPath + ".");
      checkConstraints(entity, mappingPath + ".");
      mappings.add(entity);
    }
    if (!mappings.isEmpty()) {
      for (String target : allowed) {
        if (MANDATORY_FIELDS.contains(target) && !targets.contains(target)) {
          throw invalid(path + "fieldMappings", "gt.connector.draft.target.missing", target);
        }
      }
    }
    return mappings;
  }

  private static GenericConnectorFieldMapping fieldMapping(GenericConnectorEndpoint endpoint, FieldMapping draft,
      String path) {
    GenericConnectorFieldMapping mapping = new GenericConnectorFieldMapping();
    mapping.setEndpoint(endpoint);
    mapping.setTargetField(draft.targetField());
    mapping.setRequired(draft.required() == null ? MANDATORY_FIELDS.contains(draft.targetField()) : draft.required());
    boolean html = endpoint.getResponseFormat() == ResponseFormatType.HTML;
    HtmlExtractMode mode = html ? endpoint.getHtmlExtractMode() : null;
    boolean byPosition = endpoint.getResponseFormat() == ResponseFormatType.CSV
        || mode == HtmlExtractMode.SPLIT_POSITIONS;
    if (byPosition) {
      mapping.setCsvColumnIndex((short) range(require(draft.csvColumnIndex(), path + "csvColumnIndex"), 0,
          Short.MAX_VALUE, path + "csvColumnIndex"));
      mapping.setSourceExpression(isBlank(draft.source()) ? draft.targetField() : draft.source());
    } else {
      mapping.setSourceExpression(require(blankToNull(draft.source()), path + "source"));
      if (mode == HtmlExtractMode.REGEX_GROUPS && !draft.source().matches("\\d{1,2}")) {
        throw invalid(path + "source", "gt.connector.draft.number.range", 0, 99);
      }
      if (mode == HtmlExtractMode.MULTI_SELECTOR) {
        cssSelector(draft.source(), path + "source");
      }
    }
    mapping.setDividerExpression(blankToNull(draft.dividerExpression()));
    if (mapping.getDividerExpression() != null && !isPositiveNumber(mapping.getDividerExpression())) {
      throw invalid(path + "dividerExpression", "gt.connector.draft.divider");
    }
    return mapping;
  }

  private static boolean isPositiveNumber(String text) {
    try {
      double value = Double.parseDouble(text);
      return Double.isFinite(value) && value > 0;
    } catch (NumberFormatException _) {
      return false;
    }
  }

  // ------------------------------------------------ Addresses ----------------------------------------------

  private static void checkPlaceholders(GenericConnectorDef def, GenericConnectorEndpoint endpoint, String path) {
    Set<String> allowed = new HashSet<>(DATE_PLACEHOLDERS);
    allowed.add("ticker");
    if (InstrumentType.CURRENCY.name().equals(endpoint.getInstrumentType())) {
      allowed.addAll(Set.of("fromCurrency", "toCurrency"));
    }
    if (endpoint.getMaxDataPoints() != null) {
      allowed.add("limit");
    }
    Matcher matcher = PLACEHOLDER.matcher(endpoint.getUrlTemplate());
    while (matcher.find()) {
      String name = matcher.group(1);
      if ("apiKey".equals(name) && !def.isNeedsApiKey()) {
        throw invalid(path + "urlTemplate", "gt.connector.draft.api.key.not.needed");
      }
      if (!"apiKey".equals(name) && !allowed.contains(name)) {
        throw invalid(path + "urlTemplate", "gt.connector.draft.url.placeholder", name);
      }
    }
  }

  /**
   * Every endpoint uses the host of the domain URL. The domain URL may be a mere scheme when the endpoints really use
   * different hosts; an API key then has no host it belongs to, so that combination is refused.
   */
  private static void checkHosts(GenericConnectorDef def) {
    String domainHost = null;
    if (!SCHEME_ONLY.matcher(def.getDomainUrl()).matches()) {
      domainHost = authority(def.getDomainUrl(), "domainUrl");
    } else if (def.isNeedsApiKey()) {
      throw invalid("domainUrl", "gt.connector.draft.domain.host.missing");
    }
    Set<String> hosts = new HashSet<>();
    for (int i = 0; i < def.getEndpoints().size(); i++) {
      String path = "endpoints[" + i + "].urlTemplate";
      String url = def.getDomainUrl() + def.getEndpoints().get(i).getUrlTemplate();
      String host = authority(PLACEHOLDER.matcher(url).replaceAll("1"), path);
      // The host must be fixed, not depend on what is entered at an instrument
      if (!host.equals(authority(PLACEHOLDER.matcher(url).replaceAll("2"), path))
          || domainHost != null && !domainHost.equals(host)) {
        throw invalid(path, "gt.connector.draft.url.other.host");
      }
      hosts.add(host);
    }
    if (domainHost == null && hosts.size() == 1) {
      throw invalid("domainUrl", "gt.connector.draft.domain.host.missing");
    }
  }

  /** Host and port of a URL. */
  private static String authority(String url, String path) {
    try {
      URI uri = URI.create(url);
      String scheme = String.valueOf(uri.getScheme()).toLowerCase(Locale.ROOT);
      if (Set.of("http", "https").contains(scheme) && uri.getHost() != null && uri.getRawUserInfo() == null) {
        return uri.getRawAuthority().toLowerCase(Locale.ROOT);
      }
    } catch (IllegalArgumentException _) {
      // Same answer as for a URL without a host
    }
    throw invalid(path, "gt.connector.draft.url.invalid");
  }

  // ------------------------------------------------ Common rules -------------------------------------------

  /** The lengths of the columns, which the entities declare. */
  private void checkConstraints(Object entity, String path) {
    for (ConstraintViolation<Object> violation : validator.validate(entity)) {
      String property = violation.getPropertyPath().toString();
      String field = path + DRAFT_NAMES.getOrDefault(property, property);
      Object max = violation.getConstraintDescriptor().getAttributes().get("max");
      if (violation.getInvalidValue() == null || max == null) {
        throw invalid(field, "gt.connector.draft.required");
      }
      throw invalid(field, "gt.connector.draft.max.length", max);
    }
  }

  private static String regex(String expression, String path) {
    if (isBlank(expression)) {
      return null;
    }
    try {
      return Pattern.compile(expression).pattern();
    } catch (PatternSyntaxException _) {
      throw invalid(path, "gt.connector.draft.regex");
    }
  }

  private static String cssSelector(String selector, String path) {
    if (isBlank(selector)) {
      return null;
    }
    try {
      QueryParser.parse(selector);
      return selector;
    } catch (IllegalArgumentException | IllegalStateException _) {
      throw invalid(path, "gt.connector.draft.css.selector");
    }
  }

  private static short positiveShort(Integer value, String path) {
    return (short) range(require(value, path), 1, Short.MAX_VALUE, path);
  }

  private static int range(int value, int min, int max, String path) {
    if (value < min || value > max) {
      throw invalid(path, "gt.connector.draft.number.range", String.valueOf(min), String.valueOf(max));
    }
    return value;
  }

  private static <T> T require(T value, String path) {
    if (value == null || value instanceof String text && text.isBlank()) {
      throw invalid(path, "gt.connector.draft.required");
    }
    return value;
  }

  private static void checkNoNull(List<?> values, String path) {
    for (int i = 0; i < values.size(); i++) {
      require(values.get(i), path + "[" + i + "]");
    }
  }

  private static String names(List<? extends Enum<?>> values) {
    return values.stream().map(Enum::name).collect(Collectors.joining(", "));
  }

  private static boolean isBlank(String text) {
    return text == null || text.isBlank();
  }

  private static String blankToNull(String text) {
    return isBlank(text) ? null : text;
  }
}
