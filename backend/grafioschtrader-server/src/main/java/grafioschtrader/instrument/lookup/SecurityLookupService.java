package grafioschtrader.instrument.lookup;

import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import grafioschtrader.GlobalConstants;
import grafioschtrader.connector.instrument.IFeedConnector;
import grafioschtrader.connector.instrument.IFeedConnector.FeedSupport;
import grafioschtrader.connector.instrument.generic.CashCh;
import grafioschtrader.connector.instrument.generic.GenericFeedConnectorFactory;
import grafioschtrader.connector.securitysearch.BivaSecuritySearch;
import grafioschtrader.connector.securitysearch.BoursoramaInstrumentTypeMapper;
import grafioschtrader.connector.securitysearch.BoursoramaSecuritySearch;
import grafioschtrader.connector.securitysearch.ConsorsbankInstrumentTypeMapper;
import grafioschtrader.connector.securitysearch.ConsorsbankSecuritySearch;
import grafioschtrader.connector.securitysearch.EodhdInstrumentTypeMapper;
import grafioschtrader.connector.securitysearch.EodhdSecuritySearch;
import grafioschtrader.connector.securitysearch.EuronextInstrumentTypeMapper;
import grafioschtrader.connector.securitysearch.EuronextSecuritySearch;
import grafioschtrader.connector.securitysearch.ISecuritySearchProvider;
import grafioschtrader.connector.securitysearch.IndexName;
import grafioschtrader.connector.securitysearch.InstrumentType;
import grafioschtrader.connector.securitysearch.NasdaqNordicSecuritySearch;
import grafioschtrader.connector.securitysearch.OnvistaInstrumentTypeMapper;
import grafioschtrader.connector.securitysearch.OnvistaSecuritySearch;
import grafioschtrader.connector.securitysearch.OpenFigiInstrumentTypeMapper;
import grafioschtrader.connector.securitysearch.OpenFigiSecuritySearch;
import grafioschtrader.connector.securitysearch.SearchCandidateMatcher;
import grafioschtrader.connector.securitysearch.SecurityBaseDataResult;
import grafioschtrader.connector.securitysearch.SecuritySearchQuery;
import grafioschtrader.connector.securitysearch.SecuritySearchResult;
import grafioschtrader.connector.securitysearch.SecuritySearchService;
import grafioschtrader.connector.securitysearch.SixInstrumentTypeMapper;
import grafioschtrader.connector.securitysearch.SixSecuritySearch;
import grafioschtrader.connector.securitysearch.ViennaInstrumentTypeMapper;
import grafioschtrader.connector.securitysearch.ViennaSecuritySearch;
import grafioschtrader.connector.securitysearch.XetraInstrumentTypeMapper;
import grafioschtrader.connector.securitysearch.XetraSecuritySearch;
import grafioschtrader.connector.yahoo.YahooHelper;
import grafioschtrader.connector.yahoo.YahooInstrumentTypeMapper;
import grafioschtrader.dto.ConnectorAlternativeDto;
import grafioschtrader.dto.SecurityBaseDataDto;
import grafioschtrader.dto.SecurityLookupCandidateDto;
import grafioschtrader.dto.SecurityLookupHint;
import grafioschtrader.dto.SecurityLookupResponse;
import grafioschtrader.dto.SecurityLookupResponse.ProviderStatus;
import grafioschtrader.dto.SecuritySearchCandidateDto;
import grafioschtrader.entities.Assetclass;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.repository.AssetclassJpaRepository;
import grafioschtrader.repository.StockexchangeJpaRepository;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.ConnectorProbeStatus;
import grafioschtrader.types.DistributionFrequency;
import grafioschtrader.types.SecuritySearchStatus;
import grafioschtrader.types.SpecialInvestmentInstruments;

/**
 * Proposes the data of a security that is being created from ISIN, currency, exchange and the asset class the user
 * chose. It searches the data providers that cover the chosen type at that exchange, fetches the master data of every
 * listing that does not contradict the query, and offers per feed the connectors that can serve the listing - each with
 * the URL extension the connector derives itself and the outcome of a trial request.
 *
 * <p>
 * The asset class is the user's choice and is not derived: a region read from the provider data would be wrong for
 * every fifth to third security. The type the provider reports serves as a plausibility check instead; a listing whose
 * type contradicts the choice is flagged, not dropped.
 * </p>
 *
 * <p>
 * Nothing is written: the probes run on a transient security that is never saved, and the user copies the chosen values
 * into the security form, which is saved through the normal dialog and its validation. Every provider and every probe
 * runs under a deadline; a failure becomes a status and never discards the results of the others.
 * </p>
 *
 * <p>
 * SIX, Deutsche Börse (Xetra, Frankfurt), Wiener Börse, Euronext, Yahoo, EODHD (with an API key), onvista, Boursorama,
 * Consorsbank, BIVA and Nasdaq Nordic (only for their stock exchange hyperlink) and OpenFIGI are searched
 * ({@link #LOOKUP_PROVIDERS}), each only when it covers the exchange and the chosen type - decided by the price
 * connector of the same data source ({@link ISecuritySearchProvider#getFeedConnectorShortId()}) or by the provider
 * itself; only listings on the queried exchange in the queried currency are kept, the currency of a Yahoo listing being
 * confirmed by its master data. The same listing found by several providers is merged by {@link LookupListingMerger};
 * OpenFIGI only supplements it, e.g. with the ticker of a Frankfurt listing. The connectors offered are not limited to
 * these providers: DivvyDiary, for example, needs only the ISIN.
 * </p>
 *
 * <p>
 * What the lookup cannot resolve is reported as hints ({@link LookupHints}): providers that found the instrument only
 * on another exchange, failed providers, and fields of a listing that no provider delivered.
 * </p>
 */
@Service
public class SecurityLookupService {

  private static final Logger log = LoggerFactory.getLogger(SecurityLookupService.class);

  /** Source of a field that a rule derived rather than a provider delivered. */
  static final String DERIVED_SOURCE = "derived";

  /**
   * Provider id and field source of the candidate built from the query alone, when no provider lists the instrument on
   * the queried exchange.
   */
  static final String QUERY_ONLY_SOURCE = "query";

  /** Providers asked by the lookup. */
  static final Set<String> LOOKUP_PROVIDERS = Set.of(SixSecuritySearch.PROVIDER_ID, XetraSecuritySearch.PROVIDER_ID,
      ViennaSecuritySearch.PROVIDER_ID, EuronextSecuritySearch.PROVIDER_ID, YahooHelper.YAHOO,
      EodhdSecuritySearch.PROVIDER_ID, OnvistaSecuritySearch.PROVIDER_ID, BoursoramaSecuritySearch.PROVIDER_ID,
      ConsorsbankSecuritySearch.PROVIDER_ID, BivaSecuritySearch.PROVIDER_ID, NasdaqNordicSecuritySearch.PROVIDER_ID,
      OpenFigiSecuritySearch.PROVIDER_ID);

  private static final Duration SEARCH_DEADLINE = Duration.ofSeconds(20);
  /**
   * The history probe requests the whole history GT loads for a new security. Connectors such as Xetra need several
   * requests to read it, so the deadline equals that of the currency pair lookup.
   */
  private static final Duration PROBE_DEADLINE = Duration.ofSeconds(45);

