package grafioschtrader.connector.instrument.generic;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.URLEncoder;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.core.context.SecurityContextHolder;

import com.fasterxml.jackson.annotation.JsonIgnore;

import grafiosch.entities.User;
import grafioschtrader.GlobalConstants;
import grafioschtrader.common.GuardedText;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.connector.instrument.FeedConnectorHelper;
import grafioschtrader.dto.SecurityBaseDataDto;
import grafioschtrader.dto.TokenConfig;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.entities.GenericConnectorEndpoint;
import grafioschtrader.entities.GenericConnectorFieldMapping;
import grafioschtrader.entities.GenericConnectorHttpHeader;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.types.DateFormatType;
import grafioschtrader.types.EndpointOption;
import grafioschtrader.types.HtmlExtractMode;
import grafioschtrader.types.JsonDataStructure;
import grafioschtrader.types.NumberFormatType;
import grafioschtrader.types.RateLimitType;
import grafioschtrader.types.ResponseFormatType;
import grafioschtrader.types.TickerBuildStrategy;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * A feed connector that is configured entirely from a GenericConnectorDef database entity rather than from code.
 * Supports JSON, CSV, and HTML (JSoup) response formats for both historical and intraday data, for securities and
 * currency pairs. Not a Spring @Component; instances are created dynamically by GenericFeedConnectorFactory.
 */
public class GenericFeedConnector extends BaseFeedConnector {

  private static final Logger log = LoggerFactory.getLogger(GenericFeedConnector.class);
  private static final ObjectMapper objectMapper = new ObjectMapper();
  private static final int TEST_ROWS_PER_END = 100;
  private static final List<String> DATE_PLACEHOLDERS = List.of("{fromDate}", "{toDate}", "{fromUnix}", "{toUnix}",
      "{fromUnixMs}", "{toUnixMs}", "{fromDay}", "{fromMonth}", "{fromYear}", "{toDay}", "{toMonth}", "{toYear}");

  private final GenericConnectorDef connectorDef;
  private final Bucket rateLimitBucket;
  private final Semaphore rateLimitSemaphore;
  private final GenericConnectorHttp http;
  private String apiKey;

  /** Parsed from YAML in constructor; null when no auto-token is configured. */
  private final TokenConfig tokenConfig;
  private String cachedSid;
  private Instant tokenExpiresAt;
  private final Object tokenLock = new Object();

  public GenericFeedConnector(GenericConnectorDef connectorDef, String apiKey) {
    this(connectorDef, apiKey, GenericConnectorHttp.publicAddressesOnly());
  }

  /**
   * Creates a connector with its own way of sending requests, so that a test can answer them with a local server.
   */
  public GenericFeedConnector(GenericConnectorDef connectorDef, String apiKey, GenericConnectorHttp http) {
    super(buildSupportedFeed(connectorDef), connectorDef.getShortId(), connectorDef.getReadableName(),
        connectorDef.getRegexUrlPattern(), buildUrlCheckSet(connectorDef));
    this.connectorDef = connectorDef;
    this.apiKey = apiKey;
    this.http = http;
    this.rateLimitBucket = buildBucket(connectorDef);
    this.rateLimitSemaphore = buildSemaphore(connectorDef);
    this.tokenConfig = parseTokenConfig(connectorDef.getTokenConfigYaml());
    parseSupportedCategories(connectorDef.getSupportedCategories());
    parseGeoRestrictions(connectorDef.getGeoRestrictions());
  }

  private void parseSupportedCategories(String categories) {
    if (categories == null || categories.isBlank()) {
      return;
    }
    for (String name : categories.split(",")) {
      supportedAssetclassCategories.add(AssetclassCategory.valueOf(name.trim()));
    }
  }

  private static TokenConfig parseTokenConfig(String yaml) {
    if (yaml == null || yaml.isBlank()) {
      return null;
    }
    try {
      grafioschtrader.service.YamlConfigurationValidation
          .requireValid(grafioschtrader.service.YamlConfigurationValidation.Format.TOKENS, yaml, "token.config.yaml");
      return new YAMLMapper().readValue(yaml, TokenConfig.class);
    } catch (Exception e) {
      log.error("Invalid token configuration YAML");
      return null;
    }
  }

  @Override
  public boolean isActivated() {
    if (!connectorDef.isActivated()) {
      return false;
    }
    // Auto-token connectors don't need a static API key
    if (connectorDef.hasAutoToken()) {
      return true;
    }
    if (connectorDef.isNeedsApiKey() && (apiKey == null || apiKey.isBlank())) {
      return false;
    }
    return true;
  }

  @Override
  public boolean isGtNetSendAllowed() {
    return connectorDef.isGtNetSendAllowed();
  }

  /**
   * Refuses a request for an instrument that shares prices although the connector does not allow it. Saving such an
   * instrument is already rejected; this keeps a flag set in any other way from publishing the prices.
   */
  private void checkGtNetSend(Securitycurrency<?> securitycurrency) {
    if (!isGtNetSendAllowed()
        && (securitycurrency.isGtNetHistoricalSend() || securitycurrency.isGtNetLastpriceSend())) {
      throw new IllegalArgumentException(getShortID() + ": prices must not be sent over GTNet");
    }
  }

  @Override
  public boolean needHistoricalGapFiller(Security security) {
    return connectorDef.isNeedHistoryGapFiller();
  }

  @JsonIgnore
  @Override
  public int getIntradayDelayedSeconds() {
    return connectorDef.getIntradayDelaySeconds();
  }

  @Override
  public Description getDescription() {
    Description description = new Description();
    if (connectorDef.getDescriptionNLS() == null) {
      return description;
    }
    String language;
    try {
      language = ((User) SecurityContextHolder.getContext().getAuthentication().getDetails()).getLanguage().getKey();
    } catch (Exception e) {
      language = "en";
    }
    String text = connectorDef.getDescriptionNLS().getText(language);
    if (text == null) {
      text = connectorDef.getDescriptionNLS().getText("en");
    }
    if (text == null) {
      return description;
    }
    boolean intraOn = true;
    boolean historicalOn = true;
    try (BufferedReader br = new BufferedReader(new StringReader(text))) {
      String line;
      while ((line = br.readLine()) != null) {
        if (line.trim().equalsIgnoreCase("[historical]")) {
          historicalOn = true;
          intraOn = false;
        } else if (line.trim().equalsIgnoreCase("[intra]")) {
          historicalOn = false;
          intraOn = true;
        } else {
          if (historicalOn) {
            description.historicalDescription += line;
          }
          if (intraOn) {
            description.intraDescription += line;
          }
        }
      }
    } catch (Exception e) {
      log.warn("Error parsing description for generic connector {}", connectorDef.getShortId());
    }
    return description;
  }

  @Override
  public String hideApiKeyForError(String url) {
    if (apiKey != null && !apiKey.isBlank()) {
      return url.replace(apiKey, "???");
    }
    return url;
  }

  @Override
  public EnumSet<DownloadLink> isDownloadLinkCreatedLazy() {
    if (connectorDef.isNeedsApiKey() || connectorDef.hasAutoToken()) {
      EnumSet<DownloadLink> set = EnumSet.noneOf(DownloadLink.class);
      if (findEndpoint("FS_HISTORY", "SECURITY") != null || findEndpoint("FS_HISTORY", "CURRENCY") != null) {
        set.add(DownloadLink.DL_HISTORY_FORCE_BACKEND);
      }
      if (findEndpoint("FS_INTRA", "SECURITY") != null || findEndpoint("FS_INTRA", "CURRENCY") != null) {
        set.add(DownloadLink.DL_INTRA_FORCE_BACKEND);
      }
      return set;
    }
    return EnumSet.noneOf(DownloadLink.class);
  }

  @Override
  public String getContentOfPageRequest(String httpPageUrl) {
    try {
      return httpGet(httpPageUrl, null);
    } catch (Exception e) {
      return "Failure!";
    }
  }

  // ======================== URL Extension Derivation ========================

