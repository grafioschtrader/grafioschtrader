package grafioschtrader.connector.securitysearch;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import grafioschtrader.GlobalConstants;
import grafioschtrader.connector.instrument.IFeedConnector.AssetclassCategory;
import grafioschtrader.dto.CurrencypairSearchHit;
import grafioschtrader.dto.OtherListing;
import grafioschtrader.dto.SecurityBaseDataDto;
import grafioschtrader.dto.SecuritySearchCandidateDto;
import grafioschtrader.entities.MicProviderMap;
import grafioschtrader.repository.MicProviderMapRepository;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.DistributionFrequency;
import grafioschtrader.types.IdentityEvidence;
import grafioschtrader.types.SecuritySearchStatus;
import grafioschtrader.types.SpecialInvestmentInstruments;
import grafioschtrader.validation.ISINValidator;
import io.github.bucket4j.Bandwidth;
import tools.jackson.databind.JsonNode;

/**
 * Finds the listings of an ISIN at onvista without a key. onvista is no exchange but quotes an instrument on many
 * trading venues - in particular the German regional exchanges and Milan, which no other provider of the lookup covers.
 *
 * <p>
 * The search takes two requests: {@code instruments/query} names type and onvista id of the instrument, and its
 * snapshot lists every venue with notation ({@code market.idNotation}), exchange code ({@code market.codeExchange},
 * e.g. {@code GER}, {@code STU}, {@code NYS}) and currency. The {@code onvista} rows of {@code mic_provider_map} place
 * an exchange code on a GT stock exchange; venues without row, such as Tradegate or gettex, are skipped. ISIN, currency
 * and MIC count as delivered. A bond's snapshot is requested from {@code bonds/ISIN:…/snapshot}, which adds its terms.
 * </p>
 *
 * <p>
 * The provider instrument id {@code {TYPE}/{id}/eod_history?idNotation={notation}} carries the venue's FactSet notation
 * for comdirect. The ticker is the home symbol on an exchange of the instrument's home country and the onvista symbol
 * elsewhere (Apple: AAPL on Nasdaq, APC in Frankfurt); a bond on a German venue has the WKN as ticker.
 * </p>
 *
 * <p>
 * An index is bound to no exchange, and onvista names its publisher ({@code NGI}, Nasdaq Global Indices) or none at all
 * instead of one. Its official notation is therefore placed on the queried MIC.
 * </p>
 */