  private final SecuritySearchService securitySearchService;
  private final List<ISecuritySearchProvider> providers;
  /** Read once per lookup, so that generic connectors activated or changed after the start take part. */
  private final Supplier<List<IFeedConnector>> feedConnectors;
  private final ConnectorProbe connectorProbe;
  private final AssetclassJpaRepository assetclassJpaRepository;
  private final StockexchangeJpaRepository stockexchangeJpaRepository;

  /**
   * Creates the service with the programmed connectors injected by Spring and the generic connectors of the factory,
   * which are read anew at every lookup.
   *
   * @param genericFeedConnectorFactory lazy, because the factory reaches the instrument services
   */
  @Autowired
  public SecurityLookupService(SecuritySearchService securitySearchService, List<ISecuritySearchProvider> providers,
      List<IFeedConnector> feedConnectors, @Lazy GenericFeedConnectorFactory genericFeedConnectorFactory,
      ConnectorProbe connectorProbe, AssetclassJpaRepository assetclassJpaRepository,
      StockexchangeJpaRepository stockexchangeJpaRepository) {
    this(securitySearchService, providers,
        GenericFeedConnectorFactory.withRegisteredConnectors(feedConnectors, genericFeedConnectorFactory),
        connectorProbe, assetclassJpaRepository, stockexchangeJpaRepository);
  }

  /**
   * Creates the service with a source of connectors that is read once at the start of every lookup.
   *
   * @param feedConnectors supplies all connectors, programmed and generic
   */
  SecurityLookupService(SecuritySearchService securitySearchService, List<ISecuritySearchProvider> providers,
      Supplier<List<IFeedConnector>> feedConnectors, ConnectorProbe connectorProbe,
      AssetclassJpaRepository assetclassJpaRepository, StockexchangeJpaRepository stockexchangeJpaRepository) {
    this.securitySearchService = securitySearchService;
    this.providers = List.copyOf(providers);
    this.feedConnectors = feedConnectors;
    this.connectorProbe = connectorProbe;
    this.assetclassJpaRepository = assetclassJpaRepository;
    this.stockexchangeJpaRepository = stockexchangeJpaRepository;
  }

  /**
   * Looks up the listings of an instrument.
   *
   * @param isin             ISIN of the instrument; must be syntactically valid
   * @param currency         trading currency
   * @param mic              MIC of the exchange the security is created on
   * @param ticker           ticker entered in the form, may be null; a fallback search term for providers that know an
   *                         ISIN only for another listing
   * @param idAssetClass     asset class chosen in the form
   * @param locale           language of the user, used for links to pages offered in several languages
   * @param tickerInFallback true when the ticker belongs to the instrument for sure, e.g. because the user typed it, so
   *                         that the fallback without any listing may derive URL extensions from it; false for a ticker
   *                         of unconfirmed origin, e.g. that of the predecessor of an ISIN change
   * @return candidates and the status of every provider that was asked
   * @throws IllegalArgumentException when the asset class does not exist
   */
  public SecurityLookupResponse lookup(String isin, String currency, String mic, String ticker, Integer idAssetClass,
      Locale locale, boolean tickerInFallback) {
    return lookup(isin, currency, mic, ticker, idAssetClass, locale, tickerInFallback, null);
  }

  /** The optional exchange ID identifies the selected market even when it has no MIC. */
  public SecurityLookupResponse lookup(String isin, String currency, String mic, String ticker, Integer idAssetClass,
      Locale locale, boolean tickerInFallback, Integer idStockexchange) {
    Assetclass assetclass = assetclassJpaRepository.findById(idAssetClass)
        .orElseThrow(() -> new IllegalArgumentException("Unknown asset class " + idAssetClass));
    return lookup(isin, currency, mic, ticker, assetclass, locale, tickerInFallback, idStockexchange);
  }

  /**
   * Looks up the listings of an instrument of the given asset class.
   *
   * @param assetclass asset class chosen in the form; its type and financial instrument select providers and connectors
   * @see #lookup(String, String, String, String, Integer, Locale, boolean)
   */
  SecurityLookupResponse lookup(String isin, String currency, String mic, String ticker, Assetclass assetclass,
      Locale locale, boolean tickerInFallback) {
    return lookup(isin, currency, mic, ticker, assetclass, locale, tickerInFallback, null);
  }

  /**
   * Searches and probes the connectors of a stored security for the requested feeds: those the lookup finds for its
   * ISIN, exchange and currency, and further known addresses. On an exchange without a MIC only listings without a MIC
   * count, because any other one belongs to another exchange.
   *
   * @param security  the security, with a valid ISIN, its exchange and its asset class
   * @param requested the feeds to probe, any of history, intraday and dividend
   * @param known     addresses to probe as well; one of a connector that is unknown or not activated here is left out
   * @return the connectors that delivered data
   */
  public DeliveringConnectors deliveringConnectors(Security security, Set<FeedSupport> requested,
      List<DeliveringConnectors.KnownAddress> known) {
    DeliveryProbe probe = new DeliveryProbe(requested);
    SecurityLookupService lookup = new SecurityLookupService(securitySearchService, providers, feedConnectors, probe,
        assetclassJpaRepository, stockexchangeJpaRepository);
    Stockexchange stockexchange = security.getStockexchange();
    String mic = stockexchange.getMic();
    List<SecurityLookupCandidateDto> candidates = lookup
        .lookup(security.getIsin(), security.getCurrency(), mic, security.getTickerSymbol(), security.getAssetClass(),
            Locale.ENGLISH, true, stockexchange.getIdStockexchange())
        .candidates().stream().filter(c -> !c.instrumentTypeMismatch() && (mic != null || c.mic() == null)).toList();
    Map<FeedSupport, List<ConnectorAlternativeDto>> found = new EnumMap<>(FeedSupport.class);
    found.put(FeedSupport.FS_HISTORY, candidates.stream().flatMap(c -> c.historyConnectors().stream()).toList());
    found.put(FeedSupport.FS_INTRA, candidates.stream().flatMap(c -> c.intraConnectors().stream()).toList());
    found.put(FeedSupport.FS_DIVIDEND, candidates.stream().flatMap(c -> c.dividendConnectors().stream()).toList());
    Map<FeedSupport, List<ConnectorAlternativeDto>> further = lookup.probeKnown(security, known, found);
    Function<FeedSupport, Stream<ConnectorAlternativeDto>> all = feedSupport -> Stream
        .concat(found.get(feedSupport).stream(), further.getOrDefault(feedSupport, List.of()).stream());
    Function<FeedSupport, List<ConnectorAlternativeDto>> delivering = all.andThen(SecurityLookupService::delivering);
    return new DeliveringConnectors(
        delivering.apply(FeedSupport.FS_HISTORY).stream()
            .map(a -> new DeliveringConnectors.HistoryConnector(a, probe.historyOf(a))).toList(),
        delivering.apply(FeedSupport.FS_INTRA), delivering.apply(FeedSupport.FS_DIVIDEND).stream()
            .map(a -> new DeliveringConnectors.DividendConnector(a, probe.dividendsOf(a))).toList(),
        DeliveringConnectors.unanswered(all.apply(FeedSupport.FS_HISTORY)),
        DeliveringConnectors.unanswered(all.apply(FeedSupport.FS_DIVIDEND)));
  }

