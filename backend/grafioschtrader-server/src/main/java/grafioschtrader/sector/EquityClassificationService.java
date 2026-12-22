package grafioschtrader.sector;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.IntPredicate;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import grafioschtrader.config.FeatureConfig;
import grafioschtrader.connector.sector.ClassificationAnswer;
import grafioschtrader.connector.sector.EquityIssueKey;
import grafioschtrader.connector.sector.EquityIssueKey.Listing;
import grafioschtrader.connector.sector.FinanceDatabaseSectorConnector;
import grafioschtrader.connector.sector.IEquitySectorConnector;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.EquityIssueObservation;
import grafioschtrader.entities.Security;
import grafioschtrader.gtnet.GTNetSectorExchangeService;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueListingJpaRepository;
import grafioschtrader.repository.EquityIssueObservationJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.types.CountryKind;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;

/**
 * Classifies due equities in the order of missing sector and portfolio exposure. Requests take place outside a write
 * transaction. Only applying the answers and marking dependent profiles needs a lock on the issue.
 */
@Service
public class EquityClassificationService {
  private static final Logger log = LoggerFactory.getLogger(EquityClassificationService.class);

  /**
   * Order in which the sources are asked, which differs from their precedence. The peers follow the local sources that
   * classify by ISIN, so that they learn only of the rest, and one batch replaces many single requests to Yahoo.
   */
  private static final List<SectorSource> ASKING_ORDER = List.of(SectorSource.FINDB, SectorSource.EULERPOOL,
      SectorSource.GTNET, SectorSource.YAHOO);

  private final FeatureConfig features;
  private final EquityIssueJpaRepository issues;
  private final EquityIssueListingJpaRepository listings;
  private final EquityIssueObservationJpaRepository observations;
  private final SecurityJpaRepository securities;
  private final EquityIssueService resolver;
  private final EquityObservationService classification;
  private final FinanceDatabaseSectorConnector financeDatabase;
  private final List<IEquitySectorConnector> beforePeers;
  private final List<IEquitySectorConnector> afterPeers;
  private final GTNetSectorExchangeService exchange;
  private final TransactionTemplate transaction;
  private final int maxPerRun;

  public EquityClassificationService(FeatureConfig features, EquityIssueJpaRepository issues,
      EquityIssueListingJpaRepository listings, EquityIssueObservationJpaRepository observations,
      SecurityJpaRepository securities, EquityIssueService resolver, EquityObservationService classification,
      FinanceDatabaseSectorConnector financeDatabase, List<IEquitySectorConnector> connectors,
      GTNetSectorExchangeService exchange, PlatformTransactionManager manager,
      @Value("${gt.sector.classify.max.per.run:500}") int maxPerRun) {
    this.features = features;
    this.issues = issues;
    this.listings = listings;
    this.observations = observations;
    this.securities = securities;
    this.resolver = resolver;
    this.classification = classification;
    this.financeDatabase = financeDatabase;
    this.exchange = exchange;
    beforePeers = connectors(connectors, order -> order < ASKING_ORDER.indexOf(SectorSource.GTNET));
    afterPeers = connectors(connectors, order -> order > ASKING_ORDER.indexOf(SectorSource.GTNET));
    this.transaction = new TransactionTemplate(manager);
    this.maxPerRun = maxPerRun;
  }

  private static List<IEquitySectorConnector> connectors(List<IEquitySectorConnector> connectors,
      IntPredicate position) {
    return connectors.stream().filter(c -> position.test(ASKING_ORDER.indexOf(c.getSectorSource())))
        .sorted(Comparator.comparingInt(c -> ASKING_ORDER.indexOf(c.getSectorSource()))).toList();
  }

  private record Observation(SectorSource source, ClassificationAnswer answer) {

    /** Whether recording this answer replaces the content of the stored row. */
    boolean replaces(EquityIssueObservation row) {
      return answer.outcome().isAnswer() && row.getSource() == source && row.getDataset().equals(answer.dataset());
    }
  }

  /** One due issue on its way through the passes. */
  private static final class Candidate {
    private final Integer id;
    private final EquityIssueKey key;
    private final boolean publicUse;
    private final boolean hadSector;
    private final List<Observation> answers = new ArrayList<>();
    /** A source asked in this load has supplied a mapped sector. */
    private boolean mapped;
    /** A technical failure or a rejected key of a local source. */
    private boolean failed;
    /** A source was not asked because the budget of the load was exhausted. */
    private boolean unbudgeted;
    private boolean charged;

    private Candidate(Integer id, EquityIssueKey key, boolean publicUse, boolean hadSector) {
      this.id = id;
      this.key = key;
      this.publicUse = publicUse;
      this.hadSector = hadSector;
    }

    /** ISIN, else the first listing. Null without public use, because the task monitor must not name such an issue. */
    String publicName() {
      return !publicUse ? null
          : key.isin() != null ? key.isin() : key.listings().stream().findFirst().map(Listing::key).orElse("ID " + id);
    }
  }

