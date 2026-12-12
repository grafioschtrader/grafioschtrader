package grafioschtrader.connector.instrument.eulerpool;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Component;
import org.springframework.web.util.UriUtils;

import grafiosch.exceptions.GeneralNotTranslatedWithArgumentsException;
import grafioschtrader.common.MinorCurrencyUnit;
import grafioschtrader.connector.fundamental.FundamentalAnswer;
import grafioschtrader.connector.fundamental.FundamentalAnswerMapper;
import grafioschtrader.connector.fundamental.FundamentalFeedSupport;
import grafioschtrader.connector.fundamental.FundamentalFeedSupport.HttpAnswer;
import grafioschtrader.connector.fundamental.IFundamentalFeedConnector;
import grafioschtrader.connector.instrument.BaseFeedApiKeyConnector;
import grafioschtrader.connector.instrument.FeedConnectorHelper;
import grafioschtrader.dto.SecurityBaseDataDto;
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.FundamentalSource;
import grafioschtrader.types.SpecialInvestmentInstruments;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Eulerpool REST connector. Identifier in the URL extension is an ISIN, ticker, WKN, CUSIP or SEDOL; ISIN is preferred
 * because ticker and ISIN of one company can be two series. Equities only: {@code /charting/ohlcv} answers 404 for ETFs
 * and indices. History is split-adjusted. Last price comes from the multi-exchange quote, never from the ticker-only
 * last-quote endpoint (short tickers collide).
 *
 * <p>
 * Exchanges that quote in a minor currency unit (London, Johannesburg) are not supported. The currency field of the
 * London quote does not tell pounds from pence: Shell and BP are delivered in pounds marked "GBX", Canal+ in pence
 * marked "EUR", and the Johannesburg quote of Naspers in cents marked "USD". The OHLCV series of such securities is
 * converted to US dollars or switches its source in the middle of the series. No divider repairs that.
 * </p>
 *
 * <p>
 * It is also a source of fundamental base values ({@code equity/metrics}) of the last fiscal year, asked by ISIN;
 * securities without ISIN are not supported.
 * </p>
 */
@Component
public class EulerpoolFeedConnector extends BaseFeedApiKeyConnector implements IFundamentalFeedConnector {

  private static final String DOMAIN = "https://api.eulerpool.com/api/1/";
  private static final String TOKEN_PARAM_NAME = "token";
  private static final String URL_EXTEND_PATTERN = "^[A-Za-z0-9.-]{1,24}$";
  private static final int INTRADAY_DELAY_SECONDS = 900;

  private static final ObjectMapper OBJECT_MAPPER = JsonMapper.builder()
      .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  private static Map<FeedSupport, FeedIdentifier[]> supportedFeed;

  private final Bucket bucket;

  static {
    supportedFeed = new HashMap<>();
    supportedFeed.put(FeedSupport.FS_HISTORY, new FeedIdentifier[] { FeedIdentifier.SECURITY_URL });
    supportedFeed.put(FeedSupport.FS_INTRA, new FeedIdentifier[] { FeedIdentifier.SECURITY_URL });
    supportedFeed.put(FeedSupport.FS_SPLIT, new FeedIdentifier[] { FeedIdentifier.SPLIT_URL });
    supportedFeed.put(FeedSupport.FS_DIVIDEND, new FeedIdentifier[] { FeedIdentifier.DIVIDEND_URL });
  }

  public EulerpoolFeedConnector() {
    super(supportedFeed, "eulerpool", "Eulerpool", URL_EXTEND_PATTERN, EnumSet.of(UrlCheck.HISTORY, UrlCheck.INTRADAY));
    supportedAssetclassCategories = EnumSet.of(AssetclassCategory.EQUITIES);
    Bandwidth limit = Bandwidth.builder().capacity(5).refillIntervally(5, Duration.ofSeconds(1)).build();
    this.bucket = Bucket.builder().addLimit(limit).build();
  }

  /** The ISIN is the preferred identifier for every feed of Eulerpool. */
  @Override
  public Optional<String> deriveUrlExtension(SecurityBaseDataDto baseData, FeedSupport feedSupport) {
    return baseData.isin() == null ? Optional.empty() : Optional.of(baseData.isin());
  }

  /** Excludes the exchanges that quote in a minor currency unit, see the class comment. */
  @Override
  public boolean supports(String mic, String countryCode, AssetclassType assetclassType,
      SpecialInvestmentInstruments specialInvestmentInstruments) {
    return !MinorCurrencyUnit.isMinorUnitExchange(mic)
        && super.supports(mic, countryCode, assetclassType, specialInvestmentInstruments);
  }