  /**
   * Derives the URL extension of a security for the security lookup from the rule of the matching security endpoint
   * ({@link GenericUrlExtensionTemplate}). When the endpoint writes its ticker in capitals, so does the result, because
   * the lookup checks the extension against the URL pattern before {@link #buildTicker} would capitalise it.
   *
   * @return the extension, or empty when the endpoint is missing, has no rule or a value of the rule is missing
   */
  @Override
  public Optional<String> deriveUrlExtension(SecurityBaseDataDto baseData, FeedSupport feedSupport) {
    GenericConnectorEndpoint endpoint = findEndpoint(feedSupport.name(), "SECURITY");
    if (endpoint == null || endpoint.getUrlExtensionTemplate() == null) {
      return Optional.empty();
    }
    if (isCashCh()) {
      return CashCh.deriveListingKey(endpoint.getUrlExtensionTemplate(), baseData);
    }
    return GenericUrlExtensionTemplate.apply(endpoint.getUrlExtensionTemplate(), baseData)
        .map(extension -> endpoint.isTickerUppercase() ? extension.toUpperCase(Locale.ROOT) : extension);
  }

  // ======================== Historical Data ========================

  @Override
  public List<Historyquote> getEodSecurityHistory(Security security, LocalDate from, LocalDate to) throws Exception {
    GenericConnectorEndpoint endpoint = findEndpoint("FS_HISTORY", "SECURITY");
    if (endpoint == null) {
      throw new UnsupportedOperationException("No FS_HISTORY+SECURITY endpoint configured for " + getShortID());
    }
    checkGtNetSend(security);
    String ticker = buildTicker(endpoint, security.getUrlHistoryExtend(), null);
    if (isCashCh()) {
      CashCh.checkRequest(ticker, security);
    }
    return fetchHistory(endpoint, ticker, from, to, security, null);
  }

  @Override
  public List<Historyquote> getEodCurrencyHistory(Currencypair currencyPair, LocalDate from, LocalDate to)
      throws Exception {
    GenericConnectorEndpoint endpoint = findEndpoint("FS_HISTORY", "CURRENCY");
    if (endpoint == null) {
      throw new UnsupportedOperationException("No FS_HISTORY+CURRENCY endpoint configured for " + getShortID());
    }
    checkGtNetSend(currencyPair);
    String ticker = buildTicker(endpoint, currencyPair.getUrlHistoryExtend(), currencyPair);
    return fetchHistory(endpoint, ticker, from, to, null, currencyPair);
  }

  @Override
  public String getSecurityHistoricalDownloadLink(Security security) {
    GenericConnectorEndpoint endpoint = findEndpoint("FS_HISTORY", "SECURITY");
    if (endpoint == null) {
      return null;
    }
    String ticker = buildTicker(endpoint, security.getUrlHistoryExtend(), null);
    return buildUrl(endpoint, ticker, LocalDate.now(), LocalDate.now(), null);
  }

  @Override
  public String getCurrencypairHistoricalDownloadLink(Currencypair currencypair) {
    GenericConnectorEndpoint endpoint = findEndpoint("FS_HISTORY", "CURRENCY");
    if (endpoint == null) {
      return null;
    }
    String ticker = buildTicker(endpoint, currencypair.getUrlHistoryExtend(), currencypair);
    return buildUrl(endpoint, ticker, LocalDate.now(), LocalDate.now(), currencypair);
  }

  // ======================== Intraday Data ========================

  @Override
  public void updateSecurityLastPrice(Security security) throws Exception {
    GenericConnectorEndpoint endpoint = findEndpoint("FS_INTRA", "SECURITY");
    if (endpoint == null) {
      throw new UnsupportedOperationException("No FS_INTRA+SECURITY endpoint configured for " + getShortID());
    }
    checkGtNetSend(security);
    String ticker = buildTicker(endpoint, security.getUrlIntraExtend(), null);
    if (isCashCh()) {
      CashCh.checkRequest(ticker, security);
    }
    IntradayQuote quote = fetchIntraday(endpoint, ticker, security, null);
    applyMinorUnitDivider(security, quote.values());
    applyIntradayValues(security, quote);
  }

  /**
   * Converts intraday price values from a minor currency unit (pence, cents) to the security's major currency when this
   * connector has the divider enabled, mirroring the conversion of the historical data path. Only price fields are
   * divided; volume and change percentage are unit-independent.
   */
  private void applyMinorUnitDivider(Security security, Map<String, Double> values) {
    if (connectorDef.isGbxDividerEnabled()) {
      double divider = FeedConnectorHelper.getMinorUnitDivider(security);
      if (divider != 1.0) {
        for (String key : new String[] { "last", "open", "high", "low", "prevClose" }) {
          values.computeIfPresent(key, (_, value) -> value / divider);
        }
      }
    }
  }

  @Override
  public void updateCurrencyPairLastPrice(Currencypair currencyPair) throws Exception {
    GenericConnectorEndpoint endpoint = findEndpoint("FS_INTRA", "CURRENCY");
    if (endpoint == null) {
      throw new UnsupportedOperationException("No FS_INTRA+CURRENCY endpoint configured for " + getShortID());
    }
    checkGtNetSend(currencyPair);
    String ticker = buildTicker(endpoint, currencyPair.getUrlIntraExtend(), currencyPair);
    applyIntradayValues(currencyPair, fetchIntraday(endpoint, ticker, null, currencyPair));
  }

  @Override
  public String getSecurityIntradayDownloadLink(Security security) {
    GenericConnectorEndpoint endpoint = findEndpoint("FS_INTRA", "SECURITY");
    if (endpoint == null) {
      return null;
    }
    String ticker = buildTicker(endpoint, security.getUrlIntraExtend(), null);
    LocalDate now = needsDatePlaceholders(endpoint) ? LocalDate.now() : null;
    return buildUrl(endpoint, ticker, now, now, null);
  }

  @Override
  public String getCurrencypairIntradayDownloadLink(Currencypair currencypair) {
    GenericConnectorEndpoint endpoint = findEndpoint("FS_INTRA", "CURRENCY");
    if (endpoint == null) {
      return null;
    }
    String ticker = buildTicker(endpoint, currencypair.getUrlIntraExtend(), currencypair);
    LocalDate now = needsDatePlaceholders(endpoint) ? LocalDate.now() : null;
    return buildUrl(endpoint, ticker, now, now, currencypair);
  }

  // ======================== Core Fetch Logic ========================

  private List<Historyquote> fetchHistory(GenericConnectorEndpoint endpoint, String ticker, LocalDate from,
      LocalDate to, Security security, Currencypair currencyPair) throws Exception {
    if (endpoint.getMaxDataPoints() == null) {
      return fetchSingleHistory(endpoint, ticker, from, to, security, currencyPair);
    }
    List<Historyquote> allQuotes = new ArrayList<>();
    LocalDate currentFrom = from;
    for (int i = 0; i < 100; i++) {
      List<Historyquote> batch = fetchSingleHistory(endpoint, ticker, currentFrom, to, security, currencyPair);
      if (batch.isEmpty()) {
        break;
      }
      allQuotes.addAll(batch);
      LocalDate lastDate = batch.get(batch.size() - 1).getDate();
      if (!lastDate.isBefore(to)) {
        break;
      }
      currentFrom = lastDate.plusDays(1);
      log.info("Chunked fetch {}: batch {} returned {} rows, last date {}. Next from: {}", getShortID(), i + 1,
          batch.size(), lastDate, currentFrom);
    }
    return allQuotes;
  }

  private List<Historyquote> fetchSingleHistory(GenericConnectorEndpoint endpoint, String ticker, LocalDate from,
      LocalDate to, Security security, Currencypair currencyPair) throws Exception {
    String url = buildUrl(endpoint, ticker, from, to, currencyPair);
    acquireRateLimit();
    try {
      String body = httpGet(url, endpoint);
      return usableHistory(endpoint, parseHistoryResponse(endpoint, body, ticker, security, from, to).quotes(),
          security);
    } finally {
      releaseRateLimit();
    }
  }