@Component
public class OnvistaSecuritySearch extends BaseSecuritySearchProvider
    implements ICurrencypairSearchProvider, IVenueQuoteProvider {

  public static final String PROVIDER_ID = "onvista";

  static final String TYPE_BOND = "BOND";
  static final String TYPE_INDEX = "INDEX";
  private static final String TYPE_CURRENCY = "CURRENCY";
  private static final String GERMANY = "DE";
  private static final Set<AssetclassCategory> COVERED_CATEGORIES = EnumSet.of(AssetclassCategory.CURRENCY_PAIR,
      AssetclassCategory.NON_INVESTABLE_INDICES, AssetclassCategory.EQUITIES, AssetclassCategory.FIXED_INCOME,
      AssetclassCategory.ETF, AssetclassCategory.ISSUER_RISK_PRODUCT);

  private static final String DEFAULT_BASE_URL = "https://api.onvista.de/api/v1/";
  private static final String WEBSITE = "https://www.onvista.de/";
  /** Symbol and name of another listing go to the search service and to a language model. */
  private static final Pattern SYMBOL = Pattern.compile("[A-Z0-9.\\-]{1,12}");
  private static final int MAX_NAME_LENGTH = 100;

  private final MicProviderMapRepository micProviderMapRepository;
  private final String baseUrl;
  private volatile Map<String, String> micByCode;

  @Autowired
  public OnvistaSecuritySearch(MicProviderMapRepository micProviderMapRepository) {
    this(micProviderMapRepository, DEFAULT_BASE_URL, DEFAULT_REQUEST_TIMEOUT);
  }

  /**
   * For tests against a local server: they get a budget of their own instead of the one of {@code api.onvista.de}.
   *
   * @param micProviderMapRepository source of the onvista exchange codes; read once
   * @param baseUrl                  base URL of the onvista API, ending with a slash; tests point it to a local server
   * @param requestTimeout           timeout of a single request
   */
  OnvistaSecuritySearch(MicProviderMapRepository micProviderMapRepository, String baseUrl, Duration requestTimeout) {
    // The security and currency searches share a burst of four requests, then one request per second.
    super(Bandwidth.builder().capacity(4).refillGreedy(4, Duration.ofSeconds(4)).build(), requestTimeout,
        DEFAULT_MAX_TOKEN_WAIT);
    this.micProviderMapRepository = micProviderMapRepository;
    this.baseUrl = baseUrl;
  }

  @Override
  public String getProviderId() {
    return PROVIDER_ID;
  }

  @Override
  public boolean covers(AssetclassType categoryType, SpecialInvestmentInstruments sii) {
    return COVERED_CATEGORIES.stream().anyMatch(category -> category.matches(categoryType, sii));
  }

  @Override
  public boolean supports(SecuritySearchQuery query) {
    return query.hasValidIsin();
  }

  /** onvista quotes a cryptocurrency as instrument of its own on crypto exchanges, without a FactSet notation. */
  @Override
  public boolean coversCurrencypair(boolean cryptocurrency) {
    return !cryptocurrency;
  }

  /**
   * Finds a fiat currency pair with two requests: {@code instruments/query?searchValue={from}{to}} names the pair as
   * {@code CURRENCY} instrument, and its snapshot the notation of the FactSet synthetic rate ({@code @W$}) used by the
   * Consorsbank connector.
   */
  @Override
  public CurrencypairSearchResult searchCurrencypair(String fromCurrency, String toCurrency) {
    return runCurrencypairSearch(fromCurrency, toCurrency, () -> {
      String pair = fromCurrency + toCurrency;
      if (findCurrencypair(
          sendExpectOk(HttpRequest.newBuilder(URI
              .create(baseUrl + "instruments/query?searchValue=" + URLEncoder.encode(pair, StandardCharsets.UTF_8)))),
          pair) == null) {
        return List.of();
      }
      return parseCurrencypairSnapshot(sendExpectOk(HttpRequest.newBuilder(URI.create(baseUrl + "instruments/"
          + TYPE_CURRENCY + "/" + URLEncoder.encode(pair, StandardCharsets.UTF_8) + "/snapshot"))), pair);
    });
  }

  /**
   * Picks the entry of the query answer that is the currency pair itself; the query also returns derivatives on it.
   *
   * @param body the answer of {@code instruments/query}
   * @param pair the two ISO codes without separator, e.g. {@code EURCAD}
   * @return the entry, or null when the answer has no such currency pair
   */
  static JsonNode findCurrencypair(String body, String pair) {
    for (JsonNode entry : OBJECT_MAPPER.readTree(body).path("list")) {
      if (TYPE_CURRENCY.equals(text(entry, "entityType")) && pair.equals(text(entry, "entityValue"))) {
        return entry;
      }
    }
    return null;
  }

  /**
   * Reads the notation of the currency pair from its snapshot: the main quote, otherwise the first one of the list.
   *
   * @param body the snapshot of {@code instruments/CURRENCY/{pair}/snapshot}
   * @param pair the two ISO codes without separator
   * @return one hit, or none when the snapshot names another instrument or no notation
   */
  static List<CurrencypairSearchHit> parseCurrencypairSnapshot(String body, String pair) {
    JsonNode snapshot = OBJECT_MAPPER.readTree(body);
    JsonNode instrument = snapshot.path("instrument");
    if (!TYPE_CURRENCY.equals(text(instrument, "entityType")) || !pair.equals(text(instrument, "entityValue"))) {
      return List.of();
    }
    JsonNode market = snapshot.path("quote").path("market");
    if (text(market, "idNotation") == null) {
      market = snapshot.path("quoteList").path("list").path(0).path("market");
    }
    String notation = text(market, "idNotation");
    return notation == null ? List.of()
        : List.of(new CurrencypairSearchHit(PROVIDER_ID, pair, notation, text(market, "codeExchange"),
            text(instrument, "name")));
  }

  @Override
  protected List<SecuritySearchCandidateDto> fetchCandidates(SecuritySearchQuery query) throws Exception {
    String snapshot = requestSnapshot(query.isin());
    return snapshot == null ? List.of() : parseSnapshot(snapshot, query.isin(), query.mic(), getMicByCode());
  }

  /** The snapshot of the instrument with all its venues, null when onvista does not know the ISIN. */
  private String requestSnapshot(String isin) throws IOException, InterruptedException {
    JsonNode instrument = findInstrument(requestQuery(isin), isin);
    return instrument == null ? null : requestSnapshot(instrument, isin);
  }

  private String requestSnapshot(JsonNode instrument, String isin) throws IOException, InterruptedException {
    return sendExpectOk(HttpRequest.newBuilder(URI.create(snapshotUrl(instrument, isin))));
  }

  private String requestQuery(String isin) throws IOException, InterruptedException {
    return sendExpectOk(HttpRequest.newBuilder(
        URI.create(baseUrl + "instruments/query?searchValue=" + URLEncoder.encode(isin, StandardCharsets.UTF_8))));
  }

  /** onvista has a code of its own for every exchange, so the preferred MIC is not needed. */
  @Override
  public VenueQuoteResult venueQuotes(String isin, String preferredMic) {
    return runVenueQuotes(isin, () -> {
      String query = requestQuery(isin);
      JsonNode instrument = findInstrument(query, isin);
      return instrument == null
          ? new VenueQuoteResult(PROVIDER_ID, SecuritySearchStatus.NO_MATCH, List.of(), findOtherListing(query))
          : VenueQuoteResult.of(PROVIDER_ID, parseVenues(requestSnapshot(instrument, isin), isin, getMicByCode()));
    });
  }

  /**
   * The security onvista names for a replaced ISIN. onvista answers the former ISIN of a share with its present one,
   * while it knows nothing of an ISIN that was never its own.
   *
   * @param body the answer of {@code instruments/query} for an ISIN it does not contain
   * @return the listing, null unless the answer is a single security with a valid ISIN
   */
  static OtherListing findOtherListing(String body) {
    JsonNode list = OBJECT_MAPPER.readTree(body).path("list");
    JsonNode entry = list.path(0);
    String isin = text(entry, "isin");
    if (list.size() != 1 || isin == null || !new ISINValidator().isValid(isin, null)
        || TYPE_INDEX.equals(text(entry, "entityType"))
        || OnvistaInstrumentTypeMapper.map(text(entry, "entityType")).isEmpty()) {
      return null;
    }
    String symbol = text(entry, "homeSymbol");
    String name = text(entry, "name");
    String url = text(entry.path("urls"), "WEBSITE");
    return new OtherListing(PROVIDER_ID, isin, symbol != null && SYMBOL.matcher(symbol).matches() ? symbol : null,
        name == null ? null : StringUtils.abbreviate(StringUtils.normalizeSpace(name), MAX_NAME_LENGTH),
        url != null && url.startsWith(WEBSITE) ? url : null);
  }

  /**
   * Converts the snapshot into one entry per trading venue, those without a GT stock exchange included.
   *
   * @param body      the snapshot
   * @param isin      the queried ISIN
   * @param micByCode GT MIC per onvista exchange code
   * @return the venues, none when the snapshot names another instrument
   */
  static List<VenueQuote> parseVenues(String body, String isin, Map<String, String> micByCode) {
    JsonNode snapshot = OBJECT_MAPPER.readTree(body);
    List<VenueQuote> venues = new ArrayList<>();
    if (!isin.equals(text(snapshot.path("instrument"), "isin"))) {
      return venues;
    }
    for (JsonNode quote : snapshot.path("quoteList").path("list")) {
      String code = text(quote.path("market"), "codeExchange");
      if (isTradingVenue(code)) {
        venues.add(
            new VenueQuote(code, text(quote.path("market"), "name"), micByCode.get(code), text(quote, "isoCurrency"),
                date(text(quote, "datetimeLast")), number(quote.path("last")), number(quote.path("volume4Weeks"))));
      }
    }
    return venues;
  }

  private static Double number(JsonNode value) {
    return value.isNumber() ? value.asDouble() : null;
  }

  /**
   * Picks the entry of the query answer that names the ISIN; a search for an ISIN may also return derivatives on it.
   *
   * @param body the answer of {@code instruments/query}
   * @param isin the queried ISIN
   * @return the entry, or null when none names the ISIN
   */
  static JsonNode findInstrument(String body, String isin) {
    for (JsonNode entry : OBJECT_MAPPER.readTree(body).path("list")) {
      if (isin.equals(text(entry, "isin")) && text(entry, "entityType") != null && text(entry, "entityValue") != null) {
        return entry;
      }
    }
    return null;
  }

  private String snapshotUrl(JsonNode instrument, String isin) {
    String type = text(instrument, "entityType");
    return TYPE_BOND.equals(type)
        ? baseUrl + "bonds/ISIN:" + URLEncoder.encode(isin, StandardCharsets.UTF_8) + "/snapshot"
        : baseUrl + "instruments/" + type + "/" + text(instrument, "entityValue") + "/snapshot";
  }

  /**
   * Converts the snapshot into one candidate per venue on a GT stock exchange. An index gives one candidate, its
   * official notation on the queried MIC; the notations of banks that merely indicate a price are left out.
   *
   * @param body       the snapshot
   * @param isin       the queried ISIN
   * @param queriedMic MIC of the query, may be null
   * @param micByCode  GT MIC per onvista exchange code
   * @return the candidates
   */
  static List<SecuritySearchCandidateDto> parseSnapshot(String body, String isin, String queriedMic,
      Map<String, String> micByCode) {
    JsonNode snapshot = OBJECT_MAPPER.readTree(body);
    JsonNode instrument = snapshot.path("instrument");
    String type = text(instrument, "entityType");
    String id = text(instrument, "entityValue");
    List<SecuritySearchCandidateDto> candidates = new ArrayList<>();
    if (type == null || id == null || !isin.equals(text(instrument, "isin"))) {
      return candidates;
    }
    String homeCountry = isin.substring(0, 2);
    for (JsonNode quote : snapshot.path("quoteList").path("list")) {
      JsonNode market = quote.path("market");
      String notation = text(market, "idNotation");
      if (TYPE_INDEX.equals(type) && !id.equals(notation)) {
        continue;
      }
      String mic = TYPE_INDEX.equals(type) && queriedMic != null ? queriedMic
          : micByCode.get(text(market, "codeExchange"));
      if (mic == null || notation == null) {
        continue;
      }
      String currency = text(quote, "isoCurrency");
      candidates.add(new SecuritySearchCandidateDto(PROVIDER_ID,
          ticker(instrument, type, text(market, "isoCountry"), homeCountry),
          type + "/" + id + "/eod_history?idNotation=" + notation, text(market, "codeExchange"), isin,
          IdentityEvidence.RETURNED, currency, currency == null ? IdentityEvidence.UNKNOWN : IdentityEvidence.RETURNED,
          mic, IdentityEvidence.RETURNED, text(instrument, "name"), type));
    }
    return candidates;
  }

  /**
   * The ticker of a venue: for a bond on a German venue the WKN, the German identifier Deutsche Börse also shows;
   * otherwise the home symbol in the home country of the ISIN and the onvista symbol elsewhere. A bond on a foreign
   * venue usually has neither, e.g. on SIX, whose own ticker (FON25) the SIX row supplies.
   */
  private static String ticker(JsonNode instrument, String type, String marketCountry, String homeCountry) {
    if (TYPE_BOND.equals(type) && GERMANY.equals(marketCountry)) {
      return text(instrument, "wkn");
    }
    String home = text(instrument, "homeSymbol");
    return home != null && homeCountry.equals(marketCountry) ? home : text(instrument, "symbol");
  }

  @Override
  public boolean supportsBaseData(SecuritySearchCandidateDto candidate) {
    return PROVIDER_ID.equals(candidate.providerId()) && candidate.providerInstrumentId() != null;
  }

  /** A bond's terms come from its snapshot; everything else is the search hit itself. */
  @Override
  protected SecurityBaseDataDto fetchBaseData(SecuritySearchCandidateDto candidate, Locale locale) throws Exception {
    JsonNode bond = TYPE_BOND.equals(candidate.providerInstrumentType())
        ? OBJECT_MAPPER.readTree(
            sendExpectOk(HttpRequest.newBuilder(URI.create(baseUrl + "bonds/ISIN:" + candidate.isin() + "/snapshot"))))
        : null;
    return toBaseData(candidate, bond);
  }

  /**
   * Builds the master data of a listing.
   *
   * @param candidate the listing
   * @param bond      the bond snapshot, or null for any other instrument
   * @return the master data
   */
  static SecurityBaseDataDto toBaseData(SecuritySearchCandidateDto candidate, JsonNode bond) {
    Map<String, String> attributes = new LinkedHashMap<>();
    attributes.put("type", candidate.providerInstrumentType());
    attributes.put("exchange", candidate.providerExchangeCode());
    LocalDate activeFrom = null;
    LocalDate activeTo = null;
    Integer denomination = null;
    DistributionFrequency frequency = null;
    String issuerCountry = null;
    if (bond != null) {
      JsonNode details = bond.path("bondsDetails");
      JsonNode base = bond.path("bondsBaseData");
      activeTo = date(text(base, "datetimeMaturity"));
      activeFrom = date(text(base, "datetimeEmission"));
      LocalDate oldest = LocalDate.parse(GlobalConstants.OLDEST_TRADING_DAY);
      if (activeFrom != null && activeFrom.isBefore(oldest)) {
        activeFrom = oldest;
      }
      denomination = wholeAmount(details.path("nominal"));
      frequency = couponFrequency(text(base, "nameCouponPeriod"));
      issuerCountry = text(bond.path("bondsIssuer"), "isoCountry");
      putIfPresent(attributes, "coupon", text(details, "coupon"));
      putIfPresent(attributes, "typeCoupon", text(details, "nameTypeCoupon"));
      putIfPresent(attributes, "issuer", text(bond.path("bondsIssuer"), "name"));
      putIfPresent(attributes, "couponPeriod", text(base, "nameCouponPeriod"));
    }
    return new SecurityBaseDataDto(PROVIDER_ID, candidate.providerInstrumentId(), candidate.isin(),
        candidate.currency(), candidate.mic(), candidate.name(), candidate.providerSymbol(), issuerCountry, activeFrom,
        activeTo, frequency, denomination, null, null, null, null, attributes);
  }

  /**
   * Maps the coupon period of a bond as onvista names it in German.
   *
   * @param name e.g. {@code Jahr}, {@code 6 Monate}, {@code 3 Monate}, {@code Monat}; may be null
   * @return the frequency, or null for a period without counterpart
   */
  static DistributionFrequency couponFrequency(String name) {
    if (name == null) {
      return null;
    }
    return switch (name.strip().toLowerCase(Locale.ROOT)) {
    case "jahr", "12 monate" -> DistributionFrequency.DF_YEAR;
    case "6 monate", "halbjahr" -> DistributionFrequency.DF_SEMI_ANNUAL;
    case "3 monate", "quartal" -> DistributionFrequency.DF_QUARTERLY;
    case "monat", "1 monat" -> DistributionFrequency.DF_MONTHLY;
    default -> null;
    };
  }

  private Map<String, String> getMicByCode() {
    Map<String, String> mapping = micByCode;
    if (mapping == null) {
      mapping = new HashMap<>();
      for (MicProviderMap row : micProviderMapRepository.findByIdProviderMic_IdProvider(PROVIDER_ID)) {
        mapping.put(row.getCodeProvider(), row.getIdProviderMic().getMic());
      }
      micByCode = mapping;
    }
    return mapping;
  }

  /** The date part of an onvista time stamp such as {@code 2034-02-15T12:00:00.000+00:00}. */
  private static LocalDate date(String value) {
    try {
      return value == null || value.length() < 10 ? null : LocalDate.parse(value.substring(0, 10));
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  private static Integer wholeAmount(JsonNode value) {
    if (!value.isNumber()) {
      return null;
    }
    double amount = value.asDouble();
    return amount >= 1 && amount == Math.rint(amount) && amount <= Integer.MAX_VALUE ? (int) amount : null;
  }

  private static void putIfPresent(Map<String, String> attributes, String key, String value) {
    if (value != null) {
      attributes.put(key, value);
    }
  }

  private static String text(JsonNode node, String field) {
    JsonNode value = node.path(field);
    return value.isMissingNode() || value.isNull() || value.asString().isBlank() ? null : value.asString().trim();
  }
}