  /**
   * Probes known intraday addresses of a stored security without searching for further ones.
   *
   * @param security the security, with its exchange and its asset class
   * @param known    the intraday addresses; one of a connector that is unknown or not activated here is left out
   * @return the connectors that delivered a price
   */
  public List<ConnectorAlternativeDto> deliveringIntraday(Security security,
      List<DeliveringConnectors.KnownAddress> known) {
    return delivering(probeKnown(security, known, Map.of()).getOrDefault(FeedSupport.FS_INTRA, List.of()).stream());
  }

  /** Probes the known addresses the lookup has not tried itself. */
  private Map<FeedSupport, List<ConnectorAlternativeDto>> probeKnown(Security security,
      List<DeliveringConnectors.KnownAddress> known, Map<FeedSupport, List<ConnectorAlternativeDto>> found) {
    Map<FeedSupport, List<PlannedProbe>> planned = new EnumMap<>(FeedSupport.class);
    List<IFeedConnector> connectors = feedConnectors.get();
    for (DeliveringConnectors.KnownAddress address : known) {
      if (found.getOrDefault(address.feedSupport(), List.of()).stream()
          .noneMatch(a -> a.idConnector().equals(address.idConnector())
              && Objects.equals(a.urlExtension(), address.urlExtension()))) {
        connectors.stream().filter(fc -> fc.getID().equals(address.idConnector()) && fc.isActivated()).findFirst()
            .ifPresent(fc -> planned.computeIfAbsent(address.feedSupport(), _ -> new ArrayList<>())
                .add(new PlannedProbe(fc, address.urlExtension())));
      }
    }
    if (planned.isEmpty()) {
      return Map.of();
    }
    Assetclass assetclass = security.getAssetClass();
    SecurityBaseDataDto baseData = new SecurityBaseDataDto(QUERY_ONLY_SOURCE, security.getIsin(), security.getIsin(),
        security.getCurrency(), security.getStockexchange().getMic(), security.getName(), security.getTickerSymbol(),
        null, security.getActiveFromDate(), security.getActiveToDate(), null, null, null, null, null, null, Map.of());
    return connectorAlternatives(planned, baseData, security.getStockexchange(), assetclass.getCategoryType(),
        assetclass.getSpecialInvestmentInstrument());
  }

  /** The alternatives that delivered data, each address once. */
  private static List<ConnectorAlternativeDto> delivering(Stream<ConnectorAlternativeDto> alternatives) {
    Set<List<String>> seen = new HashSet<>();
    return alternatives.filter(
        a -> a.probeStatus() == ConnectorProbeStatus.OK && seen.add(Arrays.asList(a.idConnector(), a.urlExtension())))
        .toList();
  }

  private SecurityLookupResponse lookup(String isin, String currency, String mic, String ticker, Assetclass assetclass,
      Locale locale, boolean tickerInFallback, Integer idStockexchange) {
    List<IFeedConnector> registered = feedConnectors.get();
    List<IFeedConnector> fundConnectors = registered.stream()
        .filter(fc -> CashCh.SHORT_ID.equals(fc.getShortID()) && fc.isActivated()).toList();
    SecuritySearchQuery query = SecuritySearchQuery.of(isin, currency, mic, ticker);
    // The listing key of cash.ch can be derived for SIX and, below, for the fund market only.
    List<IFeedConnector> connectors = GlobalConstants.STOCK_EX_MIC_SIX.equals(query.mic()) ? registered
        : registered.stream().filter(fc -> !CashCh.SHORT_ID.equals(fc.getShortID())).toList();
    Stockexchange stockexchange = query.mic() == null ? null
        : stockexchangeJpaRepository.findByMic(query.mic()).orElse(null);
    ChosenType chosen = new ChosenType(assetclass.getIdAssetClass(), assetclass.getCategoryType(),
        assetclass.getSpecialInvestmentInstrument());
    FeedApplicability applicable = feedApplicability(chosen, stockexchange);
    Set<String> covering = coveringProviders(connectors, query.mic(), stockexchange, chosen);
    List<SecuritySearchResult> results = new ArrayList<>(
        withoutOtherTypes(securitySearchService.search(query, covering, SEARCH_DEADLINE), chosen));
    List<LookupListing> listings = collectListings(results, query, locale);
    List<SecuritySearchResult> indexSearch = searchIndexByCodeOrName(query, chosen, covering, listings);
    if (!indexSearch.isEmpty()) {
      Set<String> repeated = indexSearch.stream().map(SecuritySearchResult::providerId).collect(Collectors.toSet());
      results.removeIf(r -> repeated.contains(r.providerId()));
      results.addAll(indexSearch);
      listings.addAll(collectListings(indexSearch, query, locale));
    }
    List<ProviderStatus> providerStatus = results.stream()
        .map(r -> new ProviderStatus(r.providerId(), r.status(), r.detail())).toList();
    // SWF is a provider market, not a MIC. Keep exchange listings separate even for the same ISIN.
    Stockexchange fundMarket = fundConnectors.isEmpty() || idStockexchange == null || query.mic() != null ? null
        : stockexchangeJpaRepository.findById(idStockexchange).filter(exchange -> CashCh.isNavEligible(query.isin(),
            query.currency(), exchange, chosen.categoryType(), chosen.sii())).orElse(null);
    List<SecurityLookupCandidateDto> candidates = new ArrayList<>();
    boolean fundListingFound = false;
    for (LookupListing listing : LookupListingMerger.merge(listings)) {
      boolean fundListing = fundMarket != null && !fundListingFound && matchesFundListing(listing, query, chosen);
      candidates.add(createCandidate(fundListing ? registered : connectors, listing, query.isin(), query.mic(),
          fundListing ? fundMarket : stockexchange, chosen, applicable, locale));
      fundListingFound |= fundListing;
    }
    if (fundMarket != null && !fundListingFound) {
      queryOnlyCandidate(fundConnectors, query, fundMarket, chosen, applicable, locale, tickerInFallback)
          .ifPresent(candidates::add);
    } else if (candidates.isEmpty() && query.mic() != null) {
      queryOnlyCandidate(connectors, query, stockexchange, chosen, applicable, locale, tickerInFallback)
          .ifPresent(candidates::add);
    }
    return new SecurityLookupResponse(candidates, providerStatus, applicable.dividend(), applicable.split(),
        LookupHints.queryHints(results, query.mic(), candidates.isEmpty()));
  }

  private static boolean matchesFundListing(LookupListing listing, SecuritySearchQuery query, ChosenType chosen) {
    SecuritySearchCandidateDto candidate = listing.candidate();
    return candidate.mic() == null && (candidate.isin() == null || query.isin().equals(candidate.isin()))
        && !contradictsCurrency(candidate, query.currency())
        && listing.providerBaseData().stream()
            .allMatch(data -> data.mic() == null && (data.isin() == null || query.isin().equals(data.isin()))
                && (data.currency() == null || query.currency().equals(data.currency())))
        && query.currency().equals(listing.baseData().currency())
        && !contradictsChosenType(listing.instrumentType(), chosen)
        && listing.instrumentType().map(type -> type.specialInvestmentInstrument() == chosen.sii()).orElse(true);
  }

