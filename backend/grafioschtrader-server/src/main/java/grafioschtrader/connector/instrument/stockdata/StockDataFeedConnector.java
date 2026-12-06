package grafioschtrader.connector.instrument.stockdata;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.stereotype.Component;

import grafiosch.BaseConstants;
import grafioschtrader.connector.instrument.BaseFeedApiKeyConnector;
import grafioschtrader.connector.instrument.FeedConnectorHelper;
import grafioschtrader.dto.SecurityBaseDataDto;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * The historical price data should be subscribed to "Standard", as otherwise the period of the price data offered is
 * far too short.
 *
 * Regex pattern recognition for checking the URL extension is not implemented. In addition, the check of an incorrect
 * URL extension by the connector does not return a usable response.
 */
@Component
public class StockDataFeedConnector extends BaseFeedApiKeyConnector {

  private static final String DOMAIN_NAME_WITH_VERSION = "https://api.stockdata.org/v1/";
  private static Map<FeedSupport, FeedIdentifier[]> supportedFeed;

  private static final ObjectMapper objectMapper = JsonMapper.builder()
      .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

  static {
    supportedFeed = new HashMap<>();
    supportedFeed.put(FeedSupport.FS_HISTORY,
        new FeedIdentifier[] { FeedIdentifier.SECURITY_URL, FeedIdentifier.CURRENCY });
    supportedFeed.put(FeedSupport.FS_INTRA,
        new FeedIdentifier[] { FeedIdentifier.SECURITY_URL, FeedIdentifier.CURRENCY });
  }

  public StockDataFeedConnector() {
    super(supportedFeed, "stockdata", "StockData", null, EnumSet.noneOf(UrlCheck.class));
    supportedAssetclassCategories = EnumSet.of(AssetclassCategory.CURRENCY_PAIR, AssetclassCategory.CRYPTOCURRENCY,
        AssetclassCategory.EQUITIES, AssetclassCategory.ETF, AssetclassCategory.ISSUER_RISK_PRODUCT);
  }

  private String getApiKeyString(boolean firstArgument) {
    return (firstArgument ? "" : "&") + "api_token=" + getApiKey();
  }

  /**
   * The lookup offers this connector for a listing on NASDAQ or NYSE with the exchange ticker another provider found,
   * see {@link FeedConnectorHelper#deriveUsTicker(SecurityBaseDataDto)}.
   */
  @Override
  public Optional<String> deriveUrlExtension(SecurityBaseDataDto baseData, FeedSupport feedSupport) {
    return FeedConnectorHelper.deriveUsTicker(baseData);
  }

  @Override
  public String getSecurityHistoricalDownloadLink(final Security security) {
    LocalDate toDate = LocalDate.now();
    LocalDate fromDate = toDate.minusDays(7);
    return getSecurityHistoricalDownloadLink(security, fromDate, toDate);
  }

  private String getSecurityHistoricalDownloadLink(final Security security, LocalDate from, LocalDate to) {
    return getSecurityCurrencyHistoricalDownloadLink(security.getUrlHistoryExtend().toUpperCase(), from, to);
  }

  private String getSecurityCurrencyHistoricalDownloadLink(String ticker, LocalDate from, LocalDate to) {
    final DateTimeFormatter dateFormat = DateTimeFormatter.ofPattern(BaseConstants.STANDARD_DATE_FORMAT);
    return DOMAIN_NAME_WITH_VERSION + "data/eod?symbols=" + ticker + "&date_from=" + dateFormat.format(from)
        + "&date_to=" + dateFormat.format(to) + getApiKeyString(false);
  }

  private String getCurrencypairHistoricalDownloadLink(final Currencypair currencypair, LocalDate from, LocalDate to) {
    return getSecurityCurrencyHistoricalDownloadLink(getCurrencyPairSymbol(currencypair), from, to);
  }

  @Override
  public List<Historyquote> getEodSecurityHistory(final Security security, final LocalDate from, final LocalDate to)
      throws Exception {
    return getEodSecurityCurrencypairHistory(from, to,
        new URI(getSecurityHistoricalDownloadLink(security, from, to)).toURL());
  }

  @Override
  public String getCurrencypairHistoricalDownloadLink(final Currencypair currencypair) {
    LocalDate toDate = LocalDate.now();
    LocalDate fromDate = toDate.minusDays(7);
    return getCurrencypairHistoricalDownloadLink(currencypair, fromDate, toDate);
  }

  @Override
  public List<Historyquote> getEodCurrencyHistory(final Currencypair currencyPair, final LocalDate from,
      final LocalDate to) throws IOException, URISyntaxException {
    return getEodSecurityCurrencypairHistory(from, to,
        new URI(getCurrencypairHistoricalDownloadLink(currencyPair, from, to)).toURL());
  }

