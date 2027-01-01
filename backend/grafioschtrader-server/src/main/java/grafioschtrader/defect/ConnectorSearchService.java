package grafioschtrader.defect;

import java.lang.reflect.InvocationTargetException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.beanutils.BeanUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import grafiosch.exceptions.TaskInterruptException;
import grafioschtrader.connector.instrument.IFeedConnector.FeedSupport;
import grafioschtrader.defect.ConnectorCorrection.NewConnector;
import grafioschtrader.defect.ConnectorProposalResult.Unanswered;
import grafioschtrader.defect.ConnectorRanking.HistoryCandidate;
import grafioschtrader.defect.ConnectorRanking.IntradayCandidate;
import grafioschtrader.defect.ConnectorRanking.Quote;
import grafioschtrader.defect.ConnectorRanking.Reference;
import grafioschtrader.defect.DefectSuggestionService.PeerAnswers;
import grafioschtrader.defect.DividendRanking.DividendCandidate;
import grafioschtrader.defect.DividendRanking.Payment;
import grafioschtrader.dto.ConnectorAlternativeDto;
import grafioschtrader.dto.IDateAndClose;
import grafioschtrader.dto.IStockexchangeTradingDate;
import grafioschtrader.entities.Currencypair;
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.Securitycurrency;
import grafioschtrader.entities.SecuritycurrencyConnectorProposal;
import grafioschtrader.entities.Stockexchange;
import grafioschtrader.gtnet.PeerListing;
import grafioschtrader.gtnet.SecurityActionPeerService;
import grafioschtrader.gtnet.SecurityStatePeerService;
import grafioschtrader.gtnet.SecurityStatePeerService.PeerStates;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.FeedUse;
import grafioschtrader.instrument.lookup.CurrencypairLookupService;
import grafioschtrader.instrument.lookup.DeliveringConnectors;
import grafioschtrader.instrument.lookup.DeliveringConnectors.KnownAddress;
import grafioschtrader.instrument.lookup.SecurityLookupService;
import grafioschtrader.priceupdate.historyquote.PriceCurrencyDetector;
import grafioschtrader.repository.DividendJpaRepository;
import grafioschtrader.repository.HistoryquoteJpaRepository;
import grafioschtrader.repository.SecuritycurrencyConnectorProposalJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository;
import grafioschtrader.repository.SecuritycurrencyDefectJpaRepository.ConnectorReliability;
import grafioschtrader.repository.StockexchangeJpaRepository;
import grafioschtrader.repository.StockexchangeMicJpaRepository;
import grafioschtrader.repository.TradingDaysPlusJpaRepository;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.CreateType;
import grafioschtrader.types.DefectCause;
import grafioschtrader.types.HistoryquoteCreateType;
import tools.jackson.databind.ObjectMapper;

/**
 * Searches the corrections of defective instruments in the background and stores what it finds, see
 * {@link ConnectorProposalService}. It asks the other GTNet instances for missing security actions and for the state of
 * the securities, tests the connectors and measures what they deliver against the stored data.
 *
 * <p>
 * The instruments are searched one after the other: with several at a time the data providers refuse requests, and
 * working connectors would be missing.
 * </p>
 */
@Service
public class ConnectorSearchService {

  /** Time a single search may take; no further one starts when less is left. */
  private static final Duration SEARCH_RESERVE = Duration.ofMinutes(3);
  /** Prices count as out of date after this many days when the detection of such prices is switched off. */
  private static final int DEFAULT_STALE_DAYS = 30;
  /** Other stock exchanges searched per security, those most instances state. */
  private static final int MAX_LISTINGS = 3;

  private static final Logger log = LoggerFactory.getLogger(ConnectorSearchService.class);