  /** Keeps the listings on the queried exchange in the queried currency, each with its master data. */
  private List<LookupListing> collectListings(List<SecuritySearchResult> results, SecuritySearchQuery query,
      Locale locale) {
    List<LookupListing> listings = new ArrayList<>();
    for (SecuritySearchResult result : results) {
      for (SecuritySearchCandidateDto candidate : result.candidates()) {
        if (isOnQueriedMic(candidate, query.mic()) && !contradictsCurrency(candidate, query.currency())) {
          LookupListing listing = toListing(candidate, query.mic(), locale);
          if (query.currency() == null || listing.baseData().currency() == null
              || sameCurrency(query.currency(), listing.baseData().currency())) {
            listings.add(listing);
          }
        }
      }
    }
    return listings;
  }

  /** Providers that find an index by its code when its ISIN is unknown to them. */
  private static final Set<String> INDEX_CODE_PROVIDERS = Set.of(YahooHelper.YAHOO, EodhdSecuritySearch.PROVIDER_ID);
  /** Upper bound of the index names Yahoo is asked with, as its request budget is small. */
  private static final int MAX_INDEX_NAMES = 3;

  /**
   * Drops the hits that cannot be the chosen index: a provider that does not know the ISIN and is searched by the
   * ticker answers {@code COMP}, the code of the NASDAQ Composite, with the share Compass. A hit that names the ISIN stays,
   * so that a wrongly chosen asset class is still reported. For any other asset class nothing is dropped.
   */
  private static List<SecuritySearchResult> withoutOtherTypes(List<SecuritySearchResult> results, ChosenType chosen) {
    if (!chosen.isIndex()) {
      return results;
    }
    Predicate<SecuritySearchCandidateDto> possible = c -> c.isin() != null && c.isinEvidence().isEstablished()
        || !contradictsChosenType(deriveInstrumentType(c, fromSearchCandidate(c, c.mic())), chosen);
    return results.stream().map(r -> {
      List<SecuritySearchCandidateDto> candidates = r.candidates().stream().filter(possible).toList();
      SecuritySearchStatus status = r.status() == SecuritySearchStatus.OK && candidates.isEmpty()
          ? SecuritySearchStatus.NO_MATCH
          : r.status();
      return new SecuritySearchResult(r.providerId(), status, candidates, r.rejectedCandidates(), r.detail(),
          r.otherMicCandidates().stream().filter(possible).toList());
    }).toList();
  }

  /**
   * Yahoo finds no index by its ISIN, EODHD only some, and an index symbol cannot be derived from the code either
   * ({@code ^GSPC} for the S&P 500). When an index was chosen and another provider - onvista, Boursorama, Nasdaq Nordic
   * or the EODHD index list, for instance - delivered its code or name, Yahoo and EODHD are asked once more if they
   * found nothing; their answers replace the first ones. EODHD is asked only with a new code. Yahoo is asked with every
   * distinct name until it finds the index, as providers name one differently ({@code Dow Jones} and
   * {@code Dow Jones Industrial Average}); names of listings that carry the ISIN come first.
   *
   * @return the results of the second search, empty when it does not apply
   */
  private List<SecuritySearchResult> searchIndexByCodeOrName(SecuritySearchQuery query, ChosenType chosen,
      Set<String> covering, List<LookupListing> listings) {
    if (!chosen.isIndex()) {
      return List.of();
    }
    Set<String> missing = INDEX_CODE_PROVIDERS.stream().filter(covering::contains)
        .filter(id -> listings.stream().noneMatch(l -> l.providerIds().contains(id)))
        .collect(Collectors.toCollection(HashSet::new));
    String code = listings.stream().map(l -> l.baseData().tickerSymbol())
        .filter(t -> t != null && !t.isBlank() && !t.equalsIgnoreCase(query.ticker())).findFirst().orElse(null);
    List<String> names = indexNames(listings);
    Map<String, SecuritySearchResult> found = new LinkedHashMap<>();
    if (code != null && missing.remove(EodhdSecuritySearch.PROVIDER_ID)) {
      searchIndex(query, code, null, EodhdSecuritySearch.PROVIDER_ID, chosen, found);
    }
    if (missing.contains(YahooHelper.YAHOO)) {
      if (names.isEmpty() && code != null) {
        searchIndex(query, code, null, YahooHelper.YAHOO, chosen, found);
      }
      for (String name : names) {
        if (searchIndex(query, code == null ? query.ticker() : code, name, YahooHelper.YAHOO, chosen, found)) {
          break;
        }
      }
    }
    return List.copyOf(found.values());
  }

  /** The distinct names of the listings, those that carry the ISIN first. */
  private static List<String> indexNames(List<LookupListing> listings) {
    Map<String, String> nameByKey = new LinkedHashMap<>();
    listings.stream().map(LookupListing::baseData)
        .sorted(Comparator.comparing((SecurityBaseDataDto d) -> d.isin() == null)).map(SecurityBaseDataDto::name)
        .filter(name -> IndexName.key(name) != null)
        .forEach(name -> nameByKey.putIfAbsent(IndexName.key(name), name));
    return nameByKey.values().stream().limit(MAX_INDEX_NAMES).toList();
  }

  /**
   * Asks one provider for the index and keeps its answer, which replaces an earlier one of the same provider.
   *
   * @return true when the provider found the index on the queried exchange
   */
  private boolean searchIndex(SecuritySearchQuery query, String code, String name, String providerId, ChosenType chosen,
      Map<String, SecuritySearchResult> found) {
    List<SecuritySearchResult> results = withoutOtherTypes(
        securitySearchService.search(new SecuritySearchQuery(query.isin(), query.currency(), query.mic(), code, name,
            query.maxResults()), Set.of(providerId), SEARCH_DEADLINE),
        chosen);
    results.forEach(r -> found.put(r.providerId(), r));
    return results.stream().flatMap(r -> r.candidates().stream()).anyMatch(c -> isOnQueriedMic(c, query.mic()));
  }

  /** Whether dividend and split connectors make sense for the chosen asset class at the exchange. */
  record FeedApplicability(boolean dividend, boolean split) {
  }

  /**
   * Applies the rules of the security entity to the chosen asset class, so that the lookup offers the same connectors
   * as the security form: {@link Security#isDividendCapableInstrument()} and {@link Security#canHaveSplitConnector()}.
   * The distribution frequency is not known before the lookup and is therefore not part of the dividend rule; an
   * instrument the lookup finds to distribute nothing has its dividend table disabled instead. An exchange without
   * market value, e.g. for private papers, has neither.
   *
   * @param chosen        the chosen asset class
   * @param stockexchange the exchange of the query, may be null
   * @return the applicability of the dividend and the split feed
   */
  static FeedApplicability feedApplicability(ChosenType chosen, Stockexchange stockexchange) {
    if (stockexchange != null && stockexchange.isNoMarketValue()) {
      return new FeedApplicability(false, false);
    }
    Assetclass assetclass = new Assetclass();
    assetclass.setCategoryType(chosen.categoryType());
    assetclass.setSpecialInvestmentInstrument(chosen.sii());
    Security security = new Security();
    security.setAssetClass(assetclass);
    return new FeedApplicability(security.isDividendCapableInstrument(), security.canHaveSplitConnector());
  }

