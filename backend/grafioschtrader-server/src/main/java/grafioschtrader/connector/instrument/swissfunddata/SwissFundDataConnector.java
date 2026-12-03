package grafioschtrader.connector.instrument.swissfunddata;

import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.connector.instrument.FeedConnectorHelper;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Loads the closing prices (net asset values) of Swiss and foreign funds from Swiss Fund Data, now operated by SIX. The
 * site is a single page application that reads its data from a JSON API, which answers without the investor questions
 * the browser asks first. The URL extension is the share class id of the site, a UUID, as it appears in the address of
 * the fund page after {@code id=}. For Migros Bank (CH) Fonds 45 V (CH0023406561) the id is
 * {@code 749bdd22-dd57-4f5f-b9c8-be55e8893b1d}:
 * <ul>
 * <li>Page: {@code https://www.swissfunddata.ch/sfdpub/de/fund-details?id={id}}</li>
 * <li>Prices: {@code https://www.swissfunddata.ch/sfdpub/api/funds/{id}/performance}</li>
 * <li>ISIN search: {@code https://www.swissfunddata.ch/sfdpub/api/funds/suggestions?q=CH0023406561}</li>
 * </ul>
 * The price history always covers the entire period, so this connector should only be used to a limited extent.
 * Dividends and splits are not supported.
 *
 * <p>
 * Before SIX took the site over, the extension was a number of the old site that no longer resolves. A security that
 * still carries such a number is served through its ISIN: the share class id is looked up and kept in memory for the
 * lifetime of the application. Saving such a security requires the new id, because only a UUID passes the URL
 * extension check.
 * </p>
 */
@Component
public class SwissFundDataConnector extends BaseFeedConnector {

  private static final String API = "https://www.swissfunddata.ch/sfdpub/api/funds/";
  private static final String URL_EXTENDED_REGEX = "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-"
      + "[0-9a-fA-F]{12}$";
  private static final Pattern SHARE_CLASS_ID = Pattern.compile(URL_EXTENDED_REGEX);
  private static final String LIFECYCLE_ACTIVE = "ACTIVE";
  private static final int TIMEOUT_SECONDS = 30;
  private static final Map<String, String> HEADERS = Map.of("Accept", "application/json");
  private static final ObjectMapper objectMapper = JsonMapper.builder()
      .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();
  private static Map<FeedSupport, FeedIdentifier[]> supportedFeed;

  private static final Logger log = LoggerFactory.getLogger(SwissFundDataConnector.class);
  /** Share class id per ISIN, for securities that still carry a number of the former site. */
  private final Map<String, String> shareClassIdByIsin = new ConcurrentHashMap<>();

  static {
    supportedFeed = new HashMap<>();
    supportedFeed.put(FeedSupport.FS_HISTORY, new FeedIdentifier[] { FeedIdentifier.SECURITY_URL });
  }

  public SwissFundDataConnector() {
    super(supportedFeed, "swissfunddata", "Swiss Fund Data", URL_EXTENDED_REGEX, EnumSet.of(UrlCheck.HISTORY));
    supportedAssetclassCategories = EnumSet.of(AssetclassCategory.ETF, AssetclassCategory.MUTUAL_FUND,
        AssetclassCategory.REAL_ESTATE_FUND, AssetclassCategory.ISSUER_RISK_PRODUCT, AssetclassCategory.PENSION_FUND);
  }

  /**
   * Created only when the user opens it, because a security with a number of the former site needs a request to find
   * its share class id, which must not happen for every row of a watchlist.
   */
  @Override
  public EnumSet<DownloadLink> isDownloadLinkCreatedLazy() {
    return EnumSet.of(DownloadLink.DL_LAZY_HISTORY);
  }

  /**
   * Returns the price history request of the JSON API. When the share class id of a security with a number of the
   * former site cannot be found, the ISIN search is returned instead, so that the user sees why no prices arrive.
   */
  @Override
  public String getSecurityHistoricalDownloadLink(final Security security) {
    try {
      return getPerformanceUrl(resolveShareClassId(security), security.getCurrency());
    } catch (Exception e) {
      log.warn("No share class id for security {}: {}", security.getName(), e.getMessage());
      return getSuggestionsUrl(security.getIsin());
    }
  }

  @Override
  public List<Historyquote> getEodSecurityHistory(final Security security, final LocalDate from, final LocalDate to)
      throws Exception {
    String url = getPerformanceUrl(resolveShareClassId(security), security.getCurrency());
    log.info("In {} for security {} is URL for price history {}", getID(), security.getName(), url);
    HttpResponse<String> response = FeedConnectorHelper.getByHttpClient(url, TIMEOUT_SECONDS, HEADERS);
    if (response.statusCode() != 200) {
      throw new IllegalStateException("Swiss Fund Data answered " + response.statusCode() + " for " + url);
    }
    return parseHistory(response.body(), from, to, security.getName());
  }

  /**
   * Converts the answer {@code {"isAccessRestricted":false,"availableCurrencies":["CHF"],"chosenCurrency":"CHF",
   * "historicalData":[[1796083200000,139.93],...]}}. Each pair is the day as midnight UTC in milliseconds and the net
   * asset value. The site lists the newest day first and repeats some days with the same value.
   *
   * @param body         the JSON answer
   * @param from         first day to keep
   * @param to           last day to keep
   * @param securityName name for the log
   * @return one quote per day in the range, oldest first; empty when the fund is restricted to qualified investors or
   *         has no prices in the requested currency
   */
  static List<Historyquote> parseHistory(String body, LocalDate from, LocalDate to, String securityName) {
    JsonNode root = objectMapper.readTree(body);
    if (root.path("isAccessRestricted").asBoolean(false)) {
      log.warn("Swiss Fund Data restricts the prices of {} to qualified investors", securityName);
      return new ArrayList<>();
    }
    TreeMap<LocalDate, Double> closeByDate = new TreeMap<>();
    for (JsonNode pair : root.path("historicalData")) {
      if (!pair.path(0).isNumber() || !pair.path(1).isNumber()) {
        continue;
      }
      LocalDate date = Instant.ofEpochMilli(pair.path(0).asLong()).atZone(ZoneOffset.UTC).toLocalDate();
      if (!date.isBefore(from) && !date.isAfter(to)) {
        closeByDate.put(date, pair.path(1).asDouble());
      }
    }
    if (closeByDate.isEmpty() && root.path("historicalData").isEmpty()) {
      log.warn("Swiss Fund Data has no prices of {} in {}, available currencies: {}", securityName,
          root.path("chosenCurrency").asString(""), root.path("availableCurrencies"));
    }
    List<Historyquote> historyquotes = new ArrayList<>(closeByDate.size());
    closeByDate.forEach((date, close) -> {
      Historyquote historyquote = new Historyquote();
      historyquote.setDate(date);
      historyquote.setClose(close);
      historyquotes.add(historyquote);
    });
    return historyquotes;
  }

  /**
   * Returns the share class id of the security: its URL extension when that is already a UUID, otherwise the id found
   * through the ISIN.
   *
   * @param security the security
   * @return the share class id
   * @throws Exception when the site has no share class with the ISIN of the security or cannot be reached
   */
  private String resolveShareClassId(Security security) throws Exception {
    String urlExtend = security.getUrlHistoryExtend();
    if (urlExtend != null && SHARE_CLASS_ID.matcher(urlExtend.trim()).matches()) {
      return urlExtend.trim();
    }
    String isin = security.getIsin();
    if (isin == null || isin.isBlank()) {
      throw new IllegalStateException("Security " + security.getName()
          + " has neither a share class id of Swiss Fund Data nor an ISIN to find one");
    }
    String shareClassId = shareClassIdByIsin.get(isin);
    if (shareClassId == null) {
      shareClassId = searchShareClassId(isin);
      shareClassIdByIsin.put(isin, shareClassId);
      log.info("Security {} carries the former Swiss Fund Data number {}, its share class id is {}",
          security.getName(), urlExtend, shareClassId);
    }
    return shareClassId;
  }

  private String searchShareClassId(String isin) throws Exception {
    HttpResponse<String> response = FeedConnectorHelper.getByHttpClient(getSuggestionsUrl(isin), TIMEOUT_SECONDS,
        HEADERS);
    if (response.statusCode() != 200) {
      throw new IllegalStateException("Swiss Fund Data search answered " + response.statusCode() + " for " + isin);
    }
    String shareClassId = findShareClassId(response.body(), isin);
    if (shareClassId == null) {
      throw new IllegalStateException("Swiss Fund Data has no share class with ISIN " + isin);
    }
    return shareClassId;
  }

  /**
   * Picks the share class with exactly this ISIN from the answer of the search
   * {@code {"groups":{"shareClasses":[{"id":"…","shareClassIsin":"…","shareClassLifecycle":"ACTIVE"}]}}}, an active
   * one before a liquidated one.
   *
   * @param body the JSON answer of the search
   * @param isin the ISIN of the security
   * @return the share class id, or null when no share class carries the ISIN
   */
  static String findShareClassId(String body, String isin) {
    String found = null;
    for (JsonNode shareClass : objectMapper.readTree(body).path("groups").path("shareClasses")) {
      if (isin.equalsIgnoreCase(shareClass.path("shareClassIsin").asString(""))) {
        String id = shareClass.path("id").asString("");
        if (LIFECYCLE_ACTIVE.equals(shareClass.path("shareClassLifecycle").asString(""))) {
          return id;
        }
        if (found == null) {
          found = id;
        }
      }
    }
    return found;
  }

  private static String getPerformanceUrl(String shareClassId, String currency) {
    return API + shareClassId + "/performance" + (currency == null ? "" : "?currency=" + currency);
  }

  private static String getSuggestionsUrl(String isin) {
    return API + "suggestions?q=" + URLEncoder.encode(isin == null ? "" : isin, StandardCharsets.UTF_8);
  }

}