  private List<Historyquote> getEodSecurityCurrencypairHistory(final LocalDate from, final LocalDate to, URL url)
      throws StreamReadException, DatabindException, IOException {
    final List<Historyquote> historyquotes = new ArrayList<>();
    final EODMetaData eodData = objectMapper.readValue(url.openStream(), EODMetaData.class);

    for (EODData data : eodData.data) {
      LocalDate date = LocalDate.parse(data.date.substring(0, 10));
      if (!date.isBefore(from) && !date.isAfter(to)) {
        final Historyquote histroyquote = new Historyquote();
        historyquotes.add(histroyquote);
        histroyquote.setDate(date);
        histroyquote.setClose(data.close);
        histroyquote.setOpen(data.open);
        histroyquote.setLow(data.low);
        histroyquote.setHigh(data.high);
        histroyquote.setVolume(data.volume);
      }
    }
    return historyquotes;
  }

  @Override
  public String getSecurityIntradayDownloadLink(final Security security) {
    return DOMAIN_NAME_WITH_VERSION + "data/quote?symbols=" + security.getUrlIntraExtend().toUpperCase()
        + getApiKeyString(false);
  }

  @Override
  public void updateSecurityLastPrice(final Security security) throws Exception {
    final QuoteSecurity quote = objectMapper
        .readValue(new URI(getSecurityIntradayDownloadLink(security)).toURL().openStream(), QuoteSecurity.class);
    for (QuoteDataSecurity data : quote.data) {
      if (data.price != null) {
        data.setValues(security);
      }
    }
  }

  @Override
  public int getIntradayDelayedSeconds() {
    return 0;
  }

  @Override
  public String getCurrencypairIntradayDownloadLink(final Currencypair currencypair) {
    return DOMAIN_NAME_WITH_VERSION + "data/currency/latest?symbols=" + getCurrencyPairSymbol(currencypair)
        + getApiKeyString(false);
  }

  @Override
  public void updateCurrencyPairLastPrice(final Currencypair currencypair) throws Exception {
    final QuoteCurrencypair quote = objectMapper.readValue(
        new URI(getCurrencypairIntradayDownloadLink(currencypair)).toURL().openStream(), QuoteCurrencypair.class);
    for (QuoteDataCurrencypair data : quote.data[0]) {
      if (data.price != null) {
        data.setValues(currencypair);
      }
    }
  }

  private String getCurrencyPairSymbol(final Currencypair currencypair) {
    return currencypair.getFromCurrency() + currencypair.getToCurrency();
  }

  private static class EODMetaData {
    // public String ticker;
    // public String name;
    // public String timezone_name;
    public EODData[] data;
  }

  private static class EODData {
    public String date;
    public Double open;
    public Double high;
    public Double low;
    public Double close;
    public Long volume;
  }

  private static class QuoteSecurity {
    // public QuoteMeta meta;
    public QuoteDataSecurity[] data;
  }

  private static class QuoteCurrencypair {
    // public QuoteMeta meta;
    public QuoteDataCurrencypair[][] data;
  }

  /**
   * Wrapper types because StockData sends explicit JSON nulls outside trading hours (e.g. previous_close_price), and
   * Jackson 3 fails on null for a primitive. A missing value stays null instead of being stored as 0.
   */
  private static class QuoteData {
    public Double price;
    public Double day_high;
    public Double day_low;
    public Double day_open;
    public Double previous_close_price;

    public void setValues(Securitycurrency<?> securitycurrency) {
      securitycurrency.setSLast(price);
      securitycurrency.setSOpen(day_open);
      securitycurrency.setSLow(day_low);
      securitycurrency.setSHigh(day_high);
      securitycurrency.setSPrevClose(previous_close_price);
      securitycurrency.setSTimestamp(LocalDateTime.now());
    }

  }

  private static class QuoteDataSecurity extends QuoteData {
    // public String ticker;
    public Double day_change;

    public void setValues(Security securitycurrency) {
      super.setValues(securitycurrency);
      securitycurrency.setSChangePercentage(day_change);
    }
  }

  private static class QuoteDataCurrencypair extends QuoteData {
    // public String symbol;
    public Double change_percent;

    public void setValues(Currencypair currencypair) {
      super.setValues(currencypair);
      currencypair.setSChangePercentage(change_percent);
    }
  }

  public static class StockexchangeAllStockdata {
    public List<StockexchangeStockdata> data;
  }

  public static class StockexchangeStockdata {
    public String mic_code;
    public String exchange;
    public String stock_exchange_long;
    public String country;
    public String append;
    public String timezone;
    public String timezone_dst;
    public String timezone_name;
    public byte is_dst;

    @Override
    public String toString() {
      return "StockexchangeStockdata [mic_code=" + mic_code + ", exchange=" + exchange + ", stock_exchange_long="
          + stock_exchange_long + ", country=" + country + ", append=" + append + ", timezone=" + timezone
          + ", timezone_dst=" + timezone_dst + ", timezone_name=" + timezone_name + ", is_dst=" + is_dst + "]";
    }

  }
}