  /**
   * Turns the delivered rows into those that are stored: without the running trading day of cash.ch, weekends and
   * repeated dates as the endpoint asks for, and in the major currency unit.
   *
   * @param quotes   the delivered rows; the prices of the returned rows are converted in place
   * @param security the security whose exchange decides on the minor unit, null for a currency pair
   */
  private List<Historyquote> usableHistory(GenericConnectorEndpoint endpoint, List<Historyquote> quotes,
      Security security) {
    List<Historyquote> usable = new ArrayList<>(quotes);
    if (isCashCh()) {
      ZonedDateTime now = ZonedDateTime.now();
      usable.removeIf(hq -> CashCh.isRunningTradingDay(hq.getDate(), security, now));
    }
    if (endpoint.getEndpointOptions().contains(EndpointOption.SKIP_WEEKEND_DATA)) {
      usable.removeIf(hq -> {
        DayOfWeek dow = hq.getDate().getDayOfWeek();
        return dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY;
      });
    }
    if (endpoint.getEndpointOptions().contains(EndpointOption.REMOVE_DUPLICATE_DATES)) {
      Set<LocalDate> seenDates = new HashSet<>();
      usable.removeIf(hq -> !seenDates.add(hq.getDate()));
    }
    double divider = security != null && connectorDef.isGbxDividerEnabled()
        ? FeedConnectorHelper.getMinorUnitDivider(security)
        : 1.0;
    if (divider != 1.0) {
      for (Historyquote hq : usable) {
        hq.setClose(hq.getClose() / divider);
        // A provider may deliver closing prices only
        hq.setOpen(hq.getOpen() == null ? null : hq.getOpen() / divider);
        hq.setHigh(hq.getHigh() == null ? null : hq.getHigh() / divider);
        hq.setLow(hq.getLow() == null ? null : hq.getLow() / divider);
      }
    }
    return usable;
  }

  private IntradayQuote fetchIntraday(GenericConnectorEndpoint endpoint, String ticker, Security security,
      Currencypair currencyPair) throws Exception {
    LocalDate from = null;
    LocalDate to = null;
    if (needsDatePlaceholders(endpoint)) {
      from = LocalDate.now();
      to = LocalDate.now();
    }
    String url = buildUrl(endpoint, ticker, from, to, currencyPair);
    acquireRateLimit();
    try {
      String body = httpGet(url, endpoint);
      return parseIntradayResponse(endpoint, body, ticker, security);
    } finally {
      releaseRateLimit();
    }
  }

  // ======================== URL Building ========================

  private String buildUrl(GenericConnectorEndpoint endpoint, String ticker, LocalDate from, LocalDate to,
      Currencypair currencyPair) {
    String template = endpoint.getUrlTemplate();

    template = template.replace("{ticker}", ticker != null ? ticker : "");

    if (apiKey != null) {
      template = template.replace("{apiKey}", apiKey);
    }

    if (from != null && to != null) {
      long fromUnix = from.atStartOfDay(ZoneId.systemDefault()).toEpochSecond();
      long toUnix = to.atStartOfDay(ZoneId.systemDefault()).toEpochSecond();

      // The pattern may describe a date with time in the response, which a date alone cannot be formatted with
      if (template.contains("{fromDate}")) {
        template = template.replace("{fromDate}", formatDate(endpoint, from, false));
      }
      if (template.contains("{toDate}")) {
        template = template.replace("{toDate}", formatDate(endpoint, to, true));
      }
      template = template.replace("{fromUnix}", String.valueOf(fromUnix));
      template = template.replace("{toUnix}", String.valueOf(toUnix));
      template = template.replace("{fromUnixMs}", String.valueOf(fromUnix * 1000));
      template = template.replace("{toUnixMs}", String.valueOf(toUnix * 1000));
      template = template.replace("{fromDay}", String.valueOf(from.getDayOfMonth()));
      template = template.replace("{fromMonth}", String.valueOf(from.getMonthValue()));
      template = template.replace("{fromYear}", String.valueOf(from.getYear()));
      template = template.replace("{toDay}", String.valueOf(to.getDayOfMonth()));
      template = template.replace("{toMonth}", String.valueOf(to.getMonthValue()));
      template = template.replace("{toYear}", String.valueOf(to.getYear()));
    }

    if (currencyPair != null) {
      template = template.replace("{fromCurrency}", currencyPair.getFromCurrency());
      template = template.replace("{toCurrency}", currencyPair.getToCurrency());
    }

    if (endpoint.getMaxDataPoints() != null) {
      template = template.replace("{limit}", String.valueOf(endpoint.getMaxDataPoints()));
    }

    return connectorDef.getDomainUrl() + template;
  }

  String buildTicker(GenericConnectorEndpoint endpoint, String urlExtend, Currencypair currencyPair) {
    String ticker;
    if (endpoint.getTickerBuildStrategy() == TickerBuildStrategy.CURRENCY_PAIR && currencyPair != null) {
      String sep = endpoint.getCurrencyPairSeparator() != null ? endpoint.getCurrencyPairSeparator() : "";
      String suffix = endpoint.getCurrencyPairSuffix() != null ? endpoint.getCurrencyPairSuffix() : "";
      ticker = currencyPair.getFromCurrency() + sep + currencyPair.getToCurrency() + suffix;
    } else {
      ticker = urlExtend != null ? urlExtend : "";
    }
    if (endpoint.isTickerUppercase()) {
      ticker = ticker.toUpperCase();
    }
    return ticker;
  }