  /**
   * Applies the rule of the security entity: a directly held bond needs maturity, coupon frequency and denomination.
   */
  static boolean isBondDirectInvestment(ChosenType chosen) {
    Assetclass assetclass = new Assetclass();
    assetclass.setCategoryType(chosen.categoryType());
    assetclass.setSpecialInvestmentInstrument(chosen.sii());
    Security security = new Security();
    security.setAssetClass(assetclass);
    return security.isBondDirectInvestment();
  }

  /** Asset class chosen by the user; type and financial instrument are those of the asset class. */
  record ChosenType(Integer idAssetClass, AssetclassType categoryType, SpecialInvestmentInstruments sii) {
    boolean isIndex() {
      return sii == SpecialInvestmentInstruments.NON_INVESTABLE_INDICES;
    }
  }

  /**
   * Selects the lookup providers worth asking. A provider with a price connector of the same data source covers what
   * that connector supports - exchange and type - regardless of whether the connector is activated, since the search
   * does not use it. A provider without one decides by itself.
   */
  private Set<String> coveringProviders(List<IFeedConnector> connectors, String mic, Stockexchange stockexchange,
      ChosenType chosen) {
    String countryCode = stockexchange == null ? null : stockexchange.getCountryCode();
    return providers.stream().filter(p -> LOOKUP_PROVIDERS.contains(p.getProviderId()))
        .filter(p -> p.getFeedConnectorShortId()
            .map(shortId -> connectors.stream().filter(fc -> shortId.equals(fc.getShortID()))
                .anyMatch(fc -> fc.supports(mic, countryCode, chosen.categoryType(), chosen.sii())))
            .orElseGet(() -> p.covers(chosen.categoryType(), chosen.sii())))
        .map(ISecuritySearchProvider::getProviderId).collect(Collectors.toSet());
  }

  /**
   * Tells whether the type a provider reports contradicts the chosen asset class. A provider that reports no type, or
   * no asset class type, contradicts nothing in that respect. ETF and mutual fund count as compatible, because Wiener
   * Börse reports every fund as "Fondsdaten".
   */
  static boolean contradictsChosenType(Optional<InstrumentType> reported, ChosenType chosen) {
    if (reported.isEmpty()) {
      return false;
    }
    InstrumentType type = reported.get();
    boolean siiCompatible = type.specialInvestmentInstrument() == chosen.sii()
        || isFund(type.specialInvestmentInstrument()) && isFund(chosen.sii());
    return !siiCompatible || type.categoryType() != null && type.categoryType() != chosen.categoryType();
  }

  private static boolean isFund(SpecialInvestmentInstruments sii) {
    return sii == SpecialInvestmentInstruments.ETF || sii == SpecialInvestmentInstruments.MUTUAL_FUND;
  }

  /**
   * The security is created with the ISIN entered in the form, so connectors keyed by the ISIN, such as DivvyDiary, are
   * probed with it when the provider delivered none - Yahoo returns no ISIN. The candidate itself keeps the identity
   * its provider established.
   */
  static SecurityBaseDataDto withIsinForProbes(SecurityBaseDataDto d, String queriedIsin) {
    return d.isin() != null || queriedIsin == null ? d
        : new SecurityBaseDataDto(d.providerId(), d.providerInstrumentId(), queriedIsin, d.currency(), d.mic(),
            d.name(), d.tickerSymbol(), d.issuerCountry(), d.activeFromDate(), d.activeToDate(),
            d.distributionFrequency(), d.denomination(), d.productLink(), d.stockexchangeLink(), d.listedSince(),
            d.distributing(), d.providerAttributes());
  }

  /** A currency the search established already decides, so that no master data is requested for that listing. */
  private static boolean contradictsCurrency(SecuritySearchCandidateDto candidate, String currency) {
    return currency != null && candidate.currency() != null && candidate.currencyEvidence().isEstablished()
        && !sameCurrency(currency, candidate.currency());
  }

  /** A listing whose exchange is not established is dropped: it may be any other listing of the instrument. */
  private static boolean isOnQueriedMic(SecuritySearchCandidateDto candidate, String mic) {
    return mic == null || candidate.hasEstablishedMic() && mic.equals(candidate.mic());
  }

  /**
   * Compares two currencies after folding minor units, so that {@code GBp} and {@code GBP} are equal.
   *
   * @param a a currency, may be null
   * @param b a currency, may be null
   * @return true when both are set and equal
   */
  static boolean sameCurrency(String a, String b) {
    return a != null && b != null
        && SearchCandidateMatcher.normalizeCurrency(a).equals(SearchCandidateMatcher.normalizeCurrency(b));
  }

  private LookupListing toListing(SecuritySearchCandidateDto candidate, String mic, Locale locale) {
    SecurityBaseDataResult baseDataResult = fetchBaseData(candidate, locale);
    SecurityBaseDataDto baseData = baseDataResult.data() != null ? baseDataResult.data()
        : fromSearchCandidate(candidate, mic);
    return LookupListing.of(candidate, baseDataResult, baseData, deriveInstrumentType(candidate, baseData));
  }

  private SecurityLookupCandidateDto createCandidate(List<IFeedConnector> connectors, LookupListing listing,
      String queriedIsin, String mic, Stockexchange stockexchange, ChosenType chosen, FeedApplicability applicable,
      Locale locale) {
    SecuritySearchCandidateDto candidate = listing.candidate();
    SecurityBaseDataResult baseDataResult = listing.baseDataResult();
    SecurityBaseDataDto baseData = listing.baseData();
    Optional<InstrumentType> instrumentType = listing.instrumentType();
    AssetclassType reportedCategoryType = instrumentType.map(InstrumentType::categoryType).orElse(null);
    SpecialInvestmentInstruments reportedSii = instrumentType.map(InstrumentType::specialInvestmentInstrument)
        .orElse(null);
    SpecialInvestmentInstruments sii = chosen.sii();
    SecurityBaseDataDto probeData = withIsinForProbes(baseData, queriedIsin);
    Map<FeedSupport, List<ConnectorAlternativeDto>> alternatives = connectorAlternatives(plannedProbes(connectors,
        probeData, listing.providerBaseData(), mic, stockexchange, chosen.categoryType(), sii, applicable), probeData,
        stockexchange, chosen.categoryType(), sii);
    Map<String, String> fieldSources = new LinkedHashMap<>(listing.fieldSources());
    String productLink = baseData.productLink();
    if (productLink == null && (productLink = ProductLinkResolver.resolve(baseData, sii, locale)) != null) {
      fieldSources.put("productLink", DERIVED_SOURCE);
    }
    String stockexchangeLink = baseData.stockexchangeLink();
    if (stockexchangeLink == null
        && (stockexchangeLink = StockexchangeLinkResolver.resolve(baseData.mic(), baseData.tickerSymbol(),
            baseData.isin() != null ? baseData.isin() : queriedIsin, baseData.name(), sii, locale)) != null) {
      fieldSources.put("stockexchangeLink", DERIVED_SOURCE);
    }
    boolean instrumentTypeMismatch = contradictsChosenType(instrumentType, chosen);
    boolean distributesNothing = distributesNothing(baseData, alternatives.get(FeedSupport.FS_DIVIDEND));
    List<SecurityLookupHint> hints = LookupHints.candidateHints(listing, baseData, instrumentTypeMismatch,
        new LookupHints.CandidateContext(isBondDirectInvestment(chosen), applicable.dividend(), distributesNothing,
            alternatives.get(FeedSupport.FS_DIVIDEND)));
    return new SecurityLookupCandidateDto(candidate.providerId(), candidate.providerInstrumentId(),
        candidate.providerInstrumentType(), baseData.isin(), baseData.currency(), baseData.mic(), baseData.name(),
        baseData.tickerSymbol(), baseData.issuerCountry(), baseData.activeFromDate(), baseData.activeToDate(),
        baseData.distributionFrequency(), baseData.denomination(), productLink, stockexchangeLink, reportedCategoryType,
        reportedSii, chosen.idAssetClass(), instrumentTypeMismatch, baseDataResult.status(), baseDataResult.detail(),
        baseData.providerAttributes(), alternatives.get(FeedSupport.FS_HISTORY), alternatives.get(FeedSupport.FS_INTRA),
        alternatives.get(FeedSupport.FS_DIVIDEND), alternatives.get(FeedSupport.FS_SPLIT), distributesNothing,
        listing.providerIds(), fieldSources, hints);
  }