  /** Counts an issue once, with its first request to a provider. Peers have a budget of their own. */
  private static final class Budget {
    private final int limit;
    private int used;

    private Budget(int limit) {
      this.limit = limit;
    }

    boolean charge(Candidate candidate) {
      if (!candidate.charged && used < limit) {
        candidate.charged = true;
        used++;
      }
      return candidate.charged;
    }
  }

  /**
   * Runs the equity part of a sector refresh. Offline matches remain eligible after the network budget is spent.
   *
   * @param today       reference date of the run
   * @param refreshDays interval configured by gt.sector.refresh.equity.days
   * @return number of issues for which a provider was queried over the network, peers not counted
   * @throws InterruptedException when the caller cancels the load
   */
  @Transactional(propagation = Propagation.NEVER)
  public int classifyDue(LocalDate today, int refreshDays) throws InterruptedException {
    return classifyDue(today, refreshDays, new SectorLoadRun(), null);
  }

  /**
   * Works in three passes: the local sources, one batched question to the GTNet peers about what is still open, and
   * Yahoo for the rest. It shares provider pauses and key refusals with the fund phase, but counts the network budget
   * per issue. An issue whose pass was not reached when the load is cancelled stays due. A classification sets its next
   * due date to the day it was obtained plus the interval, so a due date after the load date of the run plus the
   * interval marks one obtained after that date, which a reset load date repeats.
   *
   * @param idSelected instrument of a single load, whose issue is classified even when it is marked as no longer
   *                   receiving price data; null for a full load
   */
  @Transactional(propagation = Propagation.NEVER)
  int classifyDue(LocalDate today, int refreshDays, SectorLoadRun run, Integer idSelected) throws InterruptedException {
    if (!features.isSector()) {
      return 0;
    }
    LocalDate reloadAfter = run.loadDate() == null ? null : run.loadDate().plusDays(refreshDays);
    List<Object[]> due = issues.findDueForClassification(today, SectorSource.MANUAL.getValue(), reloadAfter,
        idSelected);
    if (financeDatabase.isAvailable() && !due.isEmpty()) {
      try {
        financeDatabase.loadCached();
        if (due.stream().anyMatch(EquityClassificationService::publicUse)) {
          financeDatabase.refresh(issues.findPublicMarkets());
        }
      } catch (InterruptedException e) {
        throw e;
      } catch (Exception e) {
        run.record(SectorSource.FINDB, SectorOutcome.TRANSIENT_FAILURE, false, "index refresh",
            e.getClass().getSimpleName());
        log.warn("FinanceDatabase refresh failed, keeping the previous index", e);
      }
    }
    var budget = new Budget(maxPerRun);
    List<Candidate> open = new ArrayList<>();
    List<Integer> settled = settle(due);
    Set<Integer> publicUse = issues.publicUse(settled);
    for (Integer id : settled) {
      EquityIssue issue = issues.findById(id).orElse(null);
      if (issue != null && issue.getSectorSource() != SectorSource.MANUAL) {
        var candidate = new Candidate(id, key(issue), publicUse.contains(id), issue.getSector() != null);
        ask(beforePeers, candidate, run, budget);
        if (candidate.mapped || !candidate.publicUse || hasFileSector(id)) {
          complete(candidate, null, today, refreshDays);
        } else {
          open.add(candidate);
        }
      }
    }
    Map<Integer, PeerClassification> peers = askPeers(open, run);
    for (Candidate candidate : open) {
      PeerClassification peer = peers.get(candidate.id);
      if (peer == null || !peer.hasSector()) {
        ask(afterPeers, candidate, run, budget);
      }
      complete(candidate, peer, today, refreshDays);
    }
    return budget.used;
  }

  private static boolean publicUse(Object[] row) {
    return ((Number) row[1]).intValue() != 0;
  }

  /**
   * Settles the identity of every due issue with the refreshed index. This can merge an issue into another one, which
   * may have a different public use, so the use is read only afterwards.
   *
   * @return each resulting issue once, in the order of the due issues
   */
  private List<Integer> settle(List<Object[]> due) {
    Set<Integer> settled = new LinkedHashSet<>();
    for (Object[] row : due) {
      Integer id = ((Number) row[0]).intValue();
      EquityIssue issue = issues.findById(id).orElse(null);
      if (issue != null && issue.getIsin() == null && financeDatabase.isAvailable()) {
        issue = resolver.resolveAfterRefresh(id);
      }
      if (issue != null) {
        settled.add(issue.getIdEquityIssue());
      }
    }
    return List.copyOf(settled);
  }