  private String formatDate(GenericConnectorEndpoint endpoint, LocalDate date, boolean isEndOfDay) {
    DateFormatType dft = endpoint.getDateFormatType();
    switch (dft) {
    case UNIX_SECONDS:
      return isEndOfDay ? String.valueOf(date.atTime(23, 59, 59).atZone(ZoneId.systemDefault()).toEpochSecond())
          : String.valueOf(date.atStartOfDay(ZoneId.systemDefault()).toEpochSecond());
    case UNIX_MILLIS:
      return isEndOfDay
          ? String.valueOf(date.atTime(23, 59, 59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
          : String.valueOf(date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli());
    case PATTERN:
      return date.format(DateTimeFormatter.ofPattern(endpoint.getDateFormatPattern()));
    case ISO_DATE:
      return date.toString();
    case ISO_DATE_TIME:
      return isEndOfDay ? date.atTime(23, 59, 59).toString() : date.atStartOfDay().toString();
    default:
      return date.toString();
    }
  }

  // ======================== HTTP ========================

  private String httpGet(String url, GenericConnectorEndpoint endpoint) throws Exception {
    ensureTokenValid();
    HttpResponse<String> response = doHttpGet(url);
    if (response.statusCode() == 401 && tokenConfig != null) {
      log.info("Got 401 for {}, invalidating token and retrying", getShortID());
      synchronized (tokenLock) {
        this.apiKey = null;
        this.tokenExpiresAt = null;
      }
      ensureTokenValid();
      response = doHttpGet(url);
    }
    if (response.statusCode() != 200) {
      throw new RuntimeException("HTTP " + response.statusCode() + " for " + hideApiKeyForError(url));
    }
    return response.body();
  }

  private HttpResponse<String> doHttpGet(String url) throws Exception {
    HttpRequest request = buildHttpGetRequest(url);
    checkApiKeyDestination(request.uri());
    try {
      return http.send(HttpClient.Version.HTTP_2, newCookieManager(), request, apiKey);
    } catch (BodyTooLargeException | UnknownHostException | HttpTimeoutException e) {
      // Another protocol version does not change these
      throw e;
    } catch (IOException e) {
      log.warn("HTTP request failed for {}, retrying with HTTP/1.1: {}", getShortID(),
          hideApiKeyForError(String.valueOf(e.getMessage())));
      return http.send(HttpClient.Version.HTTP_1_1, newCookieManager(), request, apiKey);
    }
  }

  private static CookieManager newCookieManager() {
    return new CookieManager(null, CookiePolicy.ACCEPT_ALL);
  }

  /**
   * Refuses to send an API key to another host than the one of the domain URL. An administrator enters the key for that
   * domain, which cannot be changed afterwards, whereas the creator may still change an unused endpoint, whose URL
   * template can name another host.
   */
  private void checkApiKeyDestination(URI uri) {
    if (apiKey != null && tokenConfig == null
        && !GenericConnectorHttp.isSameHost(uri, createUri(connectorDef.getDomainUrl()))) {
      throw new AddressRefusedException(
          "A connector with an API key may only call the host of its domain URL, not " + uri.getHost());
    }
  }

  /**
   * Creates the URI of a request URL with the API key removed from a possible error. The URL carries the key, and the
   * message of the {@link IllegalArgumentException} of {@link URI#create(String)} repeats the whole URL. An identifier
   * that contains a character which is illegal in a path, an index symbol beginning with '^' for example, would
   * otherwise write the key into the log and into the message the user is shown.
   *
   * @param url the request URL, key already substituted
   * @return the URI of that URL
   */
  private URI createUri(String url) {
    try {
      return URI.create(url);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException(hideApiKeyForError(String.valueOf(e.getMessage())));
    }
  }

  private HttpRequest buildHttpGetRequest(String url) {
    HttpRequest.Builder requestBuilder = HttpRequest.newBuilder().uri(createUri(url))
        .header("User-Agent", GlobalConstants.USER_AGENT_HTTPCLIENT).header("Accept-Language", "en")
        .timeout(Duration.ofSeconds(30));

    if (connectorDef.getHttpHeaders() != null) {
      for (GenericConnectorHttpHeader header : connectorDef.getHttpHeaders()) {
        String value = header.getHeaderValue();
        if (apiKey != null) {
          value = value.replace("{apiKey}", apiKey);
        }
        // Replaces a default of the same name instead of sending both
        requestBuilder.setHeader(header.getHeaderName(), value);
      }
    }

    requestBuilder.GET();
    return requestBuilder.build();
  }

  // ======================== Auto-Token Lifecycle ========================

  /**
   * Ensures the API key (JWT) is valid when auto-token is configured. In classic mode (tokenConfig == null), this is a
   * no-op. Thread-safe: multiple concurrent requests share a single token.
   */
  private void ensureTokenValid() throws Exception {
    if (tokenConfig == null) {
      return;
    }
    synchronized (tokenLock) {
      if (apiKey != null && tokenExpiresAt != null && Instant.now().isBefore(tokenExpiresAt)) {
        return;
      }
      if (cachedSid != null && tokenConfig.getRefresh() != null) {
        try {
          refreshToken();
          return;
        } catch (Exception e) {
          log.warn("Token refresh failed for {}, falling back to full acquire: {}", getShortID(), e.getMessage());
          cachedSid = null;
        }
      }
      acquireToken();
    }
  }

  /**
   * Full seed + login flow: GET the seed page, extract a value via regex, POST it to the login URL, and parse the JWT
   * (and optional session ID) from the JSON response.
   */
  private void acquireToken() throws Exception {
    String seedOrigin = URI.create(tokenConfig.getSeed().getUrl()).resolve("/").toString();

    // Step 1: GET seed page
    HttpRequest seedRequest = HttpRequest.newBuilder().uri(URI.create(tokenConfig.getSeed().getUrl()))
        .header("User-Agent", GlobalConstants.USER_AGENT_HTTPCLIENT).timeout(Duration.ofSeconds(30)).GET().build();
    HttpResponse<String> seedResponse = sendTokenRequest(seedRequest);
    if (seedResponse.statusCode() != 200) {
      throw new RuntimeException("Seed page returned HTTP " + seedResponse.statusCode() + " for " + getShortID());
    }
    // Step 2: Extract seed value via regex (DOTALL so . matches newlines in multi-line content)
    String regex = tokenConfig.getSeed().getRegex();
    log.info("Auto-token seed regex for {}: [{}]", getShortID(), regex);
    Pattern pattern = Pattern.compile(regex, Pattern.DOTALL);
    Matcher matcher = pattern.matcher(seedResponse.body());
    if (!matcher.find()) {
      throw new RuntimeException("Seed regex [" + regex + "] did not match for " + getShortID());
    }
    String seedValue = matcher.group(1);

    // Step 3: POST login with seed value
    String processedSeedValue = seedValue;
    if (tokenConfig.getLogin().isBase64EncodeSeed()) {
      processedSeedValue = Base64.getEncoder().encodeToString(seedValue.getBytes(StandardCharsets.UTF_8));
    }
    String contentType = tokenConfig.getLogin().getContentType();
    String loginBody;
    if ("application/x-www-form-urlencoded".equals(contentType)) {
      // For form-encoded: URL-encode the seed value, then substitute into the body template
      String urlEncodedSeed = URLEncoder.encode(processedSeedValue, StandardCharsets.UTF_8);
      loginBody = tokenConfig.getLogin().getBody().replace("{seedValue}", urlEncodedSeed);
    } else {
      // For JSON: JSON-escape the seed value for safe embedding
      String escapedSeedValue = objectMapper.writeValueAsString(processedSeedValue);
      escapedSeedValue = escapedSeedValue.substring(1, escapedSeedValue.length() - 1);
      loginBody = tokenConfig.getLogin().getBody().replace("{seedValue}", escapedSeedValue);
    }
    HttpRequest loginRequest = HttpRequest.newBuilder().uri(URI.create(tokenConfig.getLogin().getUrl()))
        .header("User-Agent", GlobalConstants.USER_AGENT_HTTPCLIENT).header("Content-Type", contentType)
        .header("Accept", "application/json").header("Origin", seedOrigin)
        .header("Referer", tokenConfig.getSeed().getUrl()).timeout(Duration.ofSeconds(30))
        .POST(HttpRequest.BodyPublishers.ofString(loginBody)).build();
    HttpResponse<String> loginResponse = sendTokenRequest(loginRequest);
    if (loginResponse.statusCode() != 200 && loginResponse.statusCode() != 201) {
      log.error("Login POST failed for {}: HTTP {}, body: {}", getShortID(), loginResponse.statusCode(),
          loginResponse.body() != null ? loginResponse.body().substring(0, Math.min(loginResponse.body().length(), 500))
              : "null");
      throw new RuntimeException("Login returned HTTP " + loginResponse.statusCode() + " for " + getShortID());
    }

    // Step 4: Parse JWT and optional session ID
    JsonNode loginJson = objectMapper.readTree(loginResponse.body());
    JsonNode jwtNode = navigatePath(loginJson, tokenConfig.getLogin().getJwtPath());
    if (jwtNode == null || jwtNode.isNull()) {
      throw new RuntimeException(
          "JWT not found at path '" + tokenConfig.getLogin().getJwtPath() + "' for " + getShortID());
    }
    this.apiKey = jwtNode.asString();
    this.tokenExpiresAt = Instant.now().plusSeconds(tokenConfig.getTtlSeconds());

    if (tokenConfig.getLogin().getSessionPath() != null) {
      JsonNode sidNode = navigatePath(loginJson, tokenConfig.getLogin().getSessionPath());
      if (sidNode != null && !sidNode.isNull()) {
        this.cachedSid = sidNode.asString();
      }
    }
    log.info("Auto-token acquired for {} (ttl={}s, sid={})", getShortID(), tokenConfig.getTtlSeconds(),
        cachedSid != null);
  }

  /**
   * Refreshes the JWT using the cached session ID, without re-running the seed step.
   */
  private void refreshToken() throws Exception {
    TokenConfig.RefreshConfig rc = tokenConfig.getRefresh();
    HttpRequest refreshRequest = HttpRequest.newBuilder().uri(URI.create(rc.getUrl()))
        .header("User-Agent", GlobalConstants.USER_AGENT_HTTPCLIENT).header("Accept", "application/json")
        .header(rc.getSidHeader(), cachedSid).timeout(Duration.ofSeconds(30)).POST(HttpRequest.BodyPublishers.noBody())
        .build();
    HttpResponse<String> refreshResponse = sendTokenRequest(refreshRequest);
    if (refreshResponse.statusCode() != 200) {
      throw new RuntimeException("Token refresh returned HTTP " + refreshResponse.statusCode());
    }

    JsonNode refreshJson = objectMapper.readTree(refreshResponse.body());
    JsonNode jwtNode = navigatePath(refreshJson, tokenConfig.getLogin().getJwtPath());
    if (jwtNode == null || jwtNode.isNull()) {
      throw new RuntimeException("JWT not found in refresh response");
    }
    this.apiKey = jwtNode.asString();
    this.tokenExpiresAt = Instant.now().plusSeconds(tokenConfig.getTtlSeconds());
    log.debug("Auto-token refreshed for {} (ttl={}s)", getShortID(), tokenConfig.getTtlSeconds());
  }

  /** Uses HTTP/1.1, because the LSEG API drops HTTP/2 connections with EOF. */
  private HttpResponse<String> sendTokenRequest(HttpRequest request) throws IOException, InterruptedException {
    return http.send(HttpClient.Version.HTTP_1_1, null, request, cachedSid);
  }

  // ======================== Response Parsing ========================

  /** Rows with a readable date, and the number of rows that had none or lacked a required field. */
  private record ParsedHistory(List<Historyquote> quotes, int droppedRows) {
  }

  private ParsedHistory parseHistoryResponse(GenericConnectorEndpoint endpoint, String body, String ticker,
      Security security, LocalDate from, LocalDate to) throws Exception {
    ResponseFormatType format = endpoint.getResponseFormat();
    switch (format) {
    case JSON:
      return parseJsonHistory(endpoint, body, ticker, security, from, to);
    case CSV:
      return parseCsvHistory(endpoint, body);
    default:
      throw new UnsupportedOperationException("Response format " + format + " not supported for history");
    }
  }

  private record IntradayQuote(Map<String, Double> values, LocalDateTime timestamp) {
  }

  private boolean isCashCh() {
    return CashCh.SHORT_ID.equals(getShortID());
  }

  private IntradayQuote parseIntradayResponse(GenericConnectorEndpoint endpoint, String body, String ticker,
      Security security) throws Exception {
    ResponseFormatType format = endpoint.getResponseFormat();
    switch (format) {
    case JSON:
      return parseJsonIntraday(endpoint, body, ticker, security);
    case CSV:
      return complete(parseCsvIntraday(endpoint, body));
    case HTML:
      return complete(parseHtmlIntraday(endpoint, body));
    default:
      throw new UnsupportedOperationException("Response format " + format + " not supported for intraday");
    }
  }

  /** A response without a last price is an error of the provider or of the definition, not a quote. */
  private static IntradayQuote complete(Map<String, Double> values) {
    if (!values.containsKey("last")) {
      throw new IllegalArgumentException("Incomplete intraday quote");
    }
    return new IntradayQuote(values, null);
  }

  // ======================== JSON Parsing ========================

  private JsonNode readJson(GenericConnectorEndpoint endpoint, String body, String ticker, Security security,
      boolean history) {
    JsonNode root = objectMapper.readTree(body);
    if (isCashCh()) {
      CashCh.checkResponse(root, ticker, security, history);
    }
    if (endpoint.getJsonStatusPath() != null && endpoint.getJsonStatusOkValue() != null) {
      JsonNode status = navigatePath(root, endpoint.getJsonStatusPath());
      if (status == null || !endpoint.getJsonStatusOkValue().equals(status.asString())) {
        throw new IllegalArgumentException("Unexpected data provider status");
      }
    }
    return root;
  }

  private JsonNode jsonData(GenericConnectorEndpoint endpoint, JsonNode root) {
    JsonNode data = endpoint.getJsonDataPath() == null ? root : navigatePath(root, endpoint.getJsonDataPath());
    if (data == null || data.isNull()) {
      throw new IllegalArgumentException("Missing JSON data at " + endpoint.getJsonDataPath());
    }
    return data;
  }

  private ParsedHistory parseJsonHistory(GenericConnectorEndpoint endpoint, String body, String ticker,
      Security security, LocalDate from, LocalDate to) {
    JsonNode root = readJson(endpoint, body, ticker, security, true);
    JsonNode data = jsonData(endpoint, root);
    if (endpoint.getJsonDataStructure() == JsonDataStructure.PARALLEL_ARRAYS) {
      return parallelHistory(endpoint, data);
    }
    if (!data.isArray()) {
      throw new IllegalArgumentException("Expected JSON price array");
    }
    Map<String, Integer> columns = buildColumnIndex(root, endpoint);
    List<Historyquote> quotes = new ArrayList<>();
    int dropped = 0;
    Set<LocalDate> priceDates = isCashCh() ? new HashSet<>() : null;
    for (JsonNode row : data) {
      // Gettex includes non-trading days with a literal dash in CLOSE_PRC.
      if ("gettex".equals(getShortID()) && "-".equals(row.path("CLOSE_PRC").asString(""))) {
        continue;
      }
      Historyquote hq = new Historyquote();
      for (GenericConnectorFieldMapping mapping : endpoint.getFieldMappings()) {
        JsonNode value = fieldValue(endpoint, row, columns, mapping);
        setJsonHistoryField(hq, mapping, value, endpoint);
        if (isCashCh() && "date".equals(mapping.getTargetField())) {
          CashCh.checkDate(value.asString(), hq.getDate(), from, to);
        }
      }
      if (priceDates != null && (hq.getDate() == null || !priceDates.add(hq.getDate()) || hq.getClose() <= 0)) {
        throw new IllegalArgumentException("Missing or duplicate price date or invalid price");
      }
      if (hq.getDate() != null) {
        quotes.add(hq);
      } else {
        dropped++;
      }
    }
    return new ParsedHistory(quotes, dropped);
  }

  private ParsedHistory parallelHistory(GenericConnectorEndpoint endpoint, JsonNode data) {
    Map<String, JsonNode> arrays = new HashMap<>();
    int size = 0;
    for (GenericConnectorFieldMapping mapping : endpoint.getFieldMappings()) {
      JsonNode arr = navigatePath(data, mapping.getSourceExpression());
      if (arr != null && arr.isArray()) {
        arrays.put(mapping.getTargetField(), arr);
        size = Math.max(size, arr.size());
      } else if (mapping.isRequired()) {
        throw missingField(mapping);
      }
    }
    List<Historyquote> quotes = new ArrayList<>();
    int dropped = 0;
    for (int i = 0; i < size; i++) {
      Historyquote hq = new Historyquote();
      for (GenericConnectorFieldMapping mapping : endpoint.getFieldMappings()) {
        JsonNode arr = arrays.get(mapping.getTargetField());
        setJsonHistoryField(hq, mapping, arr == null ? null : arr.get(i), endpoint);
      }
      if (hq.getDate() != null) {
        quotes.add(hq);
      } else {
        dropped++;
      }
    }
    return new ParsedHistory(quotes, dropped);
  }

  private JsonNode fieldValue(GenericConnectorEndpoint endpoint, JsonNode row, Map<String, Integer> columns,
      GenericConnectorFieldMapping mapping) {
    if (endpoint.getJsonDataStructure() == JsonDataStructure.COLUMN_ROW_ARRAYS) {
      Integer index = columns.get(mapping.getSourceExpression());
      return index == null ? null : row.get(index);
    }
    return navigatePath(row, mapping.getSourceExpression());
  }

  private static IllegalArgumentException missingField(GenericConnectorFieldMapping mapping) {
    return new IllegalArgumentException("Missing or invalid JSON field: " + mapping.getSourceExpression());
  }

  private static String jsonValue(GenericConnectorFieldMapping mapping, JsonNode value) {
    String text = value == null || value.isNull() ? null : value.asString();
    if (text == null || text.isBlank()) {
      if (mapping.isRequired() || "timestamp".equals(mapping.getTargetField())) {
        throw missingField(mapping);
      }
      return null;
    }
    return text;
  }

  private void setJsonHistoryField(Historyquote quote, GenericConnectorFieldMapping mapping, JsonNode value,
      GenericConnectorEndpoint endpoint) {
    String text = jsonValue(mapping, value);
    if (text != null) {
      setHistoryField(quote, mapping, text, endpoint);
    }
  }

  private IntradayQuote parseJsonIntraday(GenericConnectorEndpoint endpoint, String body, String ticker,
      Security security) throws Exception {
    JsonNode root = readJson(endpoint, body, ticker, security, false);
    JsonNode data = jsonData(endpoint, root);
    boolean useLastBar = endpoint.getEndpointOptions().contains(EndpointOption.INTRADAY_USE_LAST_BAR);
    if (data.isArray() && data.isEmpty()) {
      throw new IllegalArgumentException("Empty quote list");
    }
    JsonNode row = data.isArray() ? data.get(useLastBar ? data.size() - 1 : 0) : data;
    Map<String, Integer> columns = buildColumnIndex(root, endpoint);
    Map<String, Double> values = new HashMap<>();
    LocalDateTime timestamp = null;
    for (GenericConnectorFieldMapping mapping : endpoint.getFieldMappings()) {
      String text = jsonValue(mapping, fieldValue(endpoint, row, columns, mapping));
      if (text == null) {
        continue;
      }
      if ("timestamp".equals(mapping.getTargetField())) {
        timestamp = OffsetDateTime.parse(text).withOffsetSameInstant(ZoneOffset.UTC).toLocalDateTime();
      } else {
        double val = parseNumber(text, endpoint.getNumberFormat());
        if (mapping.getDividerExpression() != null) {
          val /= Double.parseDouble(mapping.getDividerExpression());
        }
        if (!Double.isFinite(val)) {
          throw missingField(mapping);
        }
        values.put(mapping.getTargetField(), val);
      }
    }
    if (!values.containsKey("last") || isCashCh() && (values.get("last") <= 0 || timestamp == null)) {
      throw new IllegalArgumentException("Incomplete intraday quote");
    }
    if (isCashCh() && !values.containsKey("changePercentage")) {
      // Without a daily change the previous close of cash.ch can be the last price itself, e.g. for a NAV.
      values.remove("prevClose");
    }
    return new IntradayQuote(values, timestamp);
  }

  private Map<String, Integer> buildColumnIndex(JsonNode root, GenericConnectorEndpoint endpoint) {
    Map<String, Integer> colIndex = new HashMap<>();
    if (endpoint.getJsonColumnNamesPath() != null) {
      JsonNode colNamesNode = navigatePath(root, endpoint.getJsonColumnNamesPath());
      if (colNamesNode != null && colNamesNode.isArray()) {
        for (int i = 0; i < colNamesNode.size(); i++) {
          colIndex.put(colNamesNode.get(i).asString(), i);
        }
      }
    }
    return colIndex;
  }

  private JsonNode navigatePath(JsonNode node, String dotPath) {
    String[] parts = dotPath.split("\\.");
    for (String part : parts) {
      if (node == null) {
        return null;
      }
      try {
        int index = Integer.parseInt(part);
        node = node.get(index);
      } catch (NumberFormatException e) {
        node = node.get(part);
      }
    }
    return node;
  }

  // ======================== CSV Parsing ========================

  private ParsedHistory parseCsvHistory(GenericConnectorEndpoint endpoint, String body) {
    List<Historyquote> quotes = new ArrayList<>();
    int dropped = 0;
    String[] lines = body.split("\\r?\\n");
    int skip = endpoint.getCsvSkipHeaderLines() != null ? endpoint.getCsvSkipHeaderLines() : 1;
    String delimiter = resolveCsvDelimiter(endpoint);

    for (int i = skip; i < lines.length; i++) {
      String line = lines[i].trim();
      if (line.isEmpty()) {
        continue;
      }
      String[] columns = line.split(delimiter, -1);
      Historyquote hq = new Historyquote();
      boolean valid = true;
      for (GenericConnectorFieldMapping mapping : endpoint.getFieldMappings()) {
        int colIdx = mapping.getCsvColumnIndex() != null ? mapping.getCsvColumnIndex() : 0;
        boolean set = colIdx < columns.length
            && setHistoryField(hq, mapping, stripQuotes(columns[colIdx].trim()), endpoint);
        valid &= set || !mapping.isRequired();
      }
      if (valid && hq.getDate() != null) {
        quotes.add(hq);
      } else {
        dropped++;
      }
    }
    return new ParsedHistory(quotes, dropped);
  }

  private Map<String, Double> parseCsvIntraday(GenericConnectorEndpoint endpoint, String body) {
    String[] lines = body.split("\\r?\\n");
    int skip = endpoint.getCsvSkipHeaderLines() != null ? endpoint.getCsvSkipHeaderLines() : 1;
    String delimiter = resolveCsvDelimiter(endpoint);

    Map<String, Double> values = new HashMap<>();
    if (lines.length > skip) {
      String[] columns = lines[skip].trim().split(delimiter, -1);
      for (GenericConnectorFieldMapping mapping : endpoint.getFieldMappings()) {
        int colIdx = mapping.getCsvColumnIndex() != null ? mapping.getCsvColumnIndex() : 0;
        if (colIdx < columns.length && !"date".equals(mapping.getTargetField())
            && !"timestamp".equals(mapping.getTargetField())) {
          try {
            double val = parseNumber(stripQuotes(columns[colIdx].trim()), endpoint.getNumberFormat());
            if (mapping.getDividerExpression() != null) {
              val /= Double.parseDouble(mapping.getDividerExpression());
            }
            values.put(mapping.getTargetField(), val);
          } catch (Exception e) {
            log.debug("Failed to parse CSV intraday column {} for {}", colIdx, getShortID());
          }
        }
      }
    }
    return values;
  }

  private static String stripQuotes(String value) {
    if (value != null && value.length() >= 2 && value.charAt(0) == '"' && value.charAt(value.length() - 1) == '"') {
      return value.substring(1, value.length() - 1);
    }
    return value;
  }

  private String resolveCsvDelimiter(GenericConnectorEndpoint endpoint) {
    String delimiter = endpoint.getCsvDelimiter();
    if (delimiter == null) {
      return ",";
    }
    if ("\\t".equals(delimiter)) {
      return "\t";
    }
    return Pattern.quote(delimiter);
  }

  // ======================== HTML Parsing (JSoup) ========================

  private Map<String, Double> parseHtmlIntraday(GenericConnectorEndpoint endpoint, String body) throws Exception {
    Document doc = Jsoup.parse(body);
    HtmlExtractMode mode = endpoint.getHtmlExtractMode();

    switch (mode) {
    case REGEX_GROUPS:
      return parseHtmlRegexGroups(endpoint, doc);
    case SPLIT_POSITIONS:
      return parseHtmlSplitPositions(endpoint, doc);
    case MULTI_SELECTOR:
      return parseHtmlMultiSelector(endpoint, doc);
    default:
      throw new UnsupportedOperationException("HTML extract mode " + mode + " not supported");
    }
  }

  private static String cleanUp(String text, String regex) {
    return Pattern.compile(regex).matcher(GuardedText.untilInterrupted(text)).replaceAll("").trim();
  }

  private Map<String, Double> parseHtmlRegexGroups(GenericConnectorEndpoint endpoint, Document doc) {
    Element element = doc.select(endpoint.getHtmlCssSelector()).first();
    if (element == null) {
      throw new RuntimeException("CSS selector '" + endpoint.getHtmlCssSelector() + "' found no element");
    }
    String text = element.text();
    if (endpoint.getHtmlTextCleanup() != null) {
      text = cleanUp(text, endpoint.getHtmlTextCleanup());
    }

    Pattern pattern = Pattern.compile(endpoint.getHtmlExtractRegex());
    Matcher matcher = pattern.matcher(GuardedText.untilInterrupted(text));
    Map<String, Double> values = new HashMap<>();
    if (matcher.find()) {
      for (GenericConnectorFieldMapping mapping : endpoint.getFieldMappings()) {
        try {
          int groupIndex = Integer.parseInt(mapping.getSourceExpression());
          if (groupIndex <= matcher.groupCount()) {
            String rawValue = matcher.group(groupIndex);
            double val = parseNumber(rawValue, endpoint.getNumberFormat());
            if (mapping.getDividerExpression() != null) {
              val /= Double.parseDouble(mapping.getDividerExpression());
            }
            values.put(mapping.getTargetField(), val);
          }
        } catch (Exception e) {
          log.debug("Failed to extract field {} from group '{}': {}", mapping.getTargetField(),
              mapping.getSourceExpression(), e.getMessage());
        }
      }
    }
    return values;
  }

  private Map<String, Double> parseHtmlSplitPositions(GenericConnectorEndpoint endpoint, Document doc) {
    Element element = doc.select(endpoint.getHtmlCssSelector()).first();
    if (element == null) {
      throw new RuntimeException("CSS selector '" + endpoint.getHtmlCssSelector() + "' found no element");
    }
    String text = element.text();
    if (endpoint.getHtmlTextCleanup() != null) {
      text = cleanUp(text, endpoint.getHtmlTextCleanup());
    }

    String delimiter = endpoint.getHtmlSplitDelimiter() != null ? endpoint.getHtmlSplitDelimiter() : "\\s+";
    String[] parts = Pattern.compile(delimiter).split(GuardedText.untilInterrupted(text));
    Map<String, Double> values = new HashMap<>();
    for (GenericConnectorFieldMapping mapping : endpoint.getFieldMappings()) {
      int idx = mapping.getCsvColumnIndex() != null ? mapping.getCsvColumnIndex() : 0;
      if (idx < parts.length) {
        try {
          double val = parseNumber(parts[idx].trim(), endpoint.getNumberFormat());
          if (mapping.getDividerExpression() != null) {
            val /= Double.parseDouble(mapping.getDividerExpression());
          }
          values.put(mapping.getTargetField(), val);
        } catch (Exception e) {
          log.debug("Failed to parse HTML split position {} for {}", idx, getShortID());
        }
      }
    }
    return values;
  }

  private Map<String, Double> parseHtmlMultiSelector(GenericConnectorEndpoint endpoint, Document doc) {
    Map<String, Double> values = new HashMap<>();
    for (GenericConnectorFieldMapping mapping : endpoint.getFieldMappings()) {
      Element element = doc.select(mapping.getSourceExpression()).first();
      if (element != null) {
        String text = element.text();
        if (endpoint.getHtmlTextCleanup() != null) {
          text = cleanUp(text, endpoint.getHtmlTextCleanup());
        }
        try {
          double val = parseNumber(text, endpoint.getNumberFormat());
          if (mapping.getDividerExpression() != null) {
            val /= Double.parseDouble(mapping.getDividerExpression());
          }
          values.put(mapping.getTargetField(), val);
        } catch (Exception e) {
          log.debug("Failed to parse HTML multi-selector for {}: {}", mapping.getTargetField(), e.getMessage());
        }
      }
    }
    return values;
  }

  // ======================== Field Mapping ========================

  /**
   * Sets one field of a history row.
   *
   * @return false when the value is empty or cannot be read, which leaves the field as it is
   */
  private boolean setHistoryField(Historyquote hq, GenericConnectorFieldMapping mapping, String rawValue,
      GenericConnectorEndpoint endpoint) {
    if (rawValue == null || rawValue.isEmpty()) {
      return false;
    }
    String target = mapping.getTargetField();
    try {
      if ("date".equals(target)) {
        hq.setDate(parseDate(rawValue, endpoint));
        if (hq.getDate() == null) {
          throw missingField(mapping);
        }
      } else {
        double val = parseNumber(rawValue, endpoint.getNumberFormat());
        if (mapping.getDividerExpression() != null) {
          val /= Double.parseDouble(mapping.getDividerExpression());
        }
        if (!Double.isFinite(val)) {
          throw missingField(mapping);
        }
        switch (target) {
        case "open":
          hq.setOpen(val);
          break;
        case "high":
          hq.setHigh(val);
          break;
        case "low":
          hq.setLow(val);
          break;
        case "close":
          hq.setClose(val);
          break;
        case "volume":
          hq.setVolume((long) val);
          break;
        }
      }
      return true;
    } catch (Exception e) {
      if (endpoint.getResponseFormat() == ResponseFormatType.JSON && mapping.isRequired()) {
        throw new IllegalArgumentException("Invalid JSON field: " + mapping.getSourceExpression(), e);
      }
      log.debug("Failed to set history field '{}' from '{}': {}", target, rawValue, e.getMessage());
      return false;
    }
  }

  private void applyIntradayValues(Securitycurrency<?> instrument, IntradayQuote quote) {
    if (quote.timestamp() != null && instrument.getSQuoteTime() != null
        && quote.timestamp().toLocalDate().isBefore(instrument.getSQuoteTime().toLocalDate())) {
      throw new IllegalArgumentException("Older valuation day");
    }
    Map<String, Double> values = quote.values();
    if (isCashCh()) {
      clearDailyValues(instrument);
    }
    if (values.containsKey("last")) {
      instrument.setSLast(values.get("last"));
    }
    if (values.containsKey("open")) {
      instrument.setSOpen(values.get("open"));
    }
    if (values.containsKey("high")) {
      instrument.setSHigh(values.get("high"));
    }
    if (values.containsKey("low")) {
      instrument.setSLow(values.get("low"));
    }
    if (instrument instanceof Security security && values.containsKey("volume")) {
      security.setSVolume(values.get("volume").longValue());
    }
    if (values.containsKey("changePercentage")) {
      instrument.setSChangePercentage(values.get("changePercentage"));
    }
    if (values.containsKey("prevClose")) {
      instrument.setSPrevClose(values.get("prevClose"));
    }
    instrument.setIntradayTimes(LocalDateTime.now(), quote.timestamp());
  }

  /** cash.ch leaves out daily values it does not know. Those of an earlier day or connector must not remain. */
  private static void clearDailyValues(Securitycurrency<?> instrument) {
    instrument.setSOpen(null);
    instrument.setSHigh(null);
    instrument.setSLow(null);
    instrument.setSPrevClose(null);
    instrument.setSChangePercentage(null);
    if (instrument instanceof Security security) {
      security.setSVolume(null);
    }
  }

  // ======================== Date & Number Parsing ========================

  private LocalDate parseDate(String rawValue, GenericConnectorEndpoint endpoint) {
    DateFormatType dft = endpoint.getDateFormatType();
    try {
      switch (dft) {
      case UNIX_SECONDS:
        long epochSec = Long.parseLong(rawValue);
        return Instant.ofEpochSecond(epochSec).atZone(ZoneId.systemDefault()).toLocalDate();
      case UNIX_MILLIS:
        long epochMs = Long.parseLong(rawValue);
        return Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).toLocalDate();
      case PATTERN:
        return LocalDate.parse(rawValue, DateTimeFormatter.ofPattern(endpoint.getDateFormatPattern()));
      case ISO_DATE:
        return LocalDate.parse(rawValue);
      case ISO_DATE_TIME:
        return LocalDate.parse(rawValue.substring(0, Math.min(rawValue.length(), 10)));
      default:
        return null;
      }
    } catch (Exception e) {
      log.debug("Failed to parse date '{}' with format {}: {}", rawValue, dft, e.getMessage());
      return null;
    }
  }

  private double parseNumber(String rawValue, NumberFormatType numberFormat) throws ParseException {
    if (rawValue == null || rawValue.isBlank()) {
      return 0.0;
    }
    switch (numberFormat) {
    case GERMAN:
      return FeedConnectorHelper.parseDoubleGE(rawValue);
    case US:
      return FeedConnectorHelper.parseDoubleUS(rawValue);
    case SWISS:
      return FeedConnectorHelper.parseDoubleCH(rawValue);
    case PLAIN:
    default:
      return Double.parseDouble(rawValue.replace(",", "").trim());
    }
  }

  // ======================== Rate Limiting ========================

  private void acquireRateLimit() {
    if (rateLimitBucket != null) {
      waitForTokenOrGo(rateLimitBucket);
    }
    if (rateLimitSemaphore != null) {
      try {
        rateLimitSemaphore.acquire();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        // Going on would release a permit that was never acquired
        throw new IllegalStateException("Interrupted while waiting for a free request", e);
      }
    }
  }

  private void releaseRateLimit() {
    if (rateLimitSemaphore != null) {
      rateLimitSemaphore.release();
    }
  }

  // ======================== Endpoint Testing ========================

  /**
   * Tests a single endpoint by performing one HTTP request, parsing the response, and returning the result without any
   * side effects (no pagination, no EndpointOption post-processing, no marking endpoint as used). The caller is
   * responsible for building the ticker string (including CURRENCY_PAIR composition).
   *
   * @param feedSupport    "FS_HISTORY" or "FS_INTRA"
   * @param instrumentType "SECURITY" or "CURRENCY"
   * @param ticker         pre-built ticker string
   * @param fromDate       start date for FS_HISTORY (ignored for FS_INTRA)
   * @param toDate         end date for FS_HISTORY (ignored for FS_INTRA)
   * @return test result with request URL, HTTP status, raw response, parsed data, and timing
   */
  public GenericConnectorTestResult testEndpoint(String feedSupport, String instrumentType, String ticker,
      LocalDate fromDate, LocalDate toDate, String fromCurrency, String toCurrency) {
    long startTime = System.currentTimeMillis();
    GenericConnectorEndpoint endpoint = findEndpoint(feedSupport, instrumentType);
    if (endpoint == null) {
      return GenericConnectorTestResult.error(null, 0, null,
          "No endpoint found for " + feedSupport + " + " + instrumentType, System.currentTimeMillis() - startTime);
    }

    LocalDate from = null;
    LocalDate to = null;
    if ("FS_HISTORY".equals(feedSupport)) {
      from = fromDate != null ? fromDate : LocalDate.now();
      to = toDate != null ? toDate : LocalDate.now();
    } else if (needsDatePlaceholders(endpoint)) {
      from = LocalDate.now();
      to = LocalDate.now();
    }

    Currencypair currencyPair = null;
    if (fromCurrency != null && toCurrency != null) {
      currencyPair = new Currencypair();
      currencyPair.setFromCurrency(fromCurrency);
      currencyPair.setToCurrency(toCurrency);
    }

    EndpointProbe probe = probe(endpoint, ticker, from, to, null, currencyPair);
    String snippet = probe.body() != null && probe.body().length() > 5000 ? probe.body().substring(0, 5000)
        : probe.body();
    long duration = System.currentTimeMillis() - startTime;
    if (probe.failure() != null) {
      return GenericConnectorTestResult.error(probe.url(), probe.status(), snippet,
          probe.failure().getClass().getSimpleName() + ": " + probe.failure().getMessage(), duration);
    }
    if (probe.status() != 200) {
      return GenericConnectorTestResult.error(probe.url(), probe.status(), snippet, "HTTP " + probe.status(), duration);
    }
    boolean history = "FS_HISTORY".equals(feedSupport);
    List<Map<String, String>> parsedRows = history
        ? firstAndLast(probe.delivered()).map(GenericFeedConnector::historyRow).toList()
        : List.of(intradayRow(probe));
    return GenericConnectorTestResult.success(probe.url(), probe.status(), snippet, parsedRows,
        history ? probe.delivered().size() : parsedRows.size(), duration);
  }

  /** Both ends of a long history, so that a test shows how far back it goes and whether it is up to date. */
  private static Stream<Historyquote> firstAndLast(List<Historyquote> rows) {
    return rows.size() <= 2 * TEST_ROWS_PER_END ? rows.stream()
        : Stream.concat(rows.stream().limit(TEST_ROWS_PER_END), rows.stream().skip(rows.size() - TEST_ROWS_PER_END));
  }

  private static Map<String, String> historyRow(Historyquote hq) {
    Map<String, String> row = new LinkedHashMap<>();
    row.put("date", hq.getDate() != null ? hq.getDate().toString() : "");
    row.put("open", String.valueOf(hq.getOpen()));
    row.put("high", String.valueOf(hq.getHigh()));
    row.put("low", String.valueOf(hq.getLow()));
    row.put("close", String.valueOf(hq.getClose()));
    row.put("volume", String.valueOf(hq.getVolume()));
    return row;
  }

  private static Map<String, String> intradayRow(EndpointProbe probe) {
    Map<String, String> row = new LinkedHashMap<>();
    if (probe.timestamp() != null) {
      row.put("timestamp", probe.timestamp().toInstant(ZoneOffset.UTC).toString());
    }
    probe.intraday().forEach((field, value) -> row.put(field, String.valueOf(value)));
    return row;
  }

  /**
   * Sends one request to an endpoint and reads the response the way loading the prices does, without changing an
   * instrument or the state of the endpoint. An endpoint without field mappings is only called.
   *
   * @param endpoint     endpoint of this connector
   * @param ticker       the ticker as {@link #buildTicker} returns it
   * @param from         first day; may be null for an intraday endpoint without date placeholders
   * @param to           last day, null together with {@code from}
   * @param security     decides on the conversion from a minor currency unit, may be null
   * @param currencyPair fills the currency placeholders, may be null
   * @return the outcome; a failure of the request or of reading its response is part of it
   */
  EndpointProbe probe(GenericConnectorEndpoint endpoint, String ticker, LocalDate from, LocalDate to, Security security,
      Currencypair currencyPair) {
    boolean history = "FS_HISTORY".equals(endpoint.getFeedSupport());
    long start = System.nanoTime();
    String url = null;
    HttpResponse<String> response = null;
    ParsedHistory parsed = new ParsedHistory(List.of(), 0);
    List<Historyquote> usable = List.of();
    IntradayQuote quote = new IntradayQuote(Map.of(), null);
    Exception failure = null;
    try {
      url = buildUrl(endpoint, ticker, from, to, currencyPair);
      if (isCashCh()) {
        CashCh.checkRequest(ticker, null);
      }
      acquireRateLimit();
      try {
        ensureTokenValid();
        response = doHttpGet(url);
      } finally {
        releaseRateLimit();
      }
      if (response.statusCode() == 200 && !endpoint.getFieldMappings().isEmpty()) {
        if (history) {
          parsed = parseHistoryResponse(endpoint, response.body(), ticker, security, from, to);
          usable = usableHistory(endpoint, parsed.quotes(), security);
        } else {
          quote = parseIntradayResponse(endpoint, response.body(), ticker, security);
          if (security != null) {
            applyMinorUnitDivider(security, quote.values());
          }
        }
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      failure = e;
    } catch (Exception e) {
      failure = e;
    } catch (StackOverflowError _) {
      // A regular expression with nested repetitions recurses once per character
      failure = new IllegalArgumentException("Regular expression given up: it is too deeply nested");
    }
    return new EndpointProbe(from, url == null ? null : hideApiKeyForError(url),
        response == null ? null : response.uri().getHost(), response == null ? 0 : response.statusCode(),
        response == null ? null : response.headers().firstValue("Content-Type").orElse(null),
        response == null ? null : response.body(), (System.nanoTime() - start) / 1_000_000, parsed.quotes(), usable,
        parsed.droppedRows(), quote.values(), quote.timestamp(), failure);
  }

  // ======================== Static Builders ========================

  private static Map<FeedSupport, FeedIdentifier[]> buildSupportedFeed(GenericConnectorDef def) {
    Map<FeedSupport, FeedIdentifier[]> map = new HashMap<>();
    if (def.getEndpoints() != null) {
      for (GenericConnectorEndpoint ep : def.getEndpoints()) {
        FeedSupport fs = "FS_HISTORY".equals(ep.getFeedSupport()) ? FeedSupport.FS_HISTORY : FeedSupport.FS_INTRA;
        boolean isSecurity = "SECURITY".equals(ep.getInstrumentType());
        boolean isCurrency = "CURRENCY".equals(ep.getInstrumentType());

        List<FeedIdentifier> identifiers = new ArrayList<>();
        FeedIdentifier[] existing = map.get(fs);
        if (existing != null) {
          for (FeedIdentifier fi : existing) {
            identifiers.add(fi);
          }
        }
        if (isSecurity) {
          identifiers.add(FeedIdentifier.SECURITY_URL);
        }
        if (isCurrency) {
          identifiers.add(ep.getTickerBuildStrategy() == TickerBuildStrategy.CURRENCY_PAIR ? FeedIdentifier.CURRENCY
              : FeedIdentifier.CURRENCY_URL);
        }
        map.put(fs, identifiers.toArray(new FeedIdentifier[0]));
      }
    }
    return map;
  }

  private static EnumSet<UrlCheck> buildUrlCheckSet(GenericConnectorDef def) {
    return EnumSet.noneOf(UrlCheck.class);
  }

  private static Bucket buildBucket(GenericConnectorDef def) {
    if (def.getRateLimitType() == RateLimitType.TOKEN_BUCKET && def.getRateLimitRequests() != null
        && def.getRateLimitPeriodSec() != null) {
      return Bucket.builder()
          .addLimit(Bandwidth.builder().capacity(def.getRateLimitRequests())
              .refillGreedy(def.getRateLimitRequests(), Duration.ofSeconds(def.getRateLimitPeriodSec())).build())
          .build();
    }
    return null;
  }

  private static Semaphore buildSemaphore(GenericConnectorDef def) {
    if (def.getRateLimitType() == RateLimitType.SEMAPHORE && def.getRateLimitConcurrent() != null) {
      return new Semaphore(def.getRateLimitConcurrent());
    }
    return null;
  }

  // ======================== Endpoint Lookup ========================

  boolean needsDatePlaceholders(GenericConnectorEndpoint endpoint) {
    return DATE_PLACEHOLDERS.stream().anyMatch(endpoint.getUrlTemplate()::contains);
  }

  private GenericConnectorEndpoint findEndpoint(String feedSupport, String instrumentType) {
    if (connectorDef.getEndpoints() != null) {
      for (GenericConnectorEndpoint ep : connectorDef.getEndpoints()) {
        if (feedSupport.equals(ep.getFeedSupport()) && instrumentType.equals(ep.getInstrumentType())) {
          return ep;
        }
      }
    }
    return null;
  }

  @JsonIgnore
  public GenericConnectorDef getConnectorDef() {
    return connectorDef;
  }

  public void setApiKey(String apiKey) {
    this.apiKey = apiKey;
  }
}