  /**
   * Rejects a price or dividend feed for a security of an exchange that quotes in a minor currency unit, independent of
   * the global parameter that enforces {@link #supports}. The split feed stays allowed: a split carries no amount.
   */
  @Override
  protected <S extends Securitycurrency<S>> void extendedCheck(Securitycurrency<S> securitycurrency,
      FeedSupport feedSupport, String urlExtend, String errorMsgKey, FeedIdentifier feedIdentifier,
      SpecialInvestmentInstruments specialInvestmentInstruments, AssetclassType assetclassType) {
    if (feedSupport != FeedSupport.FS_SPLIT && securitycurrency instanceof Security security
        && isOnMinorUnitExchange(security)) {
      throw new GeneralNotTranslatedWithArgumentsException("gt.connector.unsupported.assetclass",
          new Object[] { getReadableName() });
    }
  }

  @Override
  public boolean needHistoricalGapFiller(final Security security) {
    return true;
  }

  @Override
  public int getIntradayDelayedSeconds() {
    return INTRADAY_DELAY_SECONDS;
  }

  @Override
  public EnumSet<DownloadLink> isDownloadLinkCreatedLazy() {
    return EnumSet.of(DownloadLink.DL_HISTORY_FORCE_BACKEND, DownloadLink.DL_INTRA_FORCE_BACKEND);
  }

  @Override
  public boolean isDividendSplitAdjusted() {
    return true;
  }

  @Override
  public String hideApiKeyForError(String url) {
    return standardApiKeyReplacementForErrors(url, TOKEN_PARAM_NAME);
  }

  @Override
  public String getSecurityHistoricalDownloadLink(final Security security) {
    LocalDate to = LocalDate.now();
    return historicalUrl(security.getUrlHistoryExtend(), to.minusDays(7), to);
  }

  @Override
  public String getSecurityIntradayDownloadLink(final Security security) {
    return exchangesUrl(security.getUrlIntraExtend());
  }

  @Override
  public String getSplitHistoricalDownloadLink(Security security) {
    return splitsUrl(security.getUrlSplitExtend());
  }

  @Override
  public String getDividendHistoricalDownloadLink(Security security) {
    return dividendsUrl(security.getUrlDividendExtend());
  }

  @Override
  public FundamentalSource getFundamentalSource() {
    return FundamentalSource.EULERPOOL;
  }

  @Override
  public boolean isFundamentalAvailable() {
    return isActivated();
  }

  @Override
  public boolean supportsFundamentals(Security security) {
    return security.getIsin() != null && !security.getIsin().isBlank();
  }

  @Override
  public Duration getFundamentalPause() {
    return Duration.ofMillis(300);
  }

  /**
   * Retrieves the equity classification by ISIN. Eulerpool permits access to a subset without a key. The configured
   * token stays inside the feed connector.
   *
   * @param isin validated equity ISIN
   * @return response of the equity profile endpoint, including a possible per-instrument refusal
   */
  public HttpAnswer loadEquityProfile(String isin) throws Exception {
    return loadOptionalKey("equity/profile/", isin);
  }

  /**
   * Reads one ETF dataset with the same optional authentication and rate limit as equity profiles.
   *
   * @param isin     validated fund ISIN
   * @param holdings true for the constituent list, false for the sector aggregate
   * @return provider response, including a possible keyless refusal
   */
  public HttpAnswer loadFundData(String isin, boolean holdings) throws Exception {
    return loadOptionalKey(holdings ? "etf/holdings/" : "etf/sectors/", isin);
  }

  private HttpAnswer loadOptionalKey(String path, String isin) throws Exception {
    waitForTokenOrGo(bucket);
    return FundamentalFeedSupport.get(DOMAIN + path + encode(isin) + (isActivated() ? tokenQuery(false) : ""),
        Map.of());
  }

  @Override
  public FundamentalAnswer loadFundamentals(Security security) throws Exception {
    String url = DOMAIN + "equity/metrics/" + encode(security.getIsin().trim()) + tokenQuery(false);
    waitForTokenOrGo(bucket);
    HttpAnswer answer = FundamentalFeedSupport.get(url, Map.of());
    if (answer.status() != 200) {
      return FundamentalAnswer.failed("HTTP " + answer.status() + " for " + security.getIsin(), answer.status());
    }
    return FundamentalAnswerMapper.eulerpool(FundamentalFeedSupport.parse(answer.body()),
        security.getIdSecuritycurrency(), LocalDateTime.now(ZoneOffset.UTC));
  }

  @Override
  public List<Historyquote> getEodSecurityHistory(Security security, LocalDate from, LocalDate to) throws Exception {
    rejectMinorUnitExchange(security);
    Ohlcv ohlcv = OBJECT_MAPPER.readValue(httpGet(historicalUrl(security.getUrlHistoryExtend(), from, to)),
        Ohlcv.class);
    return toHistoryquotes(ohlcv, from, to);
  }

