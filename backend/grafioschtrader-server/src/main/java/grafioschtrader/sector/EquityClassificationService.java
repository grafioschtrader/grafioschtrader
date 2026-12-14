package grafioschtrader.sector;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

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
import grafioschtrader.entities.Security;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueListingJpaRepository;
import grafioschtrader.repository.EquityIssueObservationJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.types.CountryKind;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;

/**
 * Classifies due equities in the order of missing sector and portfolio exposure. Downloads take place outside a write
 * transaction. Only applying the answers and marking dependent profiles needs a lock on the issue.
 */
@Service
public class EquityClassificationService {
  private static final Logger log = LoggerFactory.getLogger(EquityClassificationService.class);

  private final FeatureConfig features;
  private final EquityIssueJpaRepository issues;
  private final EquityIssueListingJpaRepository listings;
  private final EquityIssueObservationJpaRepository observations;
  private final SecurityJpaRepository securities;
  private final EquityIssueService resolver;
  private final EquityObservationService classification;
  private final FinanceDatabaseSectorConnector financeDatabase;
  private final List<IEquitySectorConnector> connectors;
  private final TransactionTemplate transaction;
  private final int maxPerRun;

  public EquityClassificationService(FeatureConfig features, EquityIssueJpaRepository issues,
      EquityIssueListingJpaRepository listings, EquityIssueObservationJpaRepository observations,
      SecurityJpaRepository securities, EquityIssueService resolver, EquityObservationService classification,
      FinanceDatabaseSectorConnector financeDatabase, List<IEquitySectorConnector> connectors,
      PlatformTransactionManager manager, @Value("${gt.sector.classify.max.per.run:500}") int maxPerRun) {
    this.features = features;
    this.issues = issues;
    this.listings = listings;
    this.observations = observations;
    this.securities = securities;
    this.resolver = resolver;
    this.classification = classification;
    this.financeDatabase = financeDatabase;
    this.connectors = connectors.stream()
        .sorted(Comparator.comparingInt(c -> EquityObservationService.PRIORITY.indexOf(c.getSectorSource()))).toList();
    this.transaction = new TransactionTemplate(manager);
    this.maxPerRun = maxPerRun;
  }

  private record Observation(SectorSource source, ClassificationAnswer answer) {
  }

  /**
   * Runs the equity part of a sector refresh. Offline matches remain eligible after the network budget is spent.
   *
   * @param today       reference date of the run
   * @param refreshDays interval configured by gt.sector.refresh.equity.days
   * @return number of issues for which at least one network source was queried
   * @throws InterruptedException when the caller cancels the load
   */
  @Transactional(propagation = Propagation.NEVER)
  public int classifyDue(LocalDate today, int refreshDays) throws InterruptedException {
    return classifyDue(today, refreshDays, new SectorLoadRun());
  }

  /**
   * Shares provider pauses and key refusals with the fund phase, but counts the network budget per issue. A
   * classification sets its next due date to the day it was obtained plus the interval, so a due date after the load
   * date of the run plus the interval marks one obtained after that date, which a reset load date repeats.
   */
  @Transactional(propagation = Propagation.NEVER)
  int classifyDue(LocalDate today, int refreshDays, SectorLoadRun run) throws InterruptedException {
    if (!features.isSector()) {
      return 0;
    }
    LocalDate reloadAfter = run.loadDate() == null ? null : run.loadDate().plusDays(refreshDays);
    List<Object[]> due = issues.findDueForClassification(today, SectorSource.MANUAL.getValue(), reloadAfter);
    if (financeDatabase.isAvailable() && !due.isEmpty()) {
      try {
        financeDatabase.loadCached();
        if (due.stream().anyMatch(EquityClassificationService::publicUse)) {
          financeDatabase.refresh(issues.findPublicMarkets());
        }
      } catch (InterruptedException e) {
        throw e;
      } catch (Exception e) {
        run.record(SectorSource.FINDB, SectorOutcome.TRANSIENT_FAILURE, false);
        log.warn("FinanceDatabase refresh failed, keeping the previous index", e);
      }
    }
    int networkIssues = 0;
    Set<Integer> processed = new HashSet<>();
    for (Object[] row : due) {
      Integer id = ((Number) row[0]).intValue();
      EquityIssue issue = issues.findById(id).orElse(null);
      if (issue != null && issue.getIsin() == null && financeDatabase.isAvailable()) {
        issue = resolver.resolveAfterRefresh(id);
      }
      if (issue != null && issue.getSectorSource() != SectorSource.MANUAL && processed.add(issue.getIdEquityIssue())) {
        if (classify(issue, publicUse(row), today, refreshDays, run, networkIssues < maxPerRun)) {
          networkIssues++;
        }
      }
    }
    return networkIssues;
  }

  private static boolean publicUse(Object[] row) {
    return ((Number) row[1]).intValue() != 0;
  }

  private boolean classify(EquityIssue issue, boolean publicUse, LocalDate today, int refreshDays, SectorLoadRun run,
      boolean budgetAvailable) throws InterruptedException {
    EquityIssueKey key = key(issue);
    List<Observation> answers = new ArrayList<>();
    boolean network = false;
    boolean retry = false;
    for (IEquitySectorConnector connector : connectors) {
      SectorSource source = connector.getSectorSource();
      if (!connector.isAvailable() || (source != SectorSource.FINDB && !publicUse)) {
        continue;
      }
      if (source == SectorSource.YAHOO && hasFileSector(issue.getIdEquityIssue())) {
        break;
      }
      if (!connector.supports(key)) {
        continue;
      }
      if (source != SectorSource.FINDB) {
        if (run.stopped(source)) {
          retry = true;
          continue;
        }
        if (!budgetAvailable) {
          retry = true;
          break;
        }
        network = true;
        run.beforeRequest(source, connector.getPause());
      }
      ClassificationAnswer answer = request(connector, key);
      run.record(source, answer.outcome(), connector.stopsSource(answer));
      if (answer.outcome() == SectorOutcome.SKIPPED) {
        continue;
      }
      answers.add(new Observation(source, answer));
      retry |= run.stopped(source) || answer.outcome() == SectorOutcome.TRANSIENT_FAILURE;
      if (classification.mappedSector(source, answer) != null) {
        break;
      }
    }
    if (!answers.isEmpty() || (!retry && issue.getSector() != null)) {
      apply(issue.getIdEquityIssue(), key, answers, retry ? today : today.plusDays(refreshDays));
    }
    return network;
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

  private void apply(Integer id, EquityIssueKey requested, List<Observation> answers, LocalDate nextDue) {
    transaction.executeWithoutResult(_ -> issues.findForUpdate(id).ifPresent(issue -> {
      if (issue.getSectorSource() == SectorSource.MANUAL || !Objects.equals(issue.getIsin(), requested.isin())
          || !key(issue).listings().equals(requested.listings())) {
        return;
      }
      answers.forEach(
          observation -> classification.record(issue, observation.source(), observation.answer(), CountryKind.ISSUER));
      classification.select(issue);
      issue.setClassifyDue(nextDue);
    }));
  }
}
