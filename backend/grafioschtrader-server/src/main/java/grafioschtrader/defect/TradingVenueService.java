package grafioschtrader.defect;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

import org.springframework.stereotype.Service;

import grafiosch.entities.User;
import grafiosch.exceptions.DataViolationException;
import grafioschtrader.connector.securitysearch.IVenueQuoteProvider;
import grafioschtrader.connector.securitysearch.SearchCandidateMatcher;
import grafioschtrader.connector.securitysearch.VenueQuote;
import grafioschtrader.connector.securitysearch.VenueQuoteResult;
import grafioschtrader.dto.ConnectorAlternativeDto;
import grafioschtrader.dto.OtherListing;
import grafioschtrader.dto.SecurityLookupCandidateDto;
import grafioschtrader.dto.SecurityLookupResponse;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.instrument.lookup.SecurityLookupService;
import grafioschtrader.repository.StockexchangeJpaRepository;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.ConnectorProbeStatus;
import grafioschtrader.types.SecuritySearchStatus;

/**
 * Finds out where a defective security is still traded. An exchange often stops quoting a security without any notice,
 * while others go on; the last price per venue at data providers such as Consorsbank and onvista shows this. No
 * language model takes part.
 *
 * <p>
 * The list costs few requests and names no connector. Only when the user takes a venue over, the security lookup tries
 * the connectors for this one venue. Nothing is written: the user saves the dialog with all its checks and rights.
 * </p>
 *
 * <p>
 * The ISIN goes to the data providers, so this is offered for a public security only.
 * </p>
 */
@Service
public class TradingVenueService {

  /** A venue whose last price is older does not count as active; a rarely traded security may lack prices for days. */
  static final int ACTIVE_DAYS = 30;

  private static final String REFUSED_KEY = "gt.defect.venue.refused";
  private static final Duration DEADLINE = Duration.ofSeconds(20);

  private final SecuritycurrencyDefectService defectService;
  private final List<IVenueQuoteProvider> providers;
  private final SecurityLookupService securityLookupService;
  private final StockexchangeJpaRepository stockexchangeJpaRepository;

  public TradingVenueService(SecuritycurrencyDefectService defectService, List<IVenueQuoteProvider> providers,
      SecurityLookupService securityLookupService, StockexchangeJpaRepository stockexchangeJpaRepository) {
    this.defectService = defectService;
    this.providers = List.copyOf(providers);
    this.securityLookupService = securityLookupService;
    this.stockexchangeJpaRepository = stockexchangeJpaRepository;
  }

  /**
   * Whether the venues of an instrument can be requested: a public security with a valid ISIN and a defective price
   * connector.
   */
  static boolean isAvailable(InstrumentDefectGroup group) {
    return "S".equals(group.dtype) && group.currency != null
        && SecurityActionHintService.isEligible(group.isin, group.idTenantPrivate)
        && group.defects.stream().map(defect -> DefectField.fromColumn(defect.field)).flatMap(Optional::stream)
            .anyMatch(field -> field == DefectField.ID_CONNECTOR_HISTORY || field == DefectField.ID_CONNECTOR_INTRA);
  }

  /**
   * Lists the trading venues of a security in its currency.
   *
   * @param user               the caller
   * @param idSecuritycurrency the security
   * @return the venues
   * @throws SecurityException      when the instrument does not exist or is a private security of another tenant
   * @throws DataViolationException when it is not a public security with a valid ISIN
   */
  public TradingVenueList getVenues(User user, Integer idSecuritycurrency) {
    return lookUp(requireSecurity(user, idSecuritycurrency), LocalDate.now(ZoneOffset.UTC)).venues();
  }

  /**
   * What the data providers answer for a security.
   *
   * @param venues       the venues under its ISIN
   * @param otherListing the security under another ISIN, null when no provider names one
   * @param lastPrice    day of the latest price under its ISIN at any venue and in any currency, null without one
   */
  public record Lookup(TradingVenueList venues, OtherListing otherListing, LocalDate lastPrice) {
  }