  @Override
  public void updateSecurityLastPrice(Security security) throws Exception {
    rejectMinorUnitExchange(security);
    ExchangeQuotes quotes = OBJECT_MAPPER.readValue(httpGet(exchangesUrl(security.getUrlIntraExtend())),
        ExchangeQuotes.class);
    ExchangeQuote chosen = chooseQuote(quotes, security.getCurrency());
    if (chosen == null || chosen.effectivePrice() == null) {
      throw new IOException("No last price for " + hideApiKeyForError(exchangesUrl(security.getUrlIntraExtend())));
    }
    security.setSLast(chosen.effectivePrice());
    security.setSTimestamp(LocalDateTime.ofInstant(epochToInstant(chosen.epoch()), ZoneId.systemDefault()));
  }

  @Override
  public List<Securitysplit> getSplitHistory(Security security, LocalDate fromDate, LocalDate toDate) throws Exception {
    SplitRead[] reads = OBJECT_MAPPER.readValue(httpGet(splitsUrl(security.getUrlSplitExtend())), SplitRead[].class);
    List<Securitysplit> splits = new ArrayList<>();
    if (reads == null) {
      return splits;
    }
    for (SplitRead read : reads) {
      LocalDate date = parseIsoDate(read.date);
      if (date == null || date.isBefore(fromDate) || date.isAfter(toDate)) {
        continue;
      }
      splits.add(new Securitysplit(security.getIdSecuritycurrency(), date, read.fromFactor, read.toFactor,
          CreateType.CONNECTOR_CREATED));
    }
    return splits;
  }

  @Override
  public List<Dividend> getDividendHistory(Security security, LocalDate fromDate) throws Exception {
    rejectMinorUnitExchange(security);
    DividendRead[] reads = OBJECT_MAPPER.readValue(httpGet(dividendsUrl(security.getUrlDividendExtend())),
        DividendRead[].class);
    List<Dividend> dividends = new ArrayList<>();
    if (reads == null) {
      return dividends;
    }
    for (DividendRead read : reads) {
      LocalDate exDate = parseIsoDate(read.period);
      if (exDate == null || exDate.isBefore(fromDate)) {
        continue;
      }
      dividends.add(toDividend(security, exDate, read));
    }
    return dividends;
  }

  /**
   * Builds a dividend in the currency Eulerpool reports for it, which can differ from the trading currency of the
   * security (Canal+ pays in EUR, Shell's early payments are in NLG). A minor-unit amount is converted to its major
   * currency; without a reported currency the trading currency of the security is assumed.
   */
  private Dividend toDividend(Security security, LocalDate exDate, DividendRead read) {
    String currency = read.currency == null || read.currency.isBlank() ? security.getCurrency() : read.currency.trim();
    Double amount = read.dividend;
    if (MinorCurrencyUnit.isMinorUnit(currency)) {
      amount = amount == null ? null : amount / MinorCurrencyUnit.MINOR_TO_MAJOR_DIVIDER;
      currency = MinorCurrencyUnit.getMajorCurrency(currency);
    } else if (currency != null) {
      currency = currency.toUpperCase(Locale.ROOT);
    }
    return new Dividend(security.getIdSecuritycurrency(), exDate, parseIsoDate(read.payDate), null, amount, currency,
        CreateType.CONNECTOR_CREATED);
  }

  private static boolean isOnMinorUnitExchange(Security security) {
    return security.getStockexchange() != null
        && MinorCurrencyUnit.isMinorUnitExchange(security.getStockexchange().getMic());
  }

  /**
   * Stops a feed of a security whose connector setting was saved before its exchange was excluded, so that no price in
   * the wrong unit or currency is stored.
   */
  private void rejectMinorUnitExchange(Security security) throws IOException {
    if (isOnMinorUnitExchange(security)) {
      throw new IOException(getReadableName() + " does not support the exchange " + security.getStockexchange().getMic()
          + " of " + security.getName());
    }
  }

  private List<Historyquote> toHistoryquotes(Ohlcv ohlcv, LocalDate from, LocalDate to) {
    List<Historyquote> quotes = new ArrayList<>();
    if (ohlcv == null || ohlcv.t == null || ohlcv.c == null) {
      return quotes;
    }
    LocalDate today = LocalDate.now();
    Map<LocalDate, Historyquote> byDate = new LinkedHashMap<>();
    int n = ohlcv.t.length;
    for (int i = 0; i < n; i++) {
      LocalDate date = Instant.ofEpochSecond(ohlcv.t[i]).atZone(ZoneId.systemDefault()).toLocalDate();
      if (date.isBefore(from) || date.isAfter(to) || date.equals(today)) {
        continue;
      }
      Historyquote hq = new Historyquote();
      hq.setDate(date);
      hq.setClose(ohlcv.c[i]);
      if (ohlcv.o != null && i < ohlcv.o.length) {
        hq.setOpen(ohlcv.o[i]);
      }
      if (ohlcv.h != null && i < ohlcv.h.length) {
        hq.setHigh(ohlcv.h[i]);
      }
      if (ohlcv.l != null && i < ohlcv.l.length) {
        hq.setLow(ohlcv.l[i]);
      }
      if (ohlcv.v != null && i < ohlcv.v.length && ohlcv.v[i] > 0) {
        hq.setVolume((long) ohlcv.v[i]);
      }
      byDate.put(date, hq);
    }
    quotes.addAll(byDate.values());
    return quotes;
  }

