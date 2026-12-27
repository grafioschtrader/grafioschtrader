package grafioschtrader.defect;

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

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import grafiosch.common.UserAccessHelper;
import grafiosch.entities.TaskDataChange;
import grafiosch.entities.User;
import grafiosch.exceptions.TaskInterruptException;
import grafiosch.repository.TaskDataChangeJpaRepository;
import grafiosch.types.ProgressStateType;
import grafiosch.types.TaskDataExecPriority;
import grafioschtrader.connector.instrument.IFeedConnector.FeedSupport;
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
import grafioschtrader.gtnet.SecurityActionPeerService;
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
import grafioschtrader.repository.TradingDaysPlusJpaRepository;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.service.SecurityActionHintService;
import grafioschtrader.types.HistoryquoteCreateType;
import grafioschtrader.types.TaskTypeExtended;
import tools.jackson.databind.ObjectMapper;

/**
 * Searches corrections for all currency pairs and public securities with a defective history, intraday or dividend
 * connector, so that many of them can be corrected in one go. A background task asks the other GTNet instances for missing security actions and
 * for the ends of the securities, tests the connectors, measures what they deliver against the stored data and keeps
 * the ordered result; nothing changes a security. The user takes the corrections over through the normal save of the
 * instrument.
 *
 * <p>
 * The instruments are searched one after the other: with several at a time the data providers refuse requests, and
 * working connectors would be missing. A private security is left out, because its ISIN must not leave the installation
 * without the action of its owner. For a currency pair only the connectors are searched: it never ends, and the other
 * instances are not asked about it.
 * </p>
 */
@Service
public class ConnectorProposalService {

  /** The connectors of an older search are no longer shown. */
  static final int VALID_DAYS = 30;

  /** Time a single search may take; no further one starts when less is left. */
  private static final Duration SEARCH_RESERVE = Duration.ofMinutes(3);
  /** Prices count as out of date after this many days when the detection of such prices is switched off. */
  private static final int DEFAULT_STALE_DAYS = 30;

  private static final Logger log = LoggerFactory.getLogger(ConnectorProposalService.class);
  private static final TaskTypeExtended TASK_TYPE = TaskTypeExtended.DEFECT_CONNECTOR_SEARCH;

  private final SecuritycurrencyDefectService defectService;
  private final DefectSuggestionService suggestionService;
  private final DefectSolutionService solutionService;
  private final SecurityActionPeerService actionPeerService;
  private final SecurityLookupService lookupService;
  private final CurrencypairLookupService currencypairLookupService;
  private final PriceCurrencyDetector priceCurrencyDetector;
  private final GlobalparametersService globalparametersService;
  private final SecuritycurrencyDefectJpaRepository defects;
  private final SecuritycurrencyConnectorProposalJpaRepository proposals;
  private final HistoryquoteJpaRepository historyquotes;
  private final DividendJpaRepository dividends;
  private final TradingDaysPlusJpaRepository tradingDays;
  private final TaskDataChangeJpaRepository tasks;
  private final ObjectMapper objectMapper;

  public ConnectorProposalService(SecuritycurrencyDefectService defectService,
      DefectSuggestionService suggestionService, DefectSolutionService solutionService,
      SecurityActionPeerService actionPeerService, SecurityLookupService lookupService,
      CurrencypairLookupService currencypairLookupService, PriceCurrencyDetector priceCurrencyDetector,
      GlobalparametersService globalparametersService, SecuritycurrencyDefectJpaRepository defects,
      SecuritycurrencyConnectorProposalJpaRepository proposals, HistoryquoteJpaRepository historyquotes,
      DividendJpaRepository dividends, TradingDaysPlusJpaRepository tradingDays, TaskDataChangeJpaRepository tasks,
      ObjectMapper objectMapper) {
    this.defectService = defectService;
    this.suggestionService = suggestionService;
    this.solutionService = solutionService;
    this.actionPeerService = actionPeerService;
    this.lookupService = lookupService;
    this.currencypairLookupService = currencypairLookupService;
    this.priceCurrencyDetector = priceCurrencyDetector;
    this.globalparametersService = globalparametersService;
    this.defects = defects;
    this.proposals = proposals;
    this.historyquotes = historyquotes;
    this.dividends = dividends;
    this.tradingDays = tradingDays;
    this.tasks = tasks;
    this.objectMapper = objectMapper;
  }