  /**
   * Builds a candidate from the query alone when no provider lists the instrument on the queried exchange, e.g. at
   * OTC-X or Munich, where no search provider exists but a generic connector finds prices by the ISIN. It applies only
   * to a valid ISIN with currency and a known exchange that has a market value. Only connectors that derive their URL
   * extension from ISIN, currency, MIC and ticker, or need none, can be probed; when no price connector qualifies, no
   * request is made. The candidate is returned only when a history or intraday connector delivered prices, so that an
   * ISIN no connector knows still yields no candidate.
   *
   * @param connectors       eligible connectors, limited to the verified fund market for a query without a MIC
   * @param tickerInFallback whether the ticker of the query may be used for deriving URL extensions
   * @return the candidate, or empty when the fallback does not apply or no price connector delivered data
   */
  private Optional<SecurityLookupCandidateDto> queryOnlyCandidate(List<IFeedConnector> connectors,
      SecuritySearchQuery query, Stockexchange stockexchange, ChosenType chosen, FeedApplicability applicable,
      Locale locale, boolean tickerInFallback) {
    if (!query.hasValidIsin() || query.currency() == null || connectors.isEmpty() || stockexchange == null
        || stockexchange.isNoMarketValue()) {
      return Optional.empty();
    }
    SecurityBaseDataDto baseData = new SecurityBaseDataDto(QUERY_ONLY_SOURCE, query.isin(), query.isin(),
        query.currency(), query.mic(), null, tickerInFallback ? query.ticker() : null, null, null, null, null, null,
        null, null, null, null, Map.of());
    Map<FeedSupport, List<PlannedProbe>> planned = plannedProbes(connectors, baseData, List.of(), query.mic(),
        stockexchange, chosen.categoryType(), chosen.sii(), applicable);
    if (planned.get(FeedSupport.FS_HISTORY).isEmpty() && planned.get(FeedSupport.FS_INTRA).isEmpty()) {
      return Optional.empty();
    }
    Map<FeedSupport, List<ConnectorAlternativeDto>> alternatives = connectorAlternatives(planned, baseData,
        stockexchange, chosen.categoryType(), chosen.sii());
    boolean pricesDelivered = Stream.of(FeedSupport.FS_HISTORY, FeedSupport.FS_INTRA)
        .flatMap(feedSupport -> alternatives.get(feedSupport).stream())
        .anyMatch(a -> a.probeStatus() == ConnectorProbeStatus.OK);
    return pricesDelivered ? Optional.of(createQueryOnlyCandidate(baseData, alternatives, chosen, applicable, locale))
        : Optional.empty();
  }

  /**
   * Creates the candidate of the fallback. It has no name and no provider master data; the ISIN serves as provider
   * instrument id, because the dialog selects and expands candidate rows by that id.
   */
  private SecurityLookupCandidateDto createQueryOnlyCandidate(SecurityBaseDataDto baseData,
      Map<FeedSupport, List<ConnectorAlternativeDto>> alternatives, ChosenType chosen, FeedApplicability applicable,
      Locale locale) {
    Map<String, String> fieldSources = new LinkedHashMap<>();
    fieldSources.put("currency", QUERY_ONLY_SOURCE);
    if (baseData.tickerSymbol() != null) {
      fieldSources.put("tickerSymbol", QUERY_ONLY_SOURCE);
    }
    String productLink = ProductLinkResolver.resolve(baseData, chosen.sii(), locale);
    if (productLink != null) {
      fieldSources.put("productLink", DERIVED_SOURCE);
    }
    String stockexchangeLink = StockexchangeLinkResolver.resolve(baseData.mic(), baseData.tickerSymbol(),
        baseData.isin(), null, chosen.sii(), locale);
    if (stockexchangeLink != null) {
      fieldSources.put("stockexchangeLink", DERIVED_SOURCE);
    }
    boolean distributesNothing = distributesNothing(baseData, alternatives.get(FeedSupport.FS_DIVIDEND));
    List<SecurityLookupHint> hints = LookupHints.queryOnlyHints(baseData, baseData.mic(),
        new LookupHints.CandidateContext(isBondDirectInvestment(chosen), applicable.dividend(), distributesNothing,
            alternatives.get(FeedSupport.FS_DIVIDEND)));
    return new SecurityLookupCandidateDto(QUERY_ONLY_SOURCE, baseData.isin(), null, baseData.isin(),
        baseData.currency(), baseData.mic(), null, baseData.tickerSymbol(), null, null, null, null, null, productLink,
        stockexchangeLink, null, null, chosen.idAssetClass(), false, SecuritySearchStatus.NO_MATCH, null, Map.of(),
        alternatives.get(FeedSupport.FS_HISTORY), alternatives.get(FeedSupport.FS_INTRA),
        alternatives.get(FeedSupport.FS_DIVIDEND), alternatives.get(FeedSupport.FS_SPLIT), distributesNothing,
        List.of(QUERY_ONLY_SOURCE), fieldSources, hints);
  }

  /**
   * Tells whether the instrument distributes nothing, so that a dividend connector is pointless. The master data
   * decides first; otherwise no connector may have delivered a dividend and at least one must conclude "no
   * distribution" - a connector that merely failed proves nothing.
   */
  static boolean distributesNothing(SecurityBaseDataDto baseData, List<ConnectorAlternativeDto> dividendConnectors) {
    if (baseData.distributionFrequency() == DistributionFrequency.DF_NONE) {
      return true;
    }
    return dividendConnectors.stream().noneMatch(a -> a.probeStatus() == ConnectorProbeStatus.OK)
        && dividendConnectors.stream().anyMatch(a -> a.distributionFrequency() == DistributionFrequency.DF_NONE);
  }

  private SecurityBaseDataResult fetchBaseData(SecuritySearchCandidateDto candidate, Locale locale) {
    return providers.stream().filter(p -> p.getProviderId().equals(candidate.providerId())).findFirst()
        .map(p -> p.getSecurityBaseData(candidate, locale)).orElseGet(() -> SecurityBaseDataResult
            .failure(candidate.providerId(), SecuritySearchStatus.UNSUPPORTED_QUERY, "Unknown provider"));
  }