  private ExchangeQuote chooseQuote(ExchangeQuotes quotes, String currency) {
    if (quotes == null || quotes.exchanges == null || quotes.exchanges.isEmpty()) {
      return null;
    }
    ExchangeQuote primary = null;
    ExchangeQuote currencyMatch = null;
    for (ExchangeQuote q : quotes.exchanges) {
      if (quotes.primary != null && quotes.primary.equalsIgnoreCase(q.exchange)) {
        primary = q;
      }
      if (currency != null && currency.equalsIgnoreCase(q.currency)) {
        currencyMatch = q;
        if (primary == q) {
          return q;
        }
      }
    }
    if (currencyMatch != null) {
      return currencyMatch;
    }
    return primary != null ? primary : quotes.exchanges.get(0);
  }

  private String historicalUrl(String identifier, LocalDate from, LocalDate to) {
    long fromUnix = from.atStartOfDay(ZoneId.systemDefault()).toEpochSecond();
    long toUnix = to.atTime(23, 59, 59).atZone(ZoneId.systemDefault()).toEpochSecond();
    return DOMAIN + "charting/ohlcv/" + encode(identifier) + "?resolution=D&from=" + fromUnix + "&to=" + toUnix
        + tokenQuery(true);
  }

  private String exchangesUrl(String identifier) {
    return DOMAIN + "market/quotes/exchanges/" + encode(identifier) + tokenQuery(false);
  }

  private String splitsUrl(String identifier) {
    return DOMAIN + "equity/splits/" + encode(identifier) + tokenQuery(false);
  }

  private String dividendsUrl(String identifier) {
    return DOMAIN + "equity/dividends/" + encode(identifier) + tokenQuery(false);
  }

  private String tokenQuery(boolean hasQuery) {
    return (hasQuery ? "&" : "?") + TOKEN_PARAM_NAME + "=" + getApiKey();
  }

  private String encode(String identifier) {
    String value = identifier == null ? "" : identifier.toUpperCase();
    return UriUtils.encodePathSegment(value, StandardCharsets.UTF_8);
  }

  private String httpGet(String url) throws IOException, InterruptedException {
    waitForTokenOrGo(bucket);
    String safe = hideApiKeyForError(url);
    try {
      HttpResponse<String> response = FeedConnectorHelper.getByHttpClient(url, 30);
      if (response.statusCode() == 500) {
        waitForTokenOrGo(bucket);
        response = FeedConnectorHelper.getByHttpClient(url, 30);
      }
      if (response.statusCode() != 200) {
        throw new IOException("HTTP " + response.statusCode() + " for " + safe);
      }
      return response.body();
    } catch (IllegalArgumentException e) {
      throw new IOException("HTTP request failed for " + safe, e);
    } catch (IOException e) {
      String message = e.getMessage();
      if (message != null && getApiKey() != null && message.contains(getApiKey())) {
        throw new IOException(hideApiKeyForError(message), e);
      }
      throw e;
    }
  }

  private static LocalDate parseIsoDate(String raw) {
    if (raw == null || raw.isBlank()) {
      return null;
    }
    return LocalDate.parse(raw.length() >= 10 ? raw.substring(0, 10) : raw);
  }

  private static Instant epochToInstant(long timestamp) {
    return timestamp > 10_000_000_000L ? Instant.ofEpochMilli(timestamp) : Instant.ofEpochSecond(timestamp);
  }

  static class Ohlcv {
    public long[] t;
    public double[] o;
    public double[] h;
    public double[] l;
    public double[] c;
    public double[] v;
  }

  static class ExchangeQuotes {
    public String primary;
    public List<ExchangeQuote> exchanges;
  }

  static class ExchangeQuote {
    public String exchange;
    public String currency;
    public Double bid;
    public Double ask;
    public Object timestamp;

    Double effectivePrice() {
      if (bid != null && bid > 0) {
        return bid;
      }
      return ask;
    }

    long epoch() {
      if (timestamp instanceof Number number) {
        return number.longValue();
      }
      if (timestamp instanceof String text && !text.isBlank()) {
        return Long.parseLong(text);
      }
      return 0L;
    }
  }

  static class SplitRead {
    public String date;
    public int fromFactor;
    public int toFactor;
  }

  static class DividendRead {
    public String payDate;
    public String period;
    public Double dividend;
    public String currency;
  }
}