  private final SecuritycurrencyDefectService defectService;
  private final DefectSuggestionService suggestionService;
  private final SecurityEndService securityEndService;
  private final SecurityActionPeerService actionPeerService;
  private final SecurityStatePeerService statePeerService;
  private final SecurityLookupService lookupService;
  private final CurrencypairLookupService currencypairLookupService;
  private final PriceCurrencyDetector priceCurrencyDetector;
  private final GlobalparametersService globalparametersService;
  private final SecuritycurrencyDefectJpaRepository defects;
  private final SecuritycurrencyConnectorProposalJpaRepository proposals;
  private final HistoryquoteJpaRepository historyquotes;
  private final DividendJpaRepository dividends;
  private final TradingDaysPlusJpaRepository tradingDays;
  private final StockexchangeJpaRepository stockexchanges;
  private final StockexchangeMicJpaRepository stockexchangeMics;
  private final ObjectMapper objectMapper;

  public ConnectorSearchService(SecuritycurrencyDefectService defectService, DefectSuggestionService suggestionService,
      SecurityEndService securityEndService, SecurityActionPeerService actionPeerService,
      SecurityStatePeerService statePeerService, SecurityLookupService lookupService,
      CurrencypairLookupService currencypairLookupService, PriceCurrencyDetector priceCurrencyDetector,
      GlobalparametersService globalparametersService, SecuritycurrencyDefectJpaRepository defects,
      SecuritycurrencyConnectorProposalJpaRepository proposals, HistoryquoteJpaRepository historyquotes,
      DividendJpaRepository dividends, TradingDaysPlusJpaRepository tradingDays,
      StockexchangeJpaRepository stockexchanges, StockexchangeMicJpaRepository stockexchangeMics,
      ObjectMapper objectMapper) {
    this.defectService = defectService;
    this.suggestionService = suggestionService;
    this.securityEndService = securityEndService;
    this.actionPeerService = actionPeerService;
    this.statePeerService = statePeerService;
    this.lookupService = lookupService;
    this.currencypairLookupService = currencypairLookupService;
    this.priceCurrencyDetector = priceCurrencyDetector;
    this.globalparametersService = globalparametersService;
    this.defects = defects;
    this.proposals = proposals;
    this.historyquotes = historyquotes;
    this.dividends = dividends;
    this.tradingDays = tradingDays;
    this.stockexchanges = stockexchanges;
    this.stockexchangeMics = stockexchangeMics;
    this.objectMapper = objectMapper;
  }

  /**
   * Searches the corrections of every currency pair and public security with a defective connector and stores each
   * result at once. Instruments without a result come first, then those with the oldest one, so that a search that runs
   * out of time is continued by the next.
   *
   * @param available time until the task times out
   */
  public void search(Duration available) {
    long endNanos = System.nanoTime() + available.minus(SEARCH_RESERVE).toNanos();
    Set<Securitycurrency<?>> instruments = defectService.publicConnectorDefects(null).keySet();
    if (instruments.isEmpty()) {
      proposals.deleteAllInBatch();
      return;
    }
    proposals.deleteOthers(instruments.stream().map(Securitycurrency::getIdSecuritycurrency).toList());
    Map<Integer, SecuritycurrencyConnectorProposal> found = proposals
        .findByIdSecuritycurrencyIn(instruments.stream().map(Securitycurrency::getIdSecuritycurrency).toList()).stream()
        .collect(Collectors.toMap(SecuritycurrencyConnectorProposal::getIdSecuritycurrency, Function.identity()));
    Comparator<Securitycurrency<?>> notSearchedFirst = Comparator.comparing(
        sc -> found.containsKey(sc.getIdSecuritycurrency()) ? found.get(sc.getIdSecuritycurrency()).getCheckedAt()
            : LocalDateTime.MIN);
    List<Securitycurrency<?>> ordered = instruments.stream().sorted(notSearchedFirst).toList();
    List<Integer> ids = ordered.stream().map(Securitycurrency::getIdSecuritycurrency).toList();
    // First, because a missing security action explains the defect better than any connector
    List<Integer> securities = ordered.stream().filter(Security.class::isInstance)
        .map(Securitycurrency::getIdSecuritycurrency).toList();
    actionPeerService.checkDefective(securities);
    PeerStates states = statePeerService.ask(securities);
    int searched = 0;
    for (Integer id : ids) {
      if (Thread.currentThread().isInterrupted()) {
        throw new TaskInterruptException(new InterruptedException());
      }
      if (System.nanoTime() - endNanos > 0) {
        log.info("The connector search ended after {} of {} instruments, the next one continues", searched, ids.size());
        return;
      }
      searchOne(id, states);
      searched++;
    }
  }

