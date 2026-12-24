package grafioschtrader.connector.instrument.yahoo;

import java.io.IOException;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.annotation.JsonView;

import grafiosch.common.DateHelper;
import grafioschtrader.GlobalConstants;
import grafioschtrader.connector.instrument.BaseFeedConnector;
import grafioschtrader.connector.instrument.FeedConnectorHelper;
import grafioschtrader.connector.yahoo.YahooHelper;
import grafioschtrader.dto.SecurityBaseDataDto;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.MicProviderMap;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.Securitysplit;
import grafioschtrader.repository.MicProviderMapRepository;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.SpecialInvestmentInstruments;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/*-
 * Stock, Bond, ETF:
 * There is a regex pattern check for the URL. The URL check with connection establishment cannot
 * be used as the download links are not used for downloading the data.
 *
 * Dividend:
 * Dividend data may not include all payments, see IEBB.SW for example.
 *
 * Split:
 *
 */
@Component
public class YahooFeedConnectorCOM extends BaseFeedConnector {

  private static Map<FeedSupport, FeedIdentifier[]> supportedFeed;
  // Jackson 3 flipped two defaults this DTO was written against: DEFAULT_VIEW_INCLUSION (true → false)
  // and FAIL_ON_NULL_FOR_PRIMITIVES (false → true). Restore both so leaf fields without @JsonView are
  // read, and Yahoo's explicit JSON nulls (e.g. firstTradeDate on FTSE indices) do not fail the parse.
  private static final ObjectMapper objectMapper = JsonMapper.builder()
      .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
      .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES).enable(MapperFeature.DEFAULT_VIEW_INCLUSION).build();
  private static final String DIVDEND_EVENT = "div";
  private static final String SPLIT_EVENT = "splits";
  private static final String URL_NORMAL_REGEX = "^\\^?[A-Za-z\\-0-9]+(\\.[A-Za-z]+)?$";
  private static final String URL_FOREX_REGEX = "^([A-Za-z]{6}=X)|([A-Za-z]{3}\\-[A-Za-z]{3})$";
  private static final String URL_COMMODITIES = "^[A-Za-z]+=F$";
  private static final String DOMAIN_NAME_WITH_8_VERSION_Q2 = "https://query2.finance.yahoo.com/v8/finance/chart/";
  private static final String DOMAIN_NAME_SPARK_Q2 = "https://query2.finance.yahoo.com/v7/finance/spark";
  /** The spark endpoint rejects a request with more than 20 symbols with HTTP 400. */
  private static final int INTRADAY_BATCH_SIZE = 20;

  static {
    supportedFeed = new HashMap<>();
    supportedFeed.put(FeedSupport.FS_HISTORY,
        new FeedIdentifier[] { FeedIdentifier.SECURITY_URL, FeedIdentifier.CURRENCY });
    supportedFeed.put(FeedSupport.FS_INTRA,
        new FeedIdentifier[] { FeedIdentifier.SECURITY_URL, FeedIdentifier.CURRENCY });
    supportedFeed.put(FeedSupport.FS_SPLIT, new FeedIdentifier[] { FeedIdentifier.SPLIT_URL });
    supportedFeed.put(FeedSupport.FS_DIVIDEND, new FeedIdentifier[] { FeedIdentifier.DIVIDEND_URL });
  }

  /** Source of the Yahoo symbol suffix per MIC; absent when the connector is created outside Spring. */
  @Autowired(required = false)
  private MicProviderMapRepository micProviderMapRepository;

  /** Yahoo symbol suffix per MIC, e.g. ".SW" for XSWX; a MIC mapped without suffix has an empty string. */
  private volatile Map<String, String> yahooSuffixByMic;

  public YahooFeedConnectorCOM() {
    super(supportedFeed, YahooHelper.YAHOO, "Yahoo USA Finance", null, EnumSet.noneOf(UrlCheck.class));
    supportedAssetclassCategories = EnumSet.of(AssetclassCategory.CURRENCY_PAIR, AssetclassCategory.CRYPTOCURRENCY,
        AssetclassCategory.NON_INVESTABLE_INDICES, AssetclassCategory.EQUITIES, AssetclassCategory.ETF,
        AssetclassCategory.ISSUER_RISK_PRODUCT, AssetclassCategory.CFD_DERIVATIVE);
  }

  /**
   * Takes the Yahoo symbol of master data that came from Yahoo itself. Otherwise builds the Yahoo symbol from the
   * exchange ticker and the Yahoo suffix of the MIC in {@code mic_provider_map}, e.g. NOVN on XSWX becomes
   * {@code NOVN.SW} and AAPL on XNAS stays {@code AAPL}. Every feed of Yahoo is keyed by this symbol. A MIC without a
   * Yahoo mapping gives no extension, and so does a mapping without suffix outside NASDAQ and NYSE: the Yahoo rows
   * follow the ISO MIC list, where a missing suffix mostly means an unknown one. Whether the symbol is right is shown
   * by the probe.
   */
  @Override
  public Optional<String> deriveUrlExtension(SecurityBaseDataDto baseData, FeedSupport feedSupport) {
    if (YahooHelper.YAHOO.equals(baseData.providerId()) && baseData.providerInstrumentId() != null) {
      // Master data from Yahoo itself carries the Yahoo symbol
      return Optional.of(baseData.providerInstrumentId());
    }
    if (baseData.tickerSymbol() == null || baseData.mic() == null) {
      return Optional.empty();
    }
    String suffix = getYahooSuffixByMic().get(baseData.mic());
    // A row without suffix means "no suffix" only on the US exchanges; elsewhere the suffix is simply unknown
    if (suffix == null || suffix.isEmpty() && !GlobalConstants.STOCK_EX_MIC_NASDAQ.equals(baseData.mic())
        && !GlobalConstants.STOCK_EX_MIC_NYSE.equals(baseData.mic())) {
      return Optional.empty();
    }
    String symbol = baseData.tickerSymbol().trim().replace(' ', '-') + suffix;
    return symbol.matches(URL_NORMAL_REGEX) ? Optional.of(symbol) : Optional.empty();
  }

  private Map<String, String> getYahooSuffixByMic() {
    Map<String, String> suffixByMic = yahooSuffixByMic;
    if (suffixByMic == null) {
      if (micProviderMapRepository == null) {
        return Map.of();
      }
      suffixByMic = new HashMap<>();
      for (MicProviderMap row : micProviderMapRepository.findByIdProviderMic_IdProvider(YahooHelper.YAHOO)) {
        suffixByMic.put(row.getIdProviderMic().getMic(), row.getSymbolSuffix() == null ? "" : row.getSymbolSuffix());
      }
      yahooSuffixByMic = suffixByMic;
    }
    return suffixByMic;
  }

  @Override
  public String getSecurityIntradayDownloadLink(final Security security) {
    String symbol = URLEncoder.encode(security.getUrlIntraExtend(), StandardCharsets.UTF_8);
    return DOMAIN_NAME_WITH_8_VERSION_Q2 + symbol;
  }

  @Override
  public int getIntradayDelayedSeconds() {
    return 900;
  }

  @Override
  public void updateSecurityLastPrice(final Security security) throws Exception {
    getLastPrice(getSecurityIntradayDownloadLink(security), security);
  }

  private <S extends Securitycurrency<S>> void getLastPrice(String urlStr, S securitycurrency) throws Exception {
    HttpResponse<String> response = FeedConnectorHelper.getByHttpClient(urlStr, true);
    if (response.statusCode() == 200) {
      final TopLevelChart topLevelChart = objectMapper.readerWithView(Views.TimestampIndicatorsView.class)
          .forType(TopLevelChart.class).readValue(response.body());
      if (topLevelChart != null && topLevelChart.chart != null && topLevelChart.chart.result != null
          && !topLevelChart.chart.result.isEmpty()) {
        setLastPrice(topLevelChart.chart.result.get(0).meta, securitycurrency,
            FeedConnectorHelper.getMinorUnitDivider(securitycurrency), getIntradayDelayedSeconds());
      }

    } else {
      throw new IOException("Failed to fetch historical data. Status code: " + response.statusCode());
    }
  }

  /**
   * Copies the last price of a chart or spark meta block into the instrument. Yahoo quotes LSE securities in pence
   * (GBp) and JSE securities in cents (ZAc); the same divider as in the history and dividend paths keeps intraday
   * prices in the security's major currency.
   */
  private static <S extends Securitycurrency<S>> void setLastPrice(final Meta m, final S securitycurrency,
      final double divider, final int delaySeconds) {
    securitycurrency.setSLast(m.regularMarketPrice / divider);
    securitycurrency.setSHigh(m.regularMarketDayHigh / divider);
    securitycurrency.setSLow(m.regularMarketDayLow / divider);
    if (securitycurrency instanceof Security security) {
      security.setSVolume(m.regularMarketVolume);
    }
    securitycurrency.setSChangePercentage(
        m.chartPreviousClose != 0 ? (m.regularMarketPrice - m.chartPreviousClose) / m.chartPreviousClose * 100 : 0);
    securitycurrency.setSTimestamp(LocalDateTime.now().minusSeconds(delaySeconds));
  }

  /**
   * Batches through the spark endpoint, which answers several symbols at once with the same meta block as the chart
   * endpoint of the single update. Unlike the quote endpoint it needs neither cookie nor crumb.
   */
  @Override
  public int getIntradayBatchSize() {
    return INTRADAY_BATCH_SIZE;
  }

  @Override
  public List<Security> updateSecuritiesLastPrice(final List<Security> securities) throws Exception {
    return updateLastPrices(securities, Security::getUrlIntraExtend);
  }

  @Override
  public List<Currencypair> updateCurrencyPairsLastPrice(final List<Currencypair> currencypairs) throws Exception {
    return updateLastPrices(currencypairs, this::getCurrencyPairSymbol);
  }

  /**
   * Requests the last prices of all instruments with one call of the spark endpoint. Yahoo answers HTTP 404 when not a
   * single symbol of the request is known; that fails these instruments, not the request.
   *
   * @return the instruments without symbol or without usable price in the answer
   */
  private <T extends Securitycurrency<T>> List<T> updateLastPrices(final List<T> instruments,
      final Function<T, String> symbolOf) throws Exception {
    final List<T> missing = new ArrayList<>();
    final Map<String, List<T>> bySymbol = new LinkedHashMap<>();
    for (final T instrument : instruments) {
      final String symbol = symbolOf.apply(instrument);
      if (symbol == null || symbol.isBlank()) {
        missing.add(instrument);
      } else {
        bySymbol.computeIfAbsent(symbol.toUpperCase(Locale.ROOT), _ -> new ArrayList<>()).add(instrument);
      }
    }
    if (!bySymbol.isEmpty()) {
      final HttpResponse<String> response = FeedConnectorHelper
          .getByHttpClient(getBatchIntradayDownloadLink(bySymbol.keySet()), 10, true);
      if (response.statusCode() == 200) {
        missing.addAll(applySpark(response.body(), bySymbol, FeedConnectorHelper::getMinorUnitDivider,
            getIntradayDelayedSeconds()));
      } else if (response.statusCode() == 404) {
        bySymbol.values().forEach(missing::addAll);
      } else {
        throw new IOException("Failed to fetch last prices. Status code: " + response.statusCode());
      }
    }
    return missing;
  }

  private String getBatchIntradayDownloadLink(final Collection<String> symbols) {
    return DOMAIN_NAME_SPARK_Q2 + "?symbols="
        + symbols.stream().map(s -> URLEncoder.encode(s, StandardCharsets.UTF_8)).collect(Collectors.joining(","))
        + "&range=1d&interval=1d";
  }

  /**
   * Applies a spark answer to the instruments. Results are matched by the outer {@code symbol}, which echoes the symbol
   * as requested, not by position: Yahoo returns them in an order of its own and leaves out an unknown symbol without
   * any error.
   *
   * @param body         the response body of the spark request
   * @param bySymbol     the instruments by upper-case Yahoo symbol; several instruments may share one symbol
   * @param divider      the divider of each instrument, e.g. 100 for a price quoted in pence
   * @param delaySeconds the delay subtracted from the current time for the price timestamp
   * @return the instruments the answer held no price for
   */
  static <T extends Securitycurrency<T>> List<T> applySpark(final String body, final Map<String, List<T>> bySymbol,
      final ToDoubleFunction<T> divider, final int delaySeconds) {
    final TopLevelSpark topLevelSpark = objectMapper.readValue(body, TopLevelSpark.class);
    final Map<String, List<T>> open = new LinkedHashMap<>(bySymbol);
    if (topLevelSpark != null && topLevelSpark.spark != null && topLevelSpark.spark.result != null) {
      for (final SparkResult sparkResult : topLevelSpark.spark.result) {
        final Meta meta = sparkResult.response == null || sparkResult.response.isEmpty() ? null
            : sparkResult.response.getFirst().meta;
        final List<T> matched = meta == null || sparkResult.symbol == null ? null
            : open.remove(sparkResult.symbol.toUpperCase(Locale.ROOT));
        if (matched != null) {
          matched.forEach(sc -> setLastPrice(meta, sc, divider.applyAsDouble(sc), delaySeconds));
        }
      }
    }
    return open.values().stream().flatMap(List::stream).toList();
  }

  @Override
  public String getCurrencypairIntradayDownloadLink(final Currencypair currencypair) {
    return DOMAIN_NAME_WITH_8_VERSION_Q2 + getCurrencyPairSymbol(currencypair);
  }

  @Override
  public void updateCurrencyPairLastPrice(final Currencypair currencypair) throws Exception {
    getLastPrice(getCurrencypairIntradayDownloadLink(currencypair), currencypair);
  }

  @Override
  public String getSecurityHistoricalDownloadLink(final Security security) {
    return getHistoricalDownloadLink(security.getUrlHistoryExtend());
  }

  @Override
  public String getCurrencypairHistoricalDownloadLink(final Currencypair currencypair) {
    return getHistoricalDownloadLink(getCurrencyPairSymbol(currencypair));
  }

  private String getCurrencyPairSymbol(final Currencypair currencypair) {
    if (GlobalConstants.CRYPTO_CURRENCY_SUPPORTED.contains(currencypair.getFromCurrency())
        || GlobalConstants.CRYPTO_CURRENCY_SUPPORTED.contains(currencypair.getToCurrency())) {
      return currencypair.getFromCurrency() + "-" + currencypair.getToCurrency();
    } else {
      return currencypair.getFromCurrency() + currencypair.getToCurrency() + "=X";
    }
  }

  private String getHistoricalDownloadLink(final String symbol) {
    return YahooHelper.YAHOO_FINANCE_QUOTE + symbol + "/history?p=" + symbol;
  }

  @Override
  public List<Historyquote> getEodSecurityHistory(final Security security, final LocalDate from, final LocalDate to)
      throws Exception {
    return this.getEodHistory(security.getUrlHistoryExtend(), from, to, false,
        FeedConnectorHelper.getMinorUnitDivider(security),
        security.getStockexchange().getTimeDifferenceFromUTCInSeconds());
  }

  @Override
  public List<Historyquote> getEodCurrencyHistory(final Currencypair currencyPair, final LocalDate from,
      final LocalDate to) throws Exception {
    return FeedConnectorHelper.checkFirstLastHistoryquoteAndRemoveWhenOutsideDateRange(from, to,
        getEodHistory(getCurrencyPairSymbol(currencyPair), from, to, true, 1.0, 0), currencyPair.getName());
  }

  @Override
  protected <S extends Securitycurrency<S>> boolean clearAndCheckUrlPatternSecuritycurrencyConnector(
      Securitycurrency<S> securitycurrency, FeedSupport feedSupport, String urlExtend, String errorMsgKey,
      FeedIdentifier feedIdentifier, SpecialInvestmentInstruments specialInvestmentInstruments,
      AssetclassType assetclassType) {

    boolean clear = super.clearAndCheckUrlPatternSecuritycurrencyConnector(securitycurrency, feedSupport, urlExtend,
        errorMsgKey, feedIdentifier, specialInvestmentInstruments, assetclassType);
    if (!clear) {
      switch (specialInvestmentInstruments) {
      case CFD, NON_INVESTABLE_INDICES:
        checkUrlExtendsionWithRegex(new String[] { URL_NORMAL_REGEX, URL_COMMODITIES }, urlExtend);
        break;
      case FOREX:
        checkUrlExtendsionWithRegex(new String[] { URL_FOREX_REGEX }, urlExtend);
        break;
      default:
        checkUrlExtendsionWithRegex(new String[] { URL_NORMAL_REGEX }, urlExtend);
      }
    }
    return clear;
  }

  @Override
  protected boolean isConnectionOk(java.net.HttpURLConnection huc) {
    try {
      return huc.getResponseCode() < 400;
    } catch (IOException e) {
      return false;
    }
  }

  /**
   * Restores the price behind a value of the chart endpoint. Yahoo keeps the historical prices as 32-bit floats and
   * delivers their exact binary value, so a close of 730.22 arrives as 730.219970703125. The shortest decimal that
   * denotes the same float is the price that was quoted. A value that is not exactly a 32-bit float carries more
   * precision than that and is returned unchanged.
   *
   * @param value the price as delivered
   * @return the quoted price
   */
  static double fromFloat(final double value) {
    final float floatValue = (float) value;
    return floatValue == value ? Double.parseDouble(Float.toString(floatValue)) : value;
  }

  private List<Historyquote> getEodHistory(String symbol, LocalDate startDate, LocalDate endDate,
      final boolean isCurrency, final double divider, final int diffUTCSeconds) throws Exception {
    symbol = URLEncoder.encode(symbol, StandardCharsets.UTF_8);

    List<Historyquote> historyquotes = new ArrayList<>();
    String urlStr = String.format(DOMAIN_NAME_WITH_8_VERSION_Q2 + "%s?period1=%s&period2=%s&interval=1d&events=history",
        symbol, DateHelper.LocalDateToEpocheSeconds(startDate),
        DateHelper.LocalDateToEpocheSeconds(endDate) + 23 * 60 * 60);

    HttpResponse<String> response = FeedConnectorHelper.getByHttpClient(urlStr, true);
    if (response.statusCode() == 200) {
      final TopLevelChart topLevelChart = objectMapper.readerWithView(Views.TimestampIndicatorsView.class)
          .forType(TopLevelChart.class).readValue(response.body());
      if (topLevelChart != null && topLevelChart.chart != null && topLevelChart.chart.result != null
          && !topLevelChart.chart.result.isEmpty()) {
        ResultData resultData = topLevelChart.chart.result.get(0);
        if (resultData != null && resultData.timestamp != null && resultData.indicators != null
            && resultData.indicators.quote != null && !resultData.indicators.quote.isEmpty()) {
          List<Long> timestamps = resultData.timestamp;
          Quotes quotes = resultData.indicators.quote.get(0);

          // Variable to hold the date of the last added Historyquote
          LocalDate lastAddedDate = null;

          for (int i = 0; i < timestamps.size(); i++) {
            // Calculate the date for the current item
            LocalDate quoteDate = Instant.ofEpochSecond(timestamps.get(i) + diffUTCSeconds)
                .atZone(ZoneId.systemDefault()).toLocalDate();

            // Check if quote data is valid
            if (quotes.close.get(i) != null) {
              // Check for consecutive duplicates based on calculated date
              // Only add if it's the first item, OR if the current date is different from the
              // last added date
              if (historyquotes.isEmpty() || !quoteDate.equals(lastAddedDate)) {

                Historyquote historyquote = new Historyquote();
                historyquotes.add(historyquote);

                historyquote.setClose(fromFloat(quotes.close.get(i)) / divider);
                if (quotes.high.get(i) != null) {
                  historyquote.setHigh(fromFloat(quotes.high.get(i)) / divider);
                }
                if (quotes.low.get(i) != null) {
                  historyquote.setLow(fromFloat(quotes.low.get(i)) / divider);
                }
                if (quotes.open.get(i) != null) {
                  historyquote.setOpen(fromFloat(quotes.open.get(i)) / divider);
                }
                if (quotes.volume.get(i) != null && quotes.volume.get(i) > 0) {
                  historyquote.setVolume(quotes.volume.get(i));
                }
                historyquote.setDate(quoteDate);

                // Update the last added date after successful addition
                lastAddedDate = quoteDate;
              }
            }
          }
        }
      }
    } else {
      throw new IOException("Failed to fetch historical data. Status code: " + response.statusCode());
    }

    return historyquotes;
  }

  @Override
  public boolean isDividendSplitAdjusted() {
    return true;
  }

  @Override
  public String getDividendHistoricalDownloadLink(Security security) {
    return getSplitHistoricalDownloadLink(security.getUrlSplitExtend(),
        LocalDate.parse(GlobalConstants.OLDEST_TRADING_DAY), LocalDate.now(), DIVDEND_EVENT);
  }

  @Override
  public List<Dividend> getDividendHistory(Security security, LocalDate fromDate) throws Exception {
    final double divider = FeedConnectorHelper.getMinorUnitDivider(security);

    Events events = getSplitDividendEvent(security.getUrlDividendExtend(), fromDate, LocalDate.now(), DIVDEND_EVENT);
    if (events != null && events.dividends != null) {
      return events.dividends.entrySet().stream()
          .map(entry -> new Dividend(security.getIdSecuritycurrency(),
              Instant.ofEpochSecond(entry.getValue().date).atZone(ZoneId.systemDefault()).toLocalDate(), null, null,
              entry.getValue().amount / divider, security.getCurrency(), CreateType.CONNECTOR_CREATED))
          .collect(Collectors.toList());
    }
    return new ArrayList<>();
  }

  @Override
  public String getSplitHistoricalDownloadLink(Security security) {
    return getSplitHistoricalDownloadLink(security.getUrlSplitExtend(),
        LocalDate.parse(GlobalConstants.OLDEST_TRADING_DAY), LocalDate.now(), SPLIT_EVENT);
  }

  private String getSplitHistoricalDownloadLink(String symbol, LocalDate fromDate, LocalDate toDate, String event) {
    return String.format(
        DOMAIN_NAME_WITH_8_VERSION_Q2 + "%s?period1=%s&period2=%s&interval=1d&events=" + event
            + "&includeAdjustedClose=true",
        symbol, DateHelper.LocalDateToEpocheSeconds(fromDate),
        DateHelper.LocalDateToEpocheSeconds(toDate) + (24 * 60 * 60) - 1);
  }

  /**
   * Intentionally disables the connectivity-based URL check for this connector.
   *
   * <p>
   * Yahoo's "download links" produced by {@code getSecurityHistoricalDownloadLink} /
   * {@code getCurrencypairHistoricalDownloadLink} point at the HTML history page, not the JSON API
   * ({@code query2 .../v8/finance/chart/...}) that actually delivers the data, so a base-class HTTP 200 check would
   * validate the wrong endpoint. URL-extension correctness is instead enforced by the regex validation in
   * {@link #clearAndCheckUrlPatternSecuritycurrencyConnector}. This override is kept (rather than removed) as a guard:
   * should a {@code UrlCheck} flag ever be added to the constructor, the unsuitable base connectivity check must not
   * run.
   * </p>
   */
  @Override
  protected void checkUrl(String url, String failureMsgKey, FeedSupport feedSupport) {

  }

  private Events getSplitDividendEvent(String urlExtend, LocalDate fromDate, LocalDate toDate, String event)
      throws Exception {
    HttpResponse<String> response = FeedConnectorHelper
        .getByHttpClient(getSplitHistoricalDownloadLink(urlExtend, fromDate, toDate, event), true);
    if (response.statusCode() == 200) {
      final TopLevelChart topLevelChart = objectMapper.readerWithView(Views.EventsView.class)
          .forType(TopLevelChart.class).readValue(response.body());
      if (topLevelChart != null && topLevelChart.chart != null && topLevelChart.chart.result != null
          && !topLevelChart.chart.result.isEmpty()) {
        return topLevelChart.chart.result.get(0).events;
      }
    } else {
      throw new IOException("Failed to fetch split/dividend data. Status code: " + response.statusCode());
    }
    return new Events();
  }

  @Override
  public List<Securitysplit> getSplitHistory(final Security security, LocalDate fromDate, LocalDate toDate)
      throws Exception {
    Events events = getSplitDividendEvent(security.getUrlSplitExtend(), fromDate, toDate, SPLIT_EVENT);
    if (events != null && events.splits != null) {
      return events.splits.entrySet().stream()
          .map(entry -> new Securitysplit(security.getIdSecuritycurrency(),
              Instant.ofEpochSecond(entry.getValue().date).atZone(ZoneId.systemDefault()).toLocalDate(),
              entry.getValue().denominator, entry.getValue().numerator, CreateType.CONNECTOR_CREATED))
          .collect(Collectors.toList());
    }
    return new ArrayList<>();
  }

  static class Views {
    static class EventsView {
    }

    static class TimestampIndicatorsView {
    }
  }

  static class TopLevelChart {
    @JsonView({ Views.EventsView.class, Views.TimestampIndicatorsView.class })
    public ChartData chart;
  }

  static class ChartData {
    @JsonView({ Views.EventsView.class, Views.TimestampIndicatorsView.class })
    public List<ResultData> result;
    @JsonView({ Views.EventsView.class, Views.TimestampIndicatorsView.class })
    public String error;
  }

  static class TopLevelSpark {
    public SparkData spark;
  }

  static class SparkData {
    public List<SparkResult> result;
  }

  static class SparkResult {
    public String symbol;
    public List<ResultData> response;
  }

  static class ResultData {
    @JsonView({ Views.EventsView.class, Views.TimestampIndicatorsView.class })
    public Meta meta;
    @JsonView(Views.TimestampIndicatorsView.class)
    public List<Long> timestamp;
    @JsonView(Views.TimestampIndicatorsView.class)
    public Indicators indicators;
    @JsonView(Views.EventsView.class)
    public Events events;
  }

  static class Meta {
    public String currency;
    public String symbol;
    public String exchangeName;
    public String fullExchangeName;
    public String instrumentType;
    public long firstTradeDate;
    public long regularMarketTime;
    public boolean hasPrePostMarketData;
    public int gmtoffset;
    public String timezone;
    public String exchangeTimezoneName;
    public double regularMarketPrice;
    public double fiftyTwoWeekHigh;
    public double fiftyTwoWeekLow;
    public double regularMarketDayHigh;
    public double regularMarketDayLow;
    public long regularMarketVolume;
    public String longName;
    public String shortName;
    public double chartPreviousClose;
    public int priceHint;
    public CurrentTradingPeriod currentTradingPeriod;
    public String dataGranularity;
    public String range;
    public List<String> validRanges;
  }

  static class CurrentTradingPeriod {
    public TimePeriod pre;
    public TimePeriod regular;
    public TimePeriod post;
  }

  static class TimePeriod {
    public String timezone;
    public long start;
    public long end;
    public int gmtoffset;
  }

  static class Indicators {
    public List<Quotes> quote;
    public List<AdjClose> adjclose;
  }

  static class Quotes {
    public List<Double> high;
    public List<Long> volume;
    public List<Double> low;
    public List<Double> open;
    public List<Double> close;
  }

  static class AdjClose {
    public List<Double> adjclose;
  }

  static class Events {
    @JsonView(Views.EventsView.class)
    public Map<String, Split> splits;
    @JsonView(Views.EventsView.class)
    public Map<String, DividendJson> dividends;
  }

  static class Split {
    public long date;
    public int numerator;
    public int denominator;
    public String splitRatio;

  }

  static class DividendJson {
    public long date;
    public double amount;
  }

}