  // ---- view

  /**
   * Lists the defective connectors of the public securities and currency pairs with the connectors the last search
   * found, and for an administrator the securities among them that can end.
   *
   * @param user the caller, whose rights decide whether a save creates a change request
   * @return the rows, one without options when the instrument has not been searched or nothing was found
   */
  public ConnectorProposals getProposals(User user) {
    Map<Securitycurrency<?>, List<InstrumentDefect>> defective = defectService.publicConnectorDefects(null);
    Corrections found = corrections(user, defective.keySet());
    List<ConnectorProposalRow> rows = new ArrayList<>();
    List<EndProposalRow> ends = new ArrayList<>();
    defective.forEach((instrument, ofInstrument) -> {
      boolean changeRequest = !UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, instrument);
      ofInstrument.forEach(defect -> rows.add(toRow(instrument, defect, found, changeRequest)));
      List<EndOption> options = found.ends().get(instrument.getIdSecuritycurrency());
      if (options != null && instrument instanceof Security security) {
        ends.add(toRow(security, ofInstrument, found, options));
      }
    });
    return new ConnectorProposals(UserAccessHelper.isAdmin(user), isPending(), rows, ends);
  }

  /**
   * Adds to defective instruments how they can be repaired, as far as it is known without a new request to anybody.
   *
   * @param user   the caller; only an administrator learns of security actions and ends
   * @param groups the visible defective instruments
   */
  public void addSolutions(User user, List<InstrumentDefectGroup> groups) {
    Map<Integer, InstrumentDefectGroup> candidates = groups.stream()
        .filter(group -> !group.defects.isEmpty() && ("C".equals(group.dtype)
            || SecurityActionHintService.isEligible(group.isin, group.idTenantPrivate)))
        .collect(Collectors.toMap(group -> group.idSecuritycurrency, Function.identity()));
    if (candidates.isEmpty()) {
      return;
    }
    Set<Securitycurrency<?>> instruments = Set.copyOf(defects.findInstruments(List.copyOf(candidates.keySet())));
    Corrections found = corrections(user, instruments);
    for (Securitycurrency<?> instrument : instruments) {
      InstrumentDefectGroup group = candidates.get(instrument.getIdSecuritycurrency());
      group.setSolution(solutionOf(instrument, group.defects, found));
    }
  }

  /** The first of the known solutions, in the order of {@link DefectSolutionKind}. */
  private static DefectSolution solutionOf(Securitycurrency<?> instrument, List<InstrumentDefect> ofInstrument,
      Corrections found) {
    Integer id = instrument.getIdSecuritycurrency();
    DefectSolution action = found.actions().get(id);
    DefectSolutionKind preferred = found.preferred(id);
    if (preferred == DefectSolutionKind.SECURITY_ACTION) {
      return action;
    }
    if (preferred == DefectSolutionKind.END) {
      return new DefectSolution(preferred, null, found.ends().get(id).getFirst().activeToDate());
    }
    boolean connector = ofInstrument.stream().filter(defect -> DefectField.fromColumn(defect.field).isPresent())
        .anyMatch(defect -> isRecommended(options(instrument, DefectField.fromColumn(defect.field).get(), found)));
    return connector ? new DefectSolution(DefectSolutionKind.CONNECTOR, null, null) : action;
  }

  /**
   * What is known about the correction of some instruments.
   *
   * @param proposals the usable results of the last search by instrument
   * @param results   the content of these results
   * @param actions   the missing security actions, empty for a caller who is no administrator
   * @param ends      the possible ends, empty for a caller who is no administrator
   */
  private record Corrections(Map<Integer, SecuritycurrencyConnectorProposal> proposals,
      Map<Integer, ConnectorProposalResult> results, Map<Integer, DefectSolution> actions,
      Map<Integer, List<EndOption>> ends) {

    /** What repairs the instrument better than a connector, null when nothing is known. */
    DefectSolutionKind preferred(Integer id) {
      DefectSolution action = actions.get(id);
      return action != null && action.kind() == DefectSolutionKind.SECURITY_ACTION ? action.kind()
          : EndOption.isRecommended(ends.get(id)) ? DefectSolutionKind.END : null;
    }
  }

  private Corrections corrections(User user, Set<Securitycurrency<?>> instruments) {
    Map<Integer, SecuritycurrencyConnectorProposal> usable = new HashMap<>();
    Map<Integer, ConnectorProposalResult> results = new HashMap<>();
    Map<Integer, SecuritycurrencyConnectorProposal> stored = findProposals(instruments);
    for (Securitycurrency<?> instrument : instruments) {
      SecuritycurrencyConnectorProposal proposal = stored.get(instrument.getIdSecuritycurrency());
      ConnectorProposalResult result = proposal == null || !isUsable(proposal, instrument) ? null
          : readResult(proposal);
      if (result != null) {
        usable.put(instrument.getIdSecuritycurrency(), proposal);
        results.put(instrument.getIdSecuritycurrency(), result);
      }
    }
    if (!UserAccessHelper.isAdmin(user)) {
      return new Corrections(usable, results, Map.of(), Map.of());
    }
    List<Security> securities = instruments.stream().filter(Security.class::isInstance).map(Security.class::cast)
        .toList();
    Map<Integer, DefectSolution> actions = solutionService.missingActions(securities);
    return new Corrections(usable, results, actions, solutionService.ends(securities, results, actions));
  }

  private Map<Integer, SecuritycurrencyConnectorProposal> findProposals(Set<Securitycurrency<?>> instruments) {
    return instruments.isEmpty() ? Map.of()
        : proposals
            .findByIdSecuritycurrencyIn(instruments.stream().map(Securitycurrency::getIdSecuritycurrency).toList())
            .stream()
            .collect(Collectors.toMap(SecuritycurrencyConnectorProposal::getIdSecuritycurrency, Function.identity()));
  }

  private static boolean isUsable(SecuritycurrencyConnectorProposal proposal, Securitycurrency<?> instrument) {
    return proposal.getCheckedAt().isAfter(now().minusDays(VALID_DAYS)) && proposal.isOfPresentListing(instrument);
  }

  private ConnectorProposalResult readResult(SecuritycurrencyConnectorProposal proposal) {
    try {
      return objectMapper.readValue(proposal.getResultJson(), ConnectorProposalResult.class);
    } catch (RuntimeException e) {
      log.warn("The connectors found for instrument {} cannot be read: {}", proposal.getIdSecuritycurrency(),
          e.getMessage());
      return null;
    }
  }

  private static ConnectorProposalRow toRow(Securitycurrency<?> instrument, InstrumentDefect defect, Corrections found,
      boolean changeRequest) {
    Integer id = instrument.getIdSecuritycurrency();
    DefectField field = DefectField.fromColumn(defect.field).orElseThrow();
    ConnectorProposalResult result = found.results().get(id);
    boolean searched = result != null && result.of(field) != null;
    List<ConnectorOption> options = options(instrument, field, found);
    DefectSolutionKind preferred = found.preferred(id);
    Security security = instrument instanceof Security s ? s : null;
    return new ConnectorProposalRow(id, security == null ? "C" : "S", instrument.getName(),
        security == null ? null : security.getIsin(),
        instrument instanceof Currencypair pair ? pair.getToCurrency() : security.getCurrency(),
        security == null ? null : security.getStockexchange().getName(), defect.field, defect.cause,
        defect.lastSuccessDate, searched ? found.proposals().get(id).getCheckedAt() : null, changeRequest,
        preferred == null && isRecommended(options), preferred, options);
  }

  private static EndProposalRow toRow(Security security, List<InstrumentDefect> ofSecurity, Corrections found,
      List<EndOption> options) {
    SecuritycurrencyConnectorProposal proposal = found.proposals().get(security.getIdSecuritycurrency());
    return new EndProposalRow(security.getIdSecuritycurrency(), security.getName(), security.getIsin(),
        security.getCurrency(), security.getStockexchange().getName(),
        ofSecurity.stream().filter(defect -> DefectField.ID_CONNECTOR_HISTORY.getColumn().equals(defect.field))
            .map(defect -> defect.lastSuccessDate).filter(Objects::nonNull).findFirst().orElse(null),
        proposal == null || options.getFirst().local() ? null : proposal.getCheckedAt(),
        EndOption.isRecommended(options), options);
  }

  /** The connectors found for a field without the present one, empty when they were not searched. */
  private static List<ConnectorOption> options(Securitycurrency<?> instrument, DefectField field,
      Corrections found) {
    ConnectorProposalResult result = found.results().get(instrument.getIdSecuritycurrency());
    List<ConnectorOption> searched = result == null ? null : result.of(field);
    return searched == null ? List.of()
        : searched.stream().filter(option -> !isPresent(instrument, field, option)).toList();
  }

  private static boolean isRecommended(List<ConnectorOption> options) {
    return !options.isEmpty() && options.getFirst().confirmed();
  }

  /** The present connector is the defective one; saving it again would change nothing. */
  private static boolean isPresent(Securitycurrency<?> instrument, DefectField field, ConnectorOption option) {
    return option.idConnector().equals(field.getValue(instrument)) && Objects
        .equals(DefectField.trimToNull(option.urlExtension()), DefectField.trimToNull(field.getUrlExtend(instrument)));
  }

  // ---- start

  /** Enqueues a search. Nothing is enqueued while one is waiting or running. */
  public void start() {
    if (!isPending()) {
      tasks.save(new TaskDataChange(TASK_TYPE, TaskDataExecPriority.PRIO_NORMAL));
    }
  }

  private boolean isPending() {
    return List.of(ProgressStateType.PROG_WAITING, ProgressStateType.PROG_RUNNING).stream()
        .anyMatch(state -> tasks.existsByIdTaskAndProgressStateType(TASK_TYPE.getValue(), state.getValue()));
  }

  // ---- search

  /**
   * Searches the corrections of every currency pair and public security with a defective connector and stores each
   * result at once. Instruments without a result come first, then those with the oldest one, so that a search that runs out of time is
   * continued by the next.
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
    Map<Integer, SecuritycurrencyConnectorProposal> found = findProposals(instruments);
    Comparator<Securitycurrency<?>> notSearchedFirst = Comparator
        .comparing(sc -> found.containsKey(sc.getIdSecuritycurrency())
            ? found.get(sc.getIdSecuritycurrency()).getCheckedAt()
            : LocalDateTime.MIN);
    List<Securitycurrency<?>> ordered = instruments.stream().sorted(notSearchedFirst).toList();
    List<Integer> ids = ordered.stream().map(Securitycurrency::getIdSecuritycurrency).toList();
    // First, because a missing security action explains the defect better than any connector
    actionPeerService.checkDefective(ordered.stream().filter(Security.class::isInstance)
        .map(Securitycurrency::getIdSecuritycurrency).toList());
    int searched = 0;
    for (Integer id : ids) {
      if (Thread.currentThread().isInterrupted()) {
        throw new TaskInterruptException(new InterruptedException());
      }
      if (System.nanoTime() - endNanos > 0) {
        log.info("The connector search ended after {} of {} instruments, the next one continues", searched, ids.size());
        return;
      }
      searchOne(id);
      searched++;
    }
  }

  /** A failure concerns one instrument only and leaves its earlier result in place. */
  private void searchOne(Integer idSecuritycurrency) {
    try {
      // Read again, because the user may have corrected the instrument since the search has started
      defectService.publicConnectorDefects(idSecuritycurrency).forEach((instrument, defectsOf) -> store(instrument,
          instrument instanceof Security security ? search(security, defectsOf)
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
    row.setResult(instrument, now(), objectMapper.writeValueAsString(result));
    proposals.save(row);
  }

  private ConnectorProposalResult search(Currencypair pair, List<InstrumentDefect> ofPair) {
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    PriceOptions prices = rankPrices(pair, currencypairLookupService.deliveringConnectors(pair), List.of(),
        reliability(defects.findCurrencypairConnectorReliability()), today);
    return new ConnectorProposalResult(
        isDefective(DefectField.ID_CONNECTOR_HISTORY, ofPair) ? prices.history() : null,
        isDefective(DefectField.ID_CONNECTOR_INTRA, ofPair) ? prices.intraday() : null, null, null);
  }

  private ConnectorProposalResult search(Security security, List<InstrumentDefect> ofSecurity) {
    boolean history = isDefective(DefectField.ID_CONNECTOR_HISTORY, ofSecurity);
    boolean intraday = isDefective(DefectField.ID_CONNECTOR_INTRA, ofSecurity);
    boolean dividend = isDefective(DefectField.ID_CONNECTOR_DIVIDEND, ofSecurity);
    // The closing prices are needed for the intraday connectors as well, to confirm their price
    Set<FeedSupport> requested = history || intraday ? EnumSet.of(FeedSupport.FS_HISTORY, FeedSupport.FS_INTRA)
        : EnumSet.noneOf(FeedSupport.class);
    if (dividend) {
      requested.add(FeedSupport.FS_DIVIDEND);
    }
    PeerAnswers answers = suggestionService.askPeers(security, ofSecurity);
    List<DefectSuggestion> peers = answers.connectors();
    DeliveringConnectors delivered = lookupService.deliveringConnectors(security, requested,
        peers.stream()
            .flatMap(suggestion -> DefectField.fromColumn(suggestion.field).stream().map(
                field -> new KnownAddress(field.getFeedSupport(), suggestion.connectorId, suggestion.urlExtension)))
            .toList());
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    Map<String, Map<String, Double>> reliability = reliability(
        defects.findConnectorReliability(security.getStockexchange().getIdStockexchange(), today));
    PriceOptions prices = history || intraday ? rankPrices(security, delivered, peers, reliability, today)
        : new PriceOptions(null, null);
    return new ConnectorProposalResult(history ? prices.history() : null, intraday ? prices.intraday() : null,
        dividend ? rankDividends(security, delivered, peers, reliability, today) : null, answers.listings());
  }

  private record PriceOptions(List<ConnectorOption> history, List<ConnectorOption> intraday) {
  }

  private PriceOptions rankPrices(Securitycurrency<?> instrument, DeliveringConnectors delivered,
      List<DefectSuggestion> peers, Map<String, Map<String, Double>> reliability, LocalDate today) {
    NavigableMap<LocalDate, Double> stored = storedCloses(instrument);
    Set<LocalDate> sessions = sessions(instrument, today);
    int staleDays = globalparametersService.getDefectStaleDays();
    Function<DefectField, Reference> reference = field -> new Reference(today,
        staleDays > 0 ? staleDays : DEFAULT_STALE_DAYS, stored, sessions,
        reliability.getOrDefault(field.getColumn(), Map.of()));
    List<ConnectorOption> history = ConnectorRanking.rankHistory(reference.apply(DefectField.ID_CONNECTOR_HISTORY),
        delivered.history().stream().map(h -> toCandidate(h, peers)).toList(),
        instrument instanceof Security security ? priceCurrencyDetector.currencyOf(stored, security.getCurrency())
            : _ -> Optional.empty());
    return new PriceOptions(history, ConnectorRanking.rankIntraday(reference.apply(DefectField.ID_CONNECTOR_INTRA),
        latestClose(history, stored), delivered.intraday().stream().map(i -> toCandidate(i, peers)).toList()));
  }

  /** The days of the past year up to yesterday on which a price is expected. */
  private Set<LocalDate> sessions(Securitycurrency<?> instrument, LocalDate today) {
    if (instrument instanceof Security security) {
      return tradingDays
          .getSessionsByStockexchange(List.of(security.getStockexchange().getIdStockexchange()), today.minusYears(1),
              today.minusDays(1))
          .stream().map(IStockexchangeTradingDate::getTradingDate).collect(Collectors.toSet());
    }
    // Currencies are traded on every weekday but Christmas and New Year
    return today.minusYears(1).datesUntil(today).filter(day -> day.getDayOfWeek().getValue() <= 5
        && !(day.getMonthValue() == 12 && day.getDayOfMonth() == 25) && day.getDayOfYear() != 1)
        .collect(Collectors.toSet());
  }

  private List<ConnectorOption> rankDividends(Security security, DeliveringConnectors delivered,
      List<DefectSuggestion> peers, Map<String, Map<String, Double>> reliability, LocalDate today) {
    return DividendRanking.rank(today,
        toPayments(dividends.findByIdSecuritycurrencyOrderByExDateAsc(security.getIdSecuritycurrency())),
        reliability.getOrDefault(DefectField.ID_CONNECTOR_DIVIDEND.getColumn(), Map.of()),
        delivered.dividend().stream()
            .map(d -> new DividendCandidate(d.connector().idConnector(), d.connector().readableName(),
                d.connector().urlExtension(), toPayments(d.dividends()),
                sourceDomains(DefectField.ID_CONNECTOR_DIVIDEND, d.connector(), peers)))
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

  private static HistoryCandidate toCandidate(DeliveringConnectors.HistoryConnector delivered,
      List<DefectSuggestion> peers) {
    ConnectorAlternativeDto connector = delivered.connector();
    return new HistoryCandidate(connector.idConnector(), connector.readableName(), connector.urlExtension(),
        delivered.quotes().stream().map(ConnectorProposalService::toQuote).toList(),
        sourceDomains(DefectField.ID_CONNECTOR_HISTORY, connector, peers));
  }

  private static Quote toQuote(Historyquote quote) {
    return new Quote(quote.getDate(), quote.getClose(),
        quote.getOpen() != null && quote.getHigh() != null && quote.getLow() != null);
  }

  private static IntradayCandidate toCandidate(ConnectorAlternativeDto connector, List<DefectSuggestion> peers) {
    return new IntradayCandidate(connector.idConnector(), connector.readableName(), connector.urlExtension(),
        connector.sampleDate(), connector.sampleValue(),
        sourceDomains(DefectField.ID_CONNECTOR_INTRA, connector, peers));
  }

  /** The GTNet instances that load the security with this address. */
  private static List<String> sourceDomains(DefectField field, ConnectorAlternativeDto connector,
      List<DefectSuggestion> peers) {
    return peers.stream()
        .filter(peer -> field.getColumn().equals(peer.field) && connector.idConnector().equals(peer.connectorId)
            && Objects.equals(connector.urlExtension(), peer.urlExtension))
        .flatMap(peer -> peer.sourceDomains.stream()).distinct().toList();
  }

  /** The best history connector knows a newer price than the stored history of a defective security. */
  private static Quote latestClose(List<ConnectorOption> history, NavigableMap<LocalDate, Double> stored) {
    if (!history.isEmpty() && history.getFirst().problem() == null) {
      return new Quote(history.getFirst().lastDate(), history.getFirst().lastPrice(), false);
    }
    return stored.isEmpty() ? null : new Quote(stored.lastKey(), stored.lastEntry().getValue(), false);
  }

  private static LocalDateTime now() {
    return LocalDateTime.now(ZoneOffset.UTC).withNano(0);
  }
}