  /** A failure concerns one instrument only and leaves its earlier result in place. */
  private void searchOne(Integer idSecuritycurrency, PeerStates states) {
    try {
      // Read again, because the user may have corrected the instrument since the search has started
      defectService.publicConnectorDefects(idSecuritycurrency)
          .forEach((instrument, defectsOf) -> store(instrument,
              instrument instanceof Security security ? search(security, defectsOf, states)
                  : search((Currencypair) instrument, defectsOf)));
    } catch (RuntimeException e) {
      if (e instanceof TaskInterruptException) {
        throw e;
      }
      log.warn("No connectors searched for instrument {}", idSecuritycurrency, e);
    }
  }

  private void store(Securitycurrency<?> instrument, ConnectorProposalResult result) {
    SecuritycurrencyConnectorProposal row = proposals.findByIdSecuritycurrency(instrument.getIdSecuritycurrency())
        .orElseGet(() -> new SecuritycurrencyConnectorProposal(instrument.getIdSecuritycurrency()));
    row.setResult(instrument, LocalDateTime.now(ZoneOffset.UTC).withNano(0), objectMapper.writeValueAsString(result));
    proposals.save(row);
  }

  private ConnectorProposalResult search(Currencypair pair, List<InstrumentDefect> ofPair) {
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    PriceOptions prices = rankPrices(pair, currencypairLookupService.deliveringConnectors(pair), List.of(), null,
        reliability(defects.findCurrencypairConnectorReliability()), today);
    return new ConnectorProposalResult(isDefective(DefectField.ID_CONNECTOR_HISTORY, ofPair) ? prices.history() : null,
        isDefective(DefectField.ID_CONNECTOR_INTRA, ofPair) ? prices.intraday() : null, null, null, null, null, null);
  }

  private ConnectorProposalResult search(Security security, List<InstrumentDefect> ofSecurity, PeerStates states) {
    boolean history = isDefective(DefectField.ID_CONNECTOR_HISTORY, ofSecurity);
    boolean intraday = isDefective(DefectField.ID_CONNECTOR_INTRA, ofSecurity);
    boolean dividend = isDefective(DefectField.ID_CONNECTOR_DIVIDEND, ofSecurity);
    // The closing prices are needed for the intraday connectors as well, to confirm their price
    Set<FeedSupport> requested = history || intraday ? EnumSet.of(FeedSupport.FS_HISTORY, FeedSupport.FS_INTRA)
        : EnumSet.noneOf(FeedSupport.class);
    if (dividend) {
      requested.add(FeedSupport.FS_DIVIDEND);
    }
    Integer id = security.getIdSecuritycurrency();
    SearchBase base = SearchBase.of(security, securityEndService.lastDeliveredPrice(id).orElse(null));
    PeerAnswers answers = suggestionService.askPeers(security, states.peers());
    List<PeerListing> peers = Stream.concat(states.listingsOf(id).stream(), answers.listings().stream()).toList();
    String mic = security.getStockexchange().getMic();
    DeliveringConnectors delivered = lookupService.deliveringConnectors(security, requested,
        Stream.of(DefectField.ID_CONNECTOR_HISTORY, DefectField.ID_CONNECTOR_INTRA, DefectField.ID_CONNECTOR_DIVIDEND)
            .filter(field -> isDefective(field, ofSecurity))
            .flatMap(field -> addressesToTry(security, field, isExhausted(field, ofSecurity), peers)).distinct()
            .toList());
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    Map<String, Map<String, Double>> reliability = reliabilityAt(security.getStockexchange(), today);
    PriceOptions prices = history || intraday ? rankPrices(security, delivered, peers, mic, reliability, today)
        : new PriceOptions(null, null);
    boolean elsewhere = history ? isNoneUsable(prices.history()) : intraday && isNoneUsable(prices.intraday());
    NewConnector deliveringHistory = history ? null
        : new NewConnector(security.getIdConnectorHistory(), DefectField.trimToNull(security.getUrlHistoryExtend()));
    Listings listings = elsewhere ? searchListings(security, peers, deliveringHistory, today)
        : new Listings(List.of(), 0);
    if (elsewhere && !history) {
      List<ConnectorAlternativeDto> further = intradayOfHistoryAddress(security);
      if (!further.isEmpty()) {
        prices = rankPrices(security, delivered.withIntraday(further), peers, mic, reliability, today);
      }
    }
    return new ConnectorProposalResult(history ? prices.history() : null, intraday ? prices.intraday() : null,
        dividend ? rankDividends(security, delivered, peers, reliability, today) : null, peers, listings.options(),
        new Unanswered(delivered.unansweredHistory(), listings.unanswered(), delivered.unansweredDividend(),
            states.unansweredOf(id) + answers.unanswered()),
        base);
  }