  /** Keeps what the search delivered when the master data could not be fetched. */
  private static SecurityBaseDataDto fromSearchCandidate(SecuritySearchCandidateDto candidate, String mic) {
    return new SecurityBaseDataDto(candidate.providerId(), candidate.providerInstrumentId(), candidate.isin(),
        candidate.currency(), candidate.hasEstablishedMic() ? candidate.mic() : mic, candidate.name(),
        candidate.providerSymbol(), null, null, null, null, null, null, null, null, null, Map.of());
  }

  private static Optional<InstrumentType> deriveInstrumentType(SecuritySearchCandidateDto candidate,
      SecurityBaseDataDto baseData) {
    return switch (candidate.providerId()) {
    case SixSecuritySearch.PROVIDER_ID -> SixInstrumentTypeMapper.map(candidate.providerInstrumentType(),
        baseData.providerAttributes());
    case XetraSecuritySearch.PROVIDER_ID -> XetraInstrumentTypeMapper.map(candidate.providerInstrumentType());
    case OpenFigiSecuritySearch.PROVIDER_ID -> OpenFigiInstrumentTypeMapper.map(candidate.providerInstrumentType());
    case ViennaSecuritySearch.PROVIDER_ID -> ViennaInstrumentTypeMapper.map(candidate.providerInstrumentType());
    case EodhdSecuritySearch.PROVIDER_ID -> EodhdInstrumentTypeMapper.map(candidate.providerInstrumentType());
    case EuronextSecuritySearch.PROVIDER_ID -> EuronextInstrumentTypeMapper.map(candidate.providerInstrumentType());
    case OnvistaSecuritySearch.PROVIDER_ID -> OnvistaInstrumentTypeMapper.map(candidate.providerInstrumentType());
    case BoursoramaSecuritySearch.PROVIDER_ID -> BoursoramaInstrumentTypeMapper.map(candidate.providerInstrumentType());
    case ConsorsbankSecuritySearch.PROVIDER_ID -> ConsorsbankInstrumentTypeMapper
        .map(candidate.providerInstrumentType());
    case YahooHelper.YAHOO -> YahooInstrumentTypeMapper
        .map(baseData.providerAttributes().getOrDefault("instrumentType", candidate.providerInstrumentType()));
    default -> Optional.empty();
    };
  }

  /** A connector to probe for a feed, with the URL extension it derived, or null when it needs none. */
  record PlannedProbe(IFeedConnector connector, String urlExtension) {
  }

  /**
   * Collects the connectors of every feed without starting a probe. A connector qualifies when it is activated, offers
   * the feed for securities, derives a URL extension or needs none, and supports exchange and the chosen type. The
   * dividend and the split feed are left out when they do not apply to the chosen asset class, e.g. a bond gets
   * neither, because its coupons are no dividends and it has no splits.
   *
   * @param connectors       snapshot of all connectors taken at the start of the lookup
   * @param baseData         master data of the listing, merged from all providers; the probes run on it
   * @param providerBaseData master data each provider of the listing delivered itself, for deriving URL extensions
   * @return the connectors to probe per feed, every feed present
   */
  private Map<FeedSupport, List<PlannedProbe>> plannedProbes(List<IFeedConnector> connectors,
      SecurityBaseDataDto baseData, List<SecurityBaseDataDto> providerBaseData, String mic, Stockexchange stockexchange,
      AssetclassType categoryType, SpecialInvestmentInstruments sii, FeedApplicability applicable) {
    String countryCode = stockexchange == null ? null : stockexchange.getCountryCode();
    Map<FeedSupport, List<PlannedProbe>> planned = new EnumMap<>(FeedSupport.class);
    for (FeedSupport feedSupport : FeedSupport.values()) {
      List<PlannedProbe> feedProbes = new ArrayList<>();
      if (!isFeedExcluded(feedSupport, applicable)) {
        for (IFeedConnector connector : qualifyingConnectors(connectors, feedSupport, mic, countryCode, categoryType,
            sii)) {
          if (needsUrlExtension(connector, feedSupport)) {
            deriveUrlExtension(connector, baseData, providerBaseData, feedSupport, sii)
                .ifPresent(urlExtension -> feedProbes.add(new PlannedProbe(connector, urlExtension)));
          } else {
            feedProbes.add(new PlannedProbe(connector, null));
          }
        }
      }
      planned.put(feedSupport, feedProbes);
    }
    return planned;
  }

  /**
   * Probes the planned connectors of every feed in parallel under one deadline. The history connectors are sorted by
   * {@link ConnectorProbe#sortByReach}, so that the one reaching furthest back comes first.
   *
   * @param planned  the connectors per feed, from {@link #plannedProbes}
   * @param baseData master data of the listing; the probes run on it
   */
  private Map<FeedSupport, List<ConnectorAlternativeDto>> connectorAlternatives(
      Map<FeedSupport, List<PlannedProbe>> planned, SecurityBaseDataDto baseData, Stockexchange stockexchange,
      AssetclassType categoryType, SpecialInvestmentInstruments sii) {
    Map<FeedSupport, List<PendingProbe>> pending = new EnumMap<>(FeedSupport.class);
    long deadlineNanos = System.nanoTime() + PROBE_DEADLINE.toNanos();
    // Not closed by try-with-resources: close() would wait for a connector that ignores the interrupt.
    ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    try {
      planned.forEach(
          (feedSupport, feedProbes) -> pending.put(feedSupport, feedProbes.stream().map(p -> startProbe(executor,
              p.connector(), feedSupport, baseData, p.urlExtension(), stockexchange, categoryType, sii)).toList()));
      Map<FeedSupport, List<ConnectorAlternativeDto>> alternatives = new EnumMap<>(FeedSupport.class);
      pending.forEach((feedSupport, feedProbes) -> alternatives.put(feedSupport,
          feedProbes.stream().map(p -> p.await(deadlineNanos)).toList()));
      alternatives.computeIfPresent(FeedSupport.FS_HISTORY, (_, history) -> ConnectorProbe.sortByReach(history));
      return confirmEmptyEventFeeds(alternatives);
    } finally {
      executor.shutdownNow();
    }
  }

  /**
   * An empty dividend or split answer is normal for an instrument without such events, but a provider answers an
   * unknown symbol the same way. When the same connector with the same URL extension was also probed for history or
   * intraday prices and none of these probes delivered data, the empty answer becomes {@code UNKNOWN_SYMBOL}, which the
   * dialog does not offer for selection. A connector without such a price probe, e.g. DivvyDiary, keeps
   * {@code NO_DATA}.
   *
   * @param alternatives the probed connectors per feed
   * @return the alternatives with the empty event probes of unknown symbols marked
   */
  static Map<FeedSupport, List<ConnectorAlternativeDto>> confirmEmptyEventFeeds(
      Map<FeedSupport, List<ConnectorAlternativeDto>> alternatives) {
    List<ConnectorAlternativeDto> priceProbes = new ArrayList<>();
    priceProbes.addAll(alternatives.getOrDefault(FeedSupport.FS_HISTORY, List.of()));
    priceProbes.addAll(alternatives.getOrDefault(FeedSupport.FS_INTRA, List.of()));
    Map<FeedSupport, List<ConnectorAlternativeDto>> confirmed = new EnumMap<>(FeedSupport.class);
    alternatives.forEach((feedSupport, feedAlternatives) -> confirmed.put(feedSupport,
        feedSupport != FeedSupport.FS_DIVIDEND && feedSupport != FeedSupport.FS_SPLIT ? feedAlternatives
            : feedAlternatives.stream().map(a -> isUnknownSymbol(a, priceProbes) ? asUnknownSymbol(a) : a).toList()));
    return confirmed;
  }