  /**
   * Asks the data providers for a security that was checked before.
   *
   * @param security a public security with a valid ISIN
   * @param today    the current day in UTC
   * @return the answer
   */
  public Lookup lookUp(Security security, LocalDate today) {
    String mic = security.getStockexchange().getMic();
    List<VenueQuoteResult> results = ask(security.getIsin(), mic);
    List<TradingVenue> venues = merge(results, security.getCurrency()).entrySet().stream()
        .map(entry -> toVenue(entry.getKey(), entry.getValue(), mic, today)).sorted(Comparator
            .comparing(TradingVenue::lastPriceDate, Comparator.nullsLast(Comparator.<LocalDate>reverseOrder())))
        .toList();
    List<String> failed = results.stream()
        .filter(
            result -> result.status() != SecuritySearchStatus.OK && result.status() != SecuritySearchStatus.NO_MATCH)
        .map(VenueQuoteResult::providerId).toList();
    return new Lookup(new TradingVenueList(venues, failed),
        results.stream().map(VenueQuoteResult::otherListing).filter(Objects::nonNull).findFirst().orElse(null),
        results.stream().flatMap(result -> result.quotes().stream()).map(VenueQuote::lastPriceDate)
            .filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null));
  }

  /** Asks all providers at the same time. */
  private List<VenueQuoteResult> ask(String isin, String mic) {
    long deadlineNanos = System.nanoTime() + DEADLINE.toNanos();
    // Not closed by try-with-resources: close() would wait for a provider that ignores the interrupt.
    ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    try {
      Map<IVenueQuoteProvider, Future<VenueQuoteResult>> futures = new LinkedHashMap<>();
      providers.forEach(p -> futures.put(p, executor.submit(() -> p.venueQuotes(isin, mic))));
      List<VenueQuoteResult> results = new ArrayList<>();
      futures.forEach((provider, future) -> results.add(await(provider, future, deadlineNanos)));
      return results;
    } finally {
      executor.shutdownNow();
    }
  }

  private static VenueQuoteResult await(IVenueQuoteProvider provider, Future<VenueQuoteResult> future,
      long deadlineNanos) {
    SecuritySearchStatus failure = SecuritySearchStatus.PROVIDER_ERROR;
    try {
      return future.get(Math.max(0, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
    } catch (TimeoutException e) {
      failure = SecuritySearchStatus.TIMEOUT;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (ExecutionException e) {
      // A provider reports its failures itself; what remains is a programming error, counted as no answer
    }
    return new VenueQuoteResult(provider.getProviderId(), failure, List.of());
  }

  /**
   * Joins the answers of the providers per venue and keeps the prices in the currency of the security, a price in pence
   * counting as one in pounds. Of two entries for the same venue the later price counts.
   *
   * @param results  the answers
   * @param currency currency of the security
   * @return the venues by MIC, or by exchange code when GT knows no MIC
   */
  static Map<String, VenueQuote> merge(List<VenueQuoteResult> results, String currency) {
    String wanted = SearchCandidateMatcher.normalizeCurrency(currency);
    Map<String, VenueQuote> venues = new LinkedHashMap<>();
    results.stream().flatMap(result -> result.quotes().stream()).filter(
        quote -> quote.currency() != null && wanted.equals(SearchCandidateMatcher.normalizeCurrency(quote.currency())))
        .forEach(quote -> venues.merge(quote.mic() != null ? quote.mic() : quote.exchangeCode(), quote,
            TradingVenueService::later));
    return venues;
  }

  private static VenueQuote later(VenueQuote a, VenueQuote b) {
    boolean second = b.lastPriceDate() != null
        && (a.lastPriceDate() == null || b.lastPriceDate().isAfter(a.lastPriceDate()));
    VenueQuote newer = second ? b : a;
    VenueQuote older = second ? a : b;
    return new VenueQuote(newer.exchangeCode(), newer.venueName(), newer.mic(), newer.currency(), newer.lastPriceDate(),
        newer.lastPrice(), newer.volume4Weeks() != null ? newer.volume4Weeks() : older.volume4Weeks());
  }

  private TradingVenue toVenue(String key, VenueQuote quote, String currentMic, LocalDate today) {
    Optional<Stockexchange> stockexchange = quote.mic() == null ? Optional.empty()
        : stockexchangeJpaRepository.findByMic(quote.mic()).filter(exchange -> !exchange.isNoMarketValue());
    return new TradingVenue(key, quote.venueName() == null ? quote.exchangeCode() : quote.venueName(),
        stockexchange.map(Stockexchange::getIdStockexchange).orElse(null),
        stockexchange.map(Stockexchange::getName).orElse(null), quote.mic() != null && quote.mic().equals(currentMic),
        isRecent(quote.lastPriceDate(), today), quote.lastPriceDate(), quote.lastPrice(), quote.volume4Weeks());
  }

  private static boolean isRecent(LocalDate date, LocalDate today) {
    return date != null && !date.isBefore(today.minusDays(ACTIVE_DAYS));
  }

  // ---- take over

  /**
   * Tries the connectors for a security at one venue and returns those the dialog is filled with.
   *
   * @param user               the caller
   * @param idSecuritycurrency the security
   * @param idStockexchange    GT stock exchange of the venue
   * @return the stock exchange with the connectors that deliver recent prices there
   * @throws SecurityException      when the instrument does not exist or is a private security of another tenant
   * @throws DataViolationException when it is not a public security with a valid ISIN or the exchange has no MIC
   */
  public TradingVenueTakeOver takeOver(User user, Integer idSecuritycurrency, Integer idStockexchange) {
    Security security = requireSecurity(user, idSecuritycurrency);
    Stockexchange stockexchange = stockexchangeJpaRepository.findById(idStockexchange)
        .filter(exchange -> exchange.getMic() != null && !exchange.isNoMarketValue())
        .orElseThrow(TradingVenueService::refused);
    // The ticker may be that of the present exchange, so no connector may build its symbol from it alone
    SecurityLookupResponse lookup = securityLookupService.lookup(security.getIsin(), security.getCurrency(),
        stockexchange.getMic(), security.getTickerSymbol(), security.getAssetClass().getIdAssetClass(),
        user.createAndGetJavaLocale(), false);
    return choose(lookup, security, idStockexchange, LocalDate.now(ZoneOffset.UTC));
  }

  static TradingVenueTakeOver choose(SecurityLookupResponse lookup, Security security, Integer idStockexchange,
      LocalDate today) {
    Optional<ConnectorAlternativeDto> history = best(lookup, SecurityLookupCandidateDto::historyConnectors,
        security.getIdConnectorHistory(), null, today);
    Optional<ConnectorAlternativeDto> intra = best(lookup, SecurityLookupCandidateDto::intraConnectors,
        security.getIdConnectorIntra(), history.map(ConnectorAlternativeDto::idConnector).orElse(null), today);
    return new TradingVenueTakeOver(idStockexchange, history.map(ConnectorAlternativeDto::idConnector).orElse(null),
        history.map(ConnectorAlternativeDto::urlExtension).orElse(null),
        intra.map(ConnectorAlternativeDto::idConnector).orElse(null),
        intra.map(ConnectorAlternativeDto::urlExtension).orElse(null));
  }

  /**
   * The connector the security has now when it delivers recent prices at the venue, then a preferred one, otherwise the
   * one that reaches back furthest, because a new history connector loads all prices again.
   */
  private static Optional<ConnectorAlternativeDto> best(SecurityLookupResponse lookup,
      Function<SecurityLookupCandidateDto, List<ConnectorAlternativeDto>> feed, String current, String preferred,
      LocalDate today) {
    return lookup.candidates().stream().filter(candidate -> !candidate.instrumentTypeMismatch())
        .flatMap(candidate -> feed.apply(candidate).stream())
        .filter(
            connector -> connector.probeStatus() == ConnectorProbeStatus.OK && isRecent(connector.sampleDate(), today))
        .min(Comparator.comparing((ConnectorAlternativeDto connector) -> !connector.idConnector().equals(current))
            .thenComparing(connector -> !connector.idConnector().equals(preferred))
            .thenComparing(ConnectorAlternativeDto::oldestDate, Comparator.nullsLast(Comparator.naturalOrder())));
  }

  private Security requireSecurity(User user, Integer idSecuritycurrency) {
    Securitycurrency<?> instrument = defectService.loadVisibleInstrument(user, idSecuritycurrency);
    if (instrument instanceof Security security && SecurityActionHintService.isEligible(security)
        && security.getCurrency() != null) {
      return security;
    }
    throw refused();
  }

  private static DataViolationException refused() {
    return new DataViolationException("stockexchange", REFUSED_KEY, null);
  }
}