  private static boolean isNoneUsable(List<ConnectorOption> options) {
    return options.stream().allMatch(option -> option.problem() != null);
  }

  /**
   * Tests the address of the working closing prices for the intraday price, when no other intraday connector was found.
   * It is tried last, because it can belong to another exchange than the one of the security.
   */
  private List<ConnectorAlternativeDto> intradayOfHistoryAddress(Security security) {
    if (security.getIdConnectorHistory() == null) {
      return List.of();
    }
    KnownAddress history = new KnownAddress(FeedSupport.FS_HISTORY, security.getIdConnectorHistory(),
        DefectField.trimToNull(security.getUrlHistoryExtend()));
    List<KnownAddress> addresses = asIntraday(security, Stream.of(history))
        .filter(address -> !isPresent(security, DefectField.ID_CONNECTOR_INTRA, address)).toList();
    return addresses.isEmpty() ? List.of() : lookupService.deliveringIntraday(security, addresses);
  }

  private Map<String, Map<String, Double>> reliabilityAt(Stockexchange stockexchange, LocalDate today) {
    return reliability(defects.findConnectorReliability(stockexchange.getIdStockexchange(), today));
  }

  // ---- addresses of the other instances

  /**
   * The addresses with which other instances load the security and this one could load it too. The address of a price
   * belongs to a stock exchange, so only instances that carry the security there count; the distributions are the same
   * everywhere.
   */
  private Stream<KnownAddress> knownAddresses(Security security, DefectField field, List<PeerListing> peers) {
    return peers.stream().filter(peer -> isUsable(peer, field, security.getStockexchange().getMic()))
        .flatMap(peer -> peer.workingFeed(useOf(field)).stream())
        .filter(feed -> feed.idConnector() != null && suggestionService.accepts(security, field, feed.idConnector()))
        .map(feed -> new KnownAddress(field.getFeedSupport(), feed.idConnector(), feed.urlExtension()));
  }

  /**
   * History addresses as intraday ones. Most data sources use the same address for both, and an instance may have
   * corrected only the one of the closing prices.
   */
  private Stream<KnownAddress> asIntraday(Security security, Stream<KnownAddress> history) {
    return history
        .filter(address -> suggestionService.accepts(security, DefectField.ID_CONNECTOR_INTRA, address.idConnector()))
        .map(address -> new KnownAddress(FeedSupport.FS_INTRA, address.idConnector(), address.urlExtension()));
  }

  /**
   * The addresses to test for a defective field. The present one is tested only when it was given up after too many
   * failures, because the data source may deliver again; with any other cause the test would say nothing new.
   */
  private Stream<KnownAddress> addressesToTry(Security security, DefectField field, boolean exhausted,
      List<PeerListing> peers) {
    Stream<KnownAddress> present = exhausted ? Stream.of(new KnownAddress(field.getFeedSupport(),
        field.getValue(security), DefectField.trimToNull(field.getUrlExtend(security)))) : Stream.empty();
    return Stream.concat(present,
        knownAddresses(security, field, peers).filter(address -> !isPresent(security, field, address)));
  }