  private static boolean isUnknownSymbol(ConnectorAlternativeDto event, List<ConnectorAlternativeDto> priceProbes) {
    if (event.probeStatus() != ConnectorProbeStatus.NO_DATA || event.urlExtension() == null) {
      return false;
    }
    List<ConnectorAlternativeDto> samePrice = priceProbes.stream()
        .filter(p -> event.idConnector().equals(p.idConnector()) && event.urlExtension().equals(p.urlExtension()))
        .toList();
    return !samePrice.isEmpty() && samePrice.stream().noneMatch(p -> p.probeStatus() == ConnectorProbeStatus.OK);
  }

  private static ConnectorAlternativeDto asUnknownSymbol(ConnectorAlternativeDto a) {
    return new ConnectorAlternativeDto(a.idConnector(), a.readableName(), a.urlExtension(),
        ConnectorProbeStatus.UNKNOWN_SYMBOL, a.sampleDate(), a.sampleValue(), a.sampleCount(), a.oldestDate(),
        a.distributionFrequency(), "No prices for this URL extension either");
  }

  /** Starts the probe of one connector on its own transient security. */
  private PendingProbe startProbe(ExecutorService executor, IFeedConnector connector, FeedSupport feedSupport,
      SecurityBaseDataDto baseData, String urlExtension, Stockexchange stockexchange, AssetclassType categoryType,
      SpecialInvestmentInstruments sii) {
    return new PendingProbe(connector, urlExtension,
        executor.submit(() -> connectorProbe.probe(connector, feedSupport,
            ConnectorProbe.draftSecurity(baseData, stockexchange, categoryType, sii), urlExtension,
            new ConnectorProbe.ProbeContext(baseData.listedSince(), baseData.distributing(), LocalDate.now()))));
  }

  /**
   * Derives the URL extension of a connector. The master data of the connector's own search provider come first - a
   * merged listing names only the primary provider, so the Consorsbank notation or Yahoo symbol could be lost when that
   * row was absorbed by an exchange provider; the merged master data follow, from which a connector such as Yahoo
   * builds an extension out of ticker and exchange; the master data of the other providers come last, for a connector
   * such as comdirect that has no search of its own but reads the notation of a Consorsbank or onvista listing. Since
   * the merged ticker is the first ticker any provider delivered, a ticker-based derivation gains nothing from the last
   * group. A derivation that fails on one source, e.g. because the exchange mapping cannot be read, is logged and the
   * next source is tried; a connector that derives from none is not offered.
   *
   * <p>
   * The code of an index is no symbol of any connector and often the ticker of a share: {@code COMP} is the NASDAQ
   * Composite, but Yahoo delivers the prices of Compass for it, and no probe could tell them apart. For an index the
   * ticker is therefore hidden from a connector unless the master data come from its own search provider.
   * </p>
   */
  private Optional<String> deriveUrlExtension(IFeedConnector connector, SecurityBaseDataDto baseData,
      List<SecurityBaseDataDto> providerBaseData, FeedSupport feedSupport, SpecialInvestmentInstruments sii) {
    List<SecurityBaseDataDto> sources = new ArrayList<>();
    providerBaseData.stream().filter(d -> isOwnProvider(connector, d.providerId())).forEach(sources::add);
    sources.add(baseData);
    providerBaseData.stream().filter(d -> !isOwnProvider(connector, d.providerId())).forEach(sources::add);
    if (sii == SpecialInvestmentInstruments.NON_INVESTABLE_INDICES) {
      sources.replaceAll(d -> isOwnProvider(connector, d.providerId()) ? d : withoutTicker(d));
    }
    for (SecurityBaseDataDto source : sources) {
      try {
        Optional<String> urlExtension = connector.deriveUrlExtension(source, feedSupport);
        if (urlExtension.isPresent()) {
          return urlExtension;
        }
      } catch (RuntimeException e) {
        // A failure on one source must not hide the others, e.g. the master data of another provider
        log.warn("URL extension of {} for {} could not be derived from {}: {}", connector.getID(), feedSupport,
            source.providerId(), e.toString());
      }
    }
    return Optional.empty();
  }

  private static SecurityBaseDataDto withoutTicker(SecurityBaseDataDto d) {
    return d.tickerSymbol() == null ? d
        : new SecurityBaseDataDto(d.providerId(), d.providerInstrumentId(), d.isin(), d.currency(), d.mic(), d.name(),
            null, d.issuerCountry(), d.activeFromDate(), d.activeToDate(), d.distributionFrequency(), d.denomination(),
            d.productLink(), d.stockexchangeLink(), d.listedSince(), d.distributing(), d.providerAttributes());
  }

  /** Tells whether the search provider belongs to the same data source as the connector. */
  private boolean isOwnProvider(IFeedConnector connector, String providerId) {
    return providers.stream().filter(p -> p.getProviderId().equals(providerId))
        .anyMatch(p -> p.getFeedConnectorShortId().filter(id -> id.equals(connector.getShortID())).isPresent());
  }

  /**
   * Tells whether the connector needs a URL extension for the feed. A connector such as DivvyDiary identifies the
   * instrument by its ISIN alone and is offered without one.
   */
  private static boolean needsUrlExtension(IFeedConnector connector, FeedSupport feedSupport) {
    return Arrays.stream(connector.getSecuritycurrencyFeedSupport().get(feedSupport))
        .anyMatch(fi -> fi.name().endsWith("_URL"));
  }

  private static boolean isFeedExcluded(FeedSupport feedSupport, FeedApplicability applicable) {
    return feedSupport == FeedSupport.FS_DIVIDEND && !applicable.dividend()
        || feedSupport == FeedSupport.FS_SPLIT && !applicable.split();
  }

  /**
   * Sorts by name, but cash.ch last: its prices before a corporate action are adjusted differently per title, so it
   * must not come before an equally suitable connector where the first one is chosen without the user.
   */
  private static List<IFeedConnector> qualifyingConnectors(List<IFeedConnector> connectors, FeedSupport feedSupport,
      String mic, String countryCode, AssetclassType categoryType, SpecialInvestmentInstruments sii) {
    return connectors.stream()
        .filter(fc -> fc.isActivated() && fc.supportsSecurity()
            && fc.getSecuritycurrencyFeedSupport().containsKey(feedSupport)
            && fc.supports(mic, countryCode, categoryType, sii))
        .sorted(Comparator.comparing((IFeedConnector fc) -> CashCh.SHORT_ID.equals(fc.getShortID()))
            .thenComparing(IFeedConnector::getReadableName, String::compareToIgnoreCase))
        .toList();
  }
}