  /** Asks the sources in their order until one supplies a mapped sector. */
  private void ask(List<IEquitySectorConnector> sources, Candidate candidate, SectorLoadRun run, Budget budget)
      throws InterruptedException {
    for (IEquitySectorConnector connector : sources) {
      SectorSource source = connector.getSectorSource();
      boolean network = source != SectorSource.FINDB;
      if (!connector.isAvailable() || network && !candidate.publicUse || !connector.supports(candidate.key)) {
        continue;
      }
      if (network) {
        if (run.stopped(source)) {
          candidate.failed = true;
          continue;
        }
        if (!budget.charge(candidate)) {
          candidate.unbudgeted = true;
          return;
        }
        run.beforeRequest(source, connector.getPause());
      }
      ClassificationAnswer answer = request(connector, candidate.key);
      run.record(source, answer.outcome(), connector.stopsSource(answer), candidate.publicName(), answer.reason());
      if (answer.outcome() == SectorOutcome.SKIPPED) {
        continue;
      }
      candidate.answers.add(new Observation(source, answer));
      candidate.failed |= run.stopped(source) || answer.outcome() == SectorOutcome.TRANSIENT_FAILURE;
      if (classification.mappedSector(source, answer) != null) {
        candidate.mapped = true;
        return;
      }
    }
  }

  /** Peers learn only of issues without any local sector, neither a new nor a stored one. */
  private Map<Integer, PeerClassification> askPeers(List<Candidate> open, SectorLoadRun run)
      throws InterruptedException {
    Map<Integer, PeerClassification> peers = exchange
        .classify(open.stream().filter(candidate -> !hasLocalSector(candidate)).map(c -> c.id).toList());
    for (Candidate candidate : open) {
      PeerClassification peer = peers.get(candidate.id);
      if (peer != null) {
        run.record(SectorSource.GTNET,
            peer.hasSector() ? SectorOutcome.VALID
                : peer.isAnswered() ? SectorOutcome.NOT_FOUND : SectorOutcome.TRANSIENT_FAILURE,
            false, candidate.publicName(), null);
      }
    }
    return peers;
  }

  /** Whether a stored sector of a local source outlasts the answers of this load. */
  private boolean hasLocalSector(Candidate candidate) {
    return observations.findByIdEquityIssue(candidate.id).stream()
        .anyMatch(row -> row.getSector() != null && row.getSource() != SectorSource.GTNET
            && candidate.answers.stream().noneMatch(observation -> observation.replaces(row)));
  }

  /**
   * Records everything learned about an issue. A failed local source keeps the issue due, so that it can replace the
   * sector of a peer with the next load. An exhausted budget does so only while there is no sector.
   */
  private void complete(Candidate candidate, PeerClassification peer, LocalDate today, int refreshDays) {
    boolean classified = candidate.mapped || peer != null && peer.hasSector();
    boolean retry = candidate.failed || candidate.unbudgeted && !classified;
    if (!candidate.answers.isEmpty() || peer != null && peer.isAnswered() || !retry && candidate.hadSector) {
      apply(candidate, peer, retry ? today : today.plusDays(refreshDays));
    }
  }

  private boolean hasFileSector(Integer issueId) {
    return observations.findByIdEquityIssue(issueId).stream()
        .anyMatch(row -> row.getSector() != null && switch (row.getSource()) {
        case ISHARES, XTRACKERS, SPDR, INVESCO, VANECK, AMUNDI, LANDG, HOLDINGS_FILE -> true;
        default -> false;
        });
  }

  private ClassificationAnswer request(IEquitySectorConnector connector, EquityIssueKey key)
      throws InterruptedException {
    try {
      return connector.classify(key);
    } catch (InterruptedException e) {
      throw e;
    } catch (Exception e) {
      // A request exception may contain the URL and token. Keep only its class in the diagnostic.
      String dataset = connector.getSectorSource() == SectorSource.YAHOO ? "assetProfile" : "sector";
      return new ClassificationAnswer(SectorOutcome.TRANSIENT_FAILURE, dataset, null, null, null, null,
          e.getClass().getSimpleName(), 0);
    }
  }

  private EquityIssueKey key(EquityIssue issue) {
    List<Listing> keys = listings.findByIdEquityIssue(issue.getIdEquityIssue()).stream().filter(l -> !l.isBlocked())
        .map(l -> new Listing(l.getMic(), l.getSymbol())).sorted(Comparator.comparing(Listing::key)).toList();
    Security security = issue.getIdSecuritycurrency() == null ? null
        : securities.findById(issue.getIdSecuritycurrency()).filter(s -> s.getIdTenantPrivate() == null).orElse(null);
    return new EquityIssueKey(issue.getIsin(), keys, security);
  }

  private void apply(Candidate candidate, PeerClassification peer, LocalDate nextDue) {
    transaction.executeWithoutResult(_ -> issues.findForUpdate(candidate.id).ifPresent(issue -> {
      if (issue.getSectorSource() == SectorSource.MANUAL || !Objects.equals(issue.getIsin(), candidate.key.isin())
          || !key(issue).listings().equals(candidate.key.listings())) {
        return;
      }
      candidate.answers.forEach(
          observation -> classification.record(issue, observation.source(), observation.answer(), CountryKind.ISSUER));
      if (peer != null) {
        classification.recordPeers(issue, peer);
      }
      classification.select(issue);
      issue.setClassifyDue(nextDue);
    }));
  }
}