  private static boolean isExhausted(DefectField field, List<InstrumentDefect> ofInstrument) {
    return ofInstrument.stream()
        .anyMatch(defect -> defect.field.equals(field.getColumn()) && defect.cause == DefectCause.RETRY_EXHAUSTED);
  }

  private static boolean isUsable(PeerListing peer, DefectField field, String mic) {
    return field == DefectField.ID_CONNECTOR_DIVIDEND || mic != null && mic.equals(peer.mic());
  }

  private static boolean isPresent(Security security, DefectField field, KnownAddress address) {
    return address.idConnector().equals(field.getValue(security))
        && Objects.equals(address.urlExtension(), DefectField.trimToNull(field.getUrlExtend(security)));
  }

  private static FeedUse useOf(DefectField field) {
    return switch (field) {
    case ID_CONNECTOR_HISTORY -> FeedUse.HISTORY;
    case ID_CONNECTOR_INTRA -> FeedUse.INTRADAY;
    case ID_CONNECTOR_DIVIDEND -> FeedUse.DIVIDEND;
    default -> throw new IllegalArgumentException(field.name());
    };
  }

  // ---- other stock exchanges

  /** Other stock exchanges with their connectors, and the number of history connectors there that did not answer. */
  private record Listings(List<ListingOption> options, int unanswered) {
  }

  /**
   * Searches connectors for the stock exchanges on which other instances carry the security, those most of them state
   * first. Nothing can be tested for an exchange that is not recorded here, so it only becomes a hint. One of the other
   * kind is left out, because a used security cannot move between exchanges with and without market prices.
   *
   * @param deliveringHistory the present history connector when only the intraday one is defective, otherwise null
   */
  private Listings searchListings(Security security, List<PeerListing> peers, NewConnector deliveringHistory,
      LocalDate today) {
    Map<String, Long> instancesByMic = peers.stream().filter(peer -> !peer.isEnded(today)).map(PeerListing::mic)
        .filter(mic -> mic != null && !mic.equals(security.getStockexchange().getMic()))
        .collect(Collectors.groupingBy(Function.identity(), TreeMap::new, Collectors.counting()));
    List<String> mics = instancesByMic.entrySet().stream().sorted(Map.Entry.<String, Long>comparingByValue().reversed())
        .map(Map.Entry::getKey).toList();
    List<Stockexchange> exchanges = mics.stream().flatMap(mic -> stockexchanges.findByMic(mic).stream())
        .filter(exchange -> exchange.isNoMarketValue() == security.getStockexchange().isNoMarketValue())
        .limit(MAX_LISTINGS).toList();
    List<ListingOption> options = new ArrayList<>();
    int unanswered = 0;
    for (Stockexchange exchange : exchanges) {
      Security there = copyAt(security, exchange);
      List<KnownAddress> history = knownAddresses(there, DefectField.ID_CONNECTOR_HISTORY, peers).toList();
      Stream<KnownAddress> intraday = Stream.concat(knownAddresses(there, DefectField.ID_CONNECTOR_INTRA, peers),
          asIntraday(there, history.stream()));
      DeliveringConnectors delivered = lookupService.deliveringConnectors(there,
          EnumSet.of(FeedSupport.FS_HISTORY, FeedSupport.FS_INTRA),
          Stream.concat(history.stream(), intraday).distinct().toList());
      unanswered += delivered.unansweredHistory();
      PriceOptions prices = rankPrices(there, delivered, peers, exchange.getMic(), reliabilityAt(exchange, today),
          today);
      ListingEvaluation.optionAt(exchange.getMic(), exchange.getName(), prices.history(), prices.intraday(), peers,
          deliveringHistory).ifPresent(options::add);
    }
    mics.stream().filter(mic -> stockexchanges.findByMic(mic).isEmpty())
        .flatMap(mic -> unknownExchange(mic, peers, today)).limit(MAX_LISTINGS).forEach(options::add);
    return new Listings(options, unanswered);
  }

