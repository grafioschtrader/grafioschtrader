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
import grafioschtrader.entities.Dividend;
import grafioschtrader.entities.Historyquote;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritycurrencyConnectorProposal;
import grafioschtrader.gtnet.SecurityActionPeerService;
import grafioschtrader.instrument.lookup.DeliveringConnectors;
import grafioschtrader.instrument.lookup.DeliveringConnectors.KnownAddress;
import grafioschtrader.instrument.lookup.SecurityLookupService;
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
 * Searches corrections for all public securities with a defective history, intraday or dividend connector, so that many
 * of them can be corrected in one go. A background task asks the other GTNet instances for missing security actions and
 * for the ends of the securities, tests the connectors, measures what they deliver against the stored data and keeps
 * the ordered result; nothing changes a security. The user takes the corrections over through the normal save of the
 * security.
 *
 * <p>
 * The securities are searched one after the other: with several at a time the data providers refuse requests, and
 * working connectors would be missing. A private security is left out, because its ISIN must not leave the installation
 * without the action of its owner.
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
      GlobalparametersService globalparametersService, SecuritycurrencyDefectJpaRepository defects,
      SecuritycurrencyConnectorProposalJpaRepository proposals, HistoryquoteJpaRepository historyquotes,
      DividendJpaRepository dividends, TradingDaysPlusJpaRepository tradingDays, TaskDataChangeJpaRepository tasks,
      ObjectMapper objectMapper) {
    this.defectService = defectService;
    this.suggestionService = suggestionService;
    this.solutionService = solutionService;
    this.actionPeerService = actionPeerService;
    this.lookupService = lookupService;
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
   * Lists the defective connectors of the public securities with the connectors the last search found, and for an
   * administrator the securities among them that can end.
   *
   * @param user the caller, whose rights decide whether a save creates a change request
   * @return the rows, one without options when the security has not been searched or nothing was found
   */
  public ConnectorProposals getProposals(User user) {
    Map<Security, List<InstrumentDefect>> defective = defectService.publicConnectorDefects(null);
    Corrections found = corrections(user, defective.keySet());
    List<ConnectorProposalRow> rows = new ArrayList<>();
    List<EndProposalRow> ends = new ArrayList<>();
    defective.forEach((security, ofSecurity) -> {
      boolean changeRequest = !UserAccessHelper.hasRightsOrPrivilegesForEditingOrDelete(user, security);
      ofSecurity.forEach(defect -> rows.add(toRow(security, defect, found, changeRequest)));
      List<EndOption> options = found.ends().get(security.getIdSecuritycurrency());
      if (options != null) {
        ends.add(toRow(security, ofSecurity, found, options));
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
        .filter(group -> "S".equals(group.dtype) && !group.defects.isEmpty()
            && SecurityActionHintService.isEligible(group.isin, group.idTenantPrivate))
        .collect(Collectors.toMap(group -> group.idSecuritycurrency, Function.identity()));
    if (candidates.isEmpty()) {
      return;
    }
    Set<Security> securities = defects.findInstruments(List.copyOf(candidates.keySet())).stream()
        .filter(Security.class::isInstance).map(Security.class::cast).collect(Collectors.toSet());
    Corrections found = corrections(user, securities);
    for (Security security : securities) {
      InstrumentDefectGroup group = candidates.get(security.getIdSecuritycurrency());
      group.setSolution(solutionOf(security, group.defects, found));
    }
  }

  /** The first of the known solutions, in the order of {@link DefectSolutionKind}. */
  private static DefectSolution solutionOf(Security security, List<InstrumentDefect> ofSecurity, Corrections found) {
    Integer id = security.getIdSecuritycurrency();
    DefectSolution action = found.actions().get(id);
    DefectSolutionKind preferred = found.preferred(id);
    if (preferred == DefectSolutionKind.SECURITY_ACTION) {
      return action;
    }
    if (preferred == DefectSolutionKind.END) {
      return new DefectSolution(preferred, null, found.ends().get(id).getFirst().activeToDate());
    }
    boolean connector = ofSecurity.stream().filter(defect -> DefectField.fromColumn(defect.field).isPresent())
        .anyMatch(defect -> isRecommended(options(security, DefectField.fromColumn(defect.field).get(), found)));
    return connector ? new DefectSolution(DefectSolutionKind.CONNECTOR, null, null) : action;
  }

  /**
   * What is known about the correction of some securities.
   *
   * @param proposals the usable results of the last search by security
   * @param results   the content of these results
   * @param actions   the missing security actions, empty for a caller who is no administrator
   * @param ends      the possible ends, empty for a caller who is no administrator
   */
  private record Corrections(Map<Integer, SecuritycurrencyConnectorProposal> proposals,
      Map<Integer, ConnectorProposalResult> results, Map<Integer, DefectSolution> actions,
      Map<Integer, List<EndOption>> ends) {

    /** What repairs the security better than a connector, null when nothing is known. */
    DefectSolutionKind preferred(Integer id) {
      DefectSolution action = actions.get(id);
      return action != null && action.kind() == DefectSolutionKind.SECURITY_ACTION ? action.kind()
          : EndOption.isRecommended(ends.get(id)) ? DefectSolutionKind.END : null;
    }
  }

  private Corrections corrections(User user, Set<Security> securities) {
    Map<Integer, SecuritycurrencyConnectorProposal> usable = new HashMap<>();
    Map<Integer, ConnectorProposalResult> results = new HashMap<>();
    Map<Integer, SecuritycurrencyConnectorProposal> stored = findProposals(securities);
    for (Security security : securities) {
      SecuritycurrencyConnectorProposal proposal = stored.get(security.getIdSecuritycurrency());
      ConnectorProposalResult result = proposal == null || !isUsable(proposal, security) ? null : readResult(proposal);
      if (result != null) {
        usable.put(security.getIdSecuritycurrency(), proposal);
        results.put(security.getIdSecuritycurrency(), result);
      }
    }
    if (!UserAccessHelper.isAdmin(user)) {
      return new Corrections(usable, results, Map.of(), Map.of());
    }
    Map<Integer, DefectSolution> actions = solutionService.missingActions(securities);
    return new Corrections(usable, results, actions, solutionService.ends(securities, results, actions));
  }

  private Map<Integer, SecuritycurrencyConnectorProposal> findProposals(Set<Security> securities) {
    return securities.isEmpty() ? Map.of()
        : proposals.findByIdSecuritycurrencyIn(securities.stream().map(Security::getIdSecuritycurrency).toList())
            .stream()
            .collect(Collectors.toMap(SecuritycurrencyConnectorProposal::getIdSecuritycurrency, Function.identity()));
  }

  private static boolean isUsable(SecuritycurrencyConnectorProposal proposal, Security security) {
    return proposal.getCheckedAt().isAfter(now().minusDays(VALID_DAYS))
        && Objects.equals(proposal.getIsin(), security.getIsin())
        && Objects.equals(proposal.getIdStockexchange(), security.getStockexchange().getIdStockexchange());
  }

  private ConnectorProposalResult readResult(SecuritycurrencyConnectorProposal proposal) {
    try {
      return objectMapper.readValue(proposal.getResultJson(), ConnectorProposalResult.class);
    } catch (RuntimeException e) {
      log.warn("The connectors found for security {} cannot be read: {}", proposal.getIdSecuritycurrency(),
          e.getMessage());
      return null;
    }
  }

  private static ConnectorProposalRow toRow(Security security, InstrumentDefect defect, Corrections found,
      boolean changeRequest) {
    Integer id = security.getIdSecuritycurrency();
    DefectField field = DefectField.fromColumn(defect.field).orElseThrow();
    ConnectorProposalResult result = found.results().get(id);
    boolean searched = result != null && result.of(field) != null;
    List<ConnectorOption> options = options(security, field, found);
    DefectSolutionKind preferred = found.preferred(id);
    return new ConnectorProposalRow(security.getIdSecuritycurrency(), security.getName(), security.getIsin(),
        security.getCurrency(), security.getStockexchange().getName(), defect.field, defect.cause,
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
  private static List<ConnectorOption> options(Security security, DefectField field, Corrections found) {
    ConnectorProposalResult result = found.results().get(security.getIdSecuritycurrency());
    List<ConnectorOption> searched = result == null ? null : result.of(field);
    return searched == null ? List.of()
        : searched.stream().filter(option -> !isPresent(security, field, option)).toList();
  }

  private static boolean isRecommended(List<ConnectorOption> options) {
    return !options.isEmpty() && options.getFirst().confirmed();
  }

  /** The present connector is the defective one; saving it again would change nothing. */
  private static boolean isPresent(Security security, DefectField field, ConnectorOption option) {
    return option.idConnector().equals(field.getValue(security)) && Objects
        .equals(DefectField.trimToNull(option.urlExtension()), DefectField.trimToNull(field.getUrlExtend(security)));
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
   * Searches the corrections of every public security with a defective connector and stores each result at once.
   * Securities without a result come first, then those with the oldest one, so that a search that runs out of time is
   * continued by the next.
   *
   * @param available time until the task times out
   */
  public void search(Duration available) {
    long endNanos = System.nanoTime() + available.minus(SEARCH_RESERVE).toNanos();
    Set<Security> securities = defectService.publicConnectorDefects(null).keySet();
    if (securities.isEmpty()) {
      proposals.deleteAllInBatch();
      return;
    }
    proposals.deleteOthers(securities.stream().map(Security::getIdSecuritycurrency).toList());
    Map<Integer, SecuritycurrencyConnectorProposal> found = findProposals(securities);
    List<Integer> ids = securities.stream().map(Security::getIdSecuritycurrency)
        .sorted(Comparator.comparing(id -> found.containsKey(id) ? found.get(id).getCheckedAt() : LocalDateTime.MIN))
        .toList();
    // First, because a missing security action explains the defect better than any connector
    actionPeerService.checkDefective(ids);
    int searched = 0;
    for (Integer id : ids) {
      if (Thread.currentThread().isInterrupted()) {
        throw new TaskInterruptException(new InterruptedException());
      }
      if (System.nanoTime() - endNanos > 0) {
        log.info("The connector search ended after {} of {} securities, the next one continues", searched, ids.size());
        return;
      }
      searchOne(id);
      searched++;
    }
  }

  /** A failure concerns one security only and leaves its earlier result in place. */
  private void searchOne(Integer idSecuritycurrency) {
    try {
      // Read again, because the user may have corrected the security since the search has started
      Map<Security, List<InstrumentDefect>> current = defectService.publicConnectorDefects(idSecuritycurrency);
      for (Map.Entry<Security, List<InstrumentDefect>> entry : current.entrySet()) {
        store(entry.getKey(), search(entry.getKey(), entry.getValue()));
      }
    } catch (RuntimeException e) {
      if (e instanceof TaskInterruptException) {
        throw e;
      }
      log.warn("No connectors searched for security {}", idSecuritycurrency, e);
    }
  }

  private void store(Security security, ConnectorProposalResult result) {
    SecuritycurrencyConnectorProposal row = proposals.findByIdSecuritycurrency(security.getIdSecuritycurrency())
        .orElseGet(() -> new SecuritycurrencyConnectorProposal(security.getIdSecuritycurrency()));
    row.setResult(security, now(), objectMapper.writeValueAsString(result));
    proposals.save(row);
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
    Map<String, Map<String, Double>> reliability = reliability(security, today);
    PriceOptions prices = history || intraday ? rankPrices(security, delivered, peers, reliability, today)
        : new PriceOptions(null, null);
    return new ConnectorProposalResult(history ? prices.history() : null, intraday ? prices.intraday() : null,
        dividend ? rankDividends(security, delivered, peers, reliability, today) : null, answers.listings());
  }

  private record PriceOptions(List<ConnectorOption> history, List<ConnectorOption> intraday) {
  }

  private PriceOptions rankPrices(Security security, DeliveringConnectors delivered, List<DefectSuggestion> peers,
      Map<String, Map<String, Double>> reliability, LocalDate today) {
    NavigableMap<LocalDate, Double> stored = storedCloses(security);
    Set<LocalDate> sessions = tradingDays
        .getSessionsByStockexchange(List.of(security.getStockexchange().getIdStockexchange()), today.minusYears(1),
            today.minusDays(1))
        .stream().map(IStockexchangeTradingDate::getTradingDate).collect(Collectors.toSet());
    int staleDays = globalparametersService.getDefectStaleDays();
    Function<DefectField, Reference> reference = field -> new Reference(today,
        staleDays > 0 ? staleDays : DEFAULT_STALE_DAYS, stored, sessions,
        reliability.getOrDefault(field.getColumn(), Map.of()));
    List<ConnectorOption> history = ConnectorRanking.rankHistory(reference.apply(DefectField.ID_CONNECTOR_HISTORY),
        delivered.history().stream().map(h -> toCandidate(h, peers)).toList());
    return new PriceOptions(history, ConnectorRanking.rankIntraday(reference.apply(DefectField.ID_CONNECTOR_INTRA),
        latestClose(history, stored), delivered.intraday().stream().map(i -> toCandidate(i, peers)).toList()));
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

  private static boolean isDefective(DefectField field, List<InstrumentDefect> ofSecurity) {
    return ofSecurity.stream().anyMatch(defect -> defect.field.equals(field.getColumn()));
  }

  /** The stored closing prices without those that only repeat the price of an earlier day. */
  private NavigableMap<LocalDate, Double> storedCloses(Security security) {
    NavigableMap<LocalDate, Double> closes = new TreeMap<>();
    for (IDateAndClose quote : historyquotes.getByIdSecuritycurrencyAndCreateTypeNotOrderByDate(
        security.getIdSecuritycurrency(), HistoryquoteCreateType.FILLED_NON_TRADE_DAY.getValue())) {
      closes.put(quote.getDate(), quote.getClose());
    }
    return closes;
  }

  /** Share of the securities of the exchange each connector works for, by field and connector. */
  private Map<String, Map<String, Double>> reliability(Security security, LocalDate today) {
    Map<String, Map<String, Double>> byField = new HashMap<>();
    for (ConnectorReliability row : defects.findConnectorReliability(security.getStockexchange().getIdStockexchange(),
        today)) {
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