  /** The hint to an exchange that is not recorded here, if its MIC exists and an instance loads prices there. */
  private Stream<ListingOption> unknownExchange(String mic, List<PeerListing> peers, LocalDate today) {
    List<String> domains = PeerFacts.domains(peers, peer -> ListingEvaluation.isTradedAt(peer, mic, today));
    return domains.isEmpty() ? Stream.empty()
        : stockexchangeMics.findById(mic).stream()
            .map(known -> new ListingOption(mic, known.getName(), null, null, domains, null));
  }

  /** The security as it would be on another exchange; the copy is never saved. */
  private static Security copyAt(Security security, Stockexchange exchange) {
    Security copy = new Security();
    try {
      BeanUtils.copyProperties(copy, security);
    } catch (IllegalAccessException | InvocationTargetException e) {
      throw new IllegalStateException(e);
    }
    copy.setStockexchange(exchange);
    return copy;
  }

  // ---- ranking

  private record PriceOptions(List<ConnectorOption> history, List<ConnectorOption> intraday) {
  }

  private PriceOptions rankPrices(Securitycurrency<?> instrument, DeliveringConnectors delivered,
      List<PeerListing> peers, String mic, Map<String, Map<String, Double>> reliability, LocalDate today) {
    NavigableMap<LocalDate, Double> stored = storedCloses(instrument);
    Set<LocalDate> sessions = sessions(instrument, today);
    int staleDays = globalparametersService.getDefectStaleDays();
    Function<DefectField, Reference> reference = field -> new Reference(today,
        staleDays > 0 ? staleDays : DEFAULT_STALE_DAYS, stored, sessions,
        reliability.getOrDefault(field.getColumn(), Map.of()));
    List<ConnectorOption> history = ConnectorRanking.rankHistory(reference.apply(DefectField.ID_CONNECTOR_HISTORY),
        delivered.history().stream().map(h -> toCandidate(h, peers, mic)).toList(),
        instrument instanceof Security security ? priceCurrencyDetector.currencyOf(stored, security.getCurrency())
            : _ -> Optional.empty());
    return new PriceOptions(history, ConnectorRanking.rankIntraday(reference.apply(DefectField.ID_CONNECTOR_INTRA),
        latestClose(history, stored), delivered.intraday().stream().map(i -> toCandidate(i, peers, mic)).toList()));
  }

  /** The days of the past year up to yesterday on which a price is expected. */
  private Set<LocalDate> sessions(Securitycurrency<?> instrument, LocalDate today) {
    if (instrument instanceof Security security) {
      return tradingDays.getSessionsByStockexchange(List.of(security.getStockexchange().getIdStockexchange()),
          today.minusYears(1), today.minusDays(1)).stream().map(IStockexchangeTradingDate::getTradingDate)
          .collect(Collectors.toSet());
    }
    // Currencies are traded on every weekday but Christmas and New Year
    return today
        .minusYears(1).datesUntil(today).filter(day -> day.getDayOfWeek().getValue() <= 5
            && !(day.getMonthValue() == 12 && day.getDayOfMonth() == 25) && day.getDayOfYear() != 1)
        .collect(Collectors.toSet());
  }

  private List<ConnectorOption> rankDividends(Security security, DeliveringConnectors delivered,
      List<PeerListing> peers, Map<String, Map<String, Double>> reliability, LocalDate today) {
    // The peer may have used the very connector that is examined, so its dividends confirm nothing
    return DividendRanking.rank(today,
        toPayments(dividends.findByIdSecuritycurrencyAndCreateTypeNotOrderByExDateAsc(security.getIdSecuritycurrency(),
            CreateType.PEER_CREATED.getValue())),
        reliability.getOrDefault(DefectField.ID_CONNECTOR_DIVIDEND.getColumn(), Map.of()),
        delivered.dividend().stream()
            .map(d -> new DividendCandidate(d.connector().idConnector(), d.connector().readableName(),
                d.connector().urlExtension(), toPayments(d.dividends()),
                sourceDomains(DefectField.ID_CONNECTOR_DIVIDEND, d.connector(), peers, null)))
            .toList());
  }

  private static List<Payment> toPayments(List<Dividend> dividends) {
    return dividends.stream()
        .map(d -> new Payment(d.getExDate(), d.getAmount(), d.getAmountAdjusted(), d.getCurrency())).toList();
  }

  private static boolean isDefective(DefectField field, List<InstrumentDefect> ofInstrument) {
    return ofInstrument.stream().anyMatch(defect -> defect.field.equals(field.getColumn()));
  }

  /** The stored closing prices without those that only repeat the price of an earlier day. */
  private NavigableMap<LocalDate, Double> storedCloses(Securitycurrency<?> instrument) {
    NavigableMap<LocalDate, Double> closes = new TreeMap<>();
    for (IDateAndClose quote : historyquotes.getByIdSecuritycurrencyAndCreateTypeNotOrderByDate(
        instrument.getIdSecuritycurrency(), HistoryquoteCreateType.FILLED_NON_TRADE_DAY.getValue())) {
      closes.put(quote.getDate(), quote.getClose());
    }
    return closes;
  }

  /** Share of the instruments each connector works for, by field and connector. */
  private static Map<String, Map<String, Double>> reliability(List<ConnectorReliability> rows) {
    Map<String, Map<String, Double>> byField = new HashMap<>();
    for (ConnectorReliability row : rows) {
      // Smoothed, so that one working security counts less than ninety of a hundred
      byField.computeIfAbsent(row.getField(), _ -> new HashMap<>()).put(row.getIdConnector(),
          (row.getWorking() + 1.0) / (row.getSecurities() + 2.0));
    }
    return byField;
  }

  private static HistoryCandidate toCandidate(DeliveringConnectors.HistoryConnector delivered, List<PeerListing> peers,
      String mic) {
    ConnectorAlternativeDto connector = delivered.connector();
    return new HistoryCandidate(connector.idConnector(), connector.readableName(), connector.urlExtension(),
        delivered.quotes().stream().map(ConnectorSearchService::toQuote).toList(),
        sourceDomains(DefectField.ID_CONNECTOR_HISTORY, connector, peers, mic));
  }

  private static Quote toQuote(Historyquote quote) {
    return new Quote(quote.getDate(), quote.getClose(),
        quote.getOpen() != null && quote.getHigh() != null && quote.getLow() != null);
  }

  private static IntradayCandidate toCandidate(ConnectorAlternativeDto connector, List<PeerListing> peers, String mic) {
    return new IntradayCandidate(connector.idConnector(), connector.readableName(), connector.urlExtension(),
        connector.sampleDate(), connector.sampleValue(),
        sourceDomains(DefectField.ID_CONNECTOR_INTRA, connector, peers, mic));
  }

  /** The GTNet instances that load the security with this address, for a price on the same stock exchange. */
  private static List<String> sourceDomains(DefectField field, ConnectorAlternativeDto connector,
      List<PeerListing> peers, String mic) {
    return PeerFacts
        .domains(peers,
            peer -> isUsable(peer, field, mic) && peer.workingFeed(useOf(field))
                .filter(feed -> connector.idConnector().equals(feed.idConnector())
                    && Objects.equals(DefectField.trimToNull(connector.urlExtension()), feed.urlExtension()))
                .isPresent());
  }

  /** The best history connector knows a newer price than the stored history of a defective security. */
  private static Quote latestClose(List<ConnectorOption> history, NavigableMap<LocalDate, Double> stored) {
    if (!history.isEmpty() && history.getFirst().problem() == null) {
      return new Quote(history.getFirst().lastDate(), history.getFirst().lastPrice(), false);
    }
    return stored.isEmpty() ? null : new Quote(stored.lastKey(), stored.lastEntry().getValue(), false);
  }
}
