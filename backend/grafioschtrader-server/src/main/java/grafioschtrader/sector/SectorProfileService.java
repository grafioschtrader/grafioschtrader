package grafioschtrader.sector;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import grafioschtrader.config.FeatureConfig;
import grafioschtrader.connector.sector.AggregatedContent;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.HoldingsContent;
import grafioschtrader.connector.sector.IFundCompositionConnector;
import grafioschtrader.connector.sector.RawPosition;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.sector.SectorAttemptService.Attempt;
import grafioschtrader.sector.SectorAttemptService.Fetch;
import grafioschtrader.sector.SectorCalculation.Distribution;
import grafioschtrader.sector.SectorConfigService.Request;
import grafioschtrader.sector.SectorPublicationPolicy.Decision;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorQuality;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SpecialInvestmentInstruments;

/**
 * Refreshes a single security. No transaction spans a provider request. The configuration and manual protection are
 * checked again before any observations, positions, weights and diagnostics can be committed together.
 */
@Service
@Transactional(propagation = Propagation.NEVER)
public class SectorProfileService {
  private final FeatureConfig features;
  private final SectorConfigService configuration;
  private final SecurityJpaRepository securities;
  private final SecuritySectorConfigJpaRepository configs;
  private final SecuritySectorProfileJpaRepository profiles;
  private final EquityIssueService resolver;
  private final SectorProfileStore store;
  private final SectorAttemptService attempts;
  private final List<Dataset> datasets;
  private final TransactionTemplate transaction;
  private final int maxAgeDays;

  public SectorProfileService(FeatureConfig features, SectorConfigService configuration,
      SecurityJpaRepository securities, SecuritySectorConfigJpaRepository configs,
      SecuritySectorProfileJpaRepository profiles, EquityIssueService resolver, SectorProfileStore store,
      SectorAttemptService attempts, List<IFundCompositionConnector> connectors, PlatformTransactionManager manager,
      @Value("${gt.sector.max.age.days:120}") int maxAgeDays) {
    this.features = features;
    this.configuration = configuration;
    this.securities = securities;
    this.configs = configs;
    this.profiles = profiles;
    this.resolver = resolver;
    this.store = store;
    this.attempts = attempts;
    this.datasets = connectors.stream()
        .flatMap(connector -> connector.getDatasets().stream().map(name -> new Dataset(connector, name)))
        .sorted(Comparator.comparingInt(Dataset::rank)).toList();
    this.transaction = new TransactionTemplate(manager);
    this.maxAgeDays = maxAgeDays;
  }

  private record Dataset(IFundCompositionConnector connector, String name) {
    int rank() {
      return SectorPublicationPolicy.rank(connector.getSectorSource(),
          "holdings".equals(name) ? CompositionKind.HOLDINGS : CompositionKind.AGGREGATED);
    }

    boolean supports(Request request, boolean allowNetwork) {
      return (allowNetwork || connector.getSectorSource() == SectorSource.DERIVED) && connector.isAvailable()
          && connector.supports(request.security(), request.config());
    }
  }

  private record Locked(SecuritySectorConfig config, SecuritySectorProfile profile) {
  }

  /**
   * Refreshes one security outside a batch, using the default refresh periods.
   *
   * @param security persisted public security
   * @return outcome of the selected dataset or the last unsuccessful attempt
   * @throws InterruptedException if cancelled during a provider request
   */
  public SectorOutcome refresh(Security security) throws InterruptedException {
    return refresh(security, new SectorLoadRun(7, 30));
  }

  /**
   * Refreshes one instrument using the provider limits of this run. A manual decision or changed identity supersedes
   * the download and leaves the newer request intact.
   *
   * @param security instrument selected by the caller
   * @param run      shared source state and refresh intervals
   * @return outcome for this security
   * @throws InterruptedException if the load is cancelled
   */
  public SectorOutcome refresh(Security security, SectorLoadRun run) throws InterruptedException {
    if (!features.isSector() || security.getIdTenantPrivate() != null) {
      return SectorOutcome.SKIPPED;
    }
    Request request = configuration.prepare(security.getIdSecuritycurrency());
    if (request == null || excluded(request)) {
      return SectorOutcome.SKIPPED;
    }
    Security fund = request.security();
    AssetclassType category = fund.getAssetClass().getCategoryType();
    if (category == AssetclassType.EQUITIES
        && fund.getAssetClass().getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.DIRECT_INVESTMENT) {
      return transaction.execute(_ -> direct(request));
    }
    boolean network = category == AssetclassType.EQUITIES || category == AssetclassType.MULTI_ASSET
        || category == AssetclassType.REAL_ESTATE;
    List<Dataset> available = datasets.stream().filter(dataset -> dataset.supports(request, network)).toList();
    int interval = run.interval(
        request.publishedHoldings() || available.stream().anyMatch(dataset -> "holdings".equals(dataset.name())));
    List<Attempt> results = new ArrayList<>();
    for (Dataset dataset : available) {
      if (run.stopped(dataset.connector().getSectorSource())) {
        continue;
      }
      Fetch fetch = fetch(request, dataset, run);
      SectorOutcome result = evaluate(request, fetch, results, interval);
      if (result != null) {
        return result;
      }
    }
    return finish(request, results, interval, false);
  }

  private static boolean excluded(Request request) {
    Security security = request.security();
    return security.isMarginInstrument() || security.isDerivedInstrument()
        || security.getAssetClass()
            .getSpecialInvestmentInstrument() == SpecialInvestmentInstruments.NON_INVESTABLE_INDICES
        || security.getLeverageFactor() != 1.0f || request.config().getReplication() == Replication.SYNTHETIC
        || request.config().getIdProxySecuritycurrency() != null;
  }

  private Fetch fetch(Request request, Dataset dataset, SectorLoadRun run) throws InterruptedException {
    IFundCompositionConnector connector = dataset.connector();
    run.beforeRequest(connector);
    LocalDateTime time = LocalDateTime.now(ZoneOffset.UTC);
    CompositionAnswer answer;
    try {
      answer = connector.load(request.security(), request.config(), dataset.name());
    } catch (InterruptedException e) {
      throw e;
    } catch (Exception e) {
      // The exception message can contain the request URL including a token.
      answer = new CompositionAnswer(SectorOutcome.TRANSIENT_FAILURE, null, null, null, false, null, null,
          Replication.UNKNOWN, null, null, e.getClass().getSimpleName(), 0);
    }
    if (connector.stopsSource(answer)) {
      run.stop(connector.getSectorSource());
    }
    return new Fetch(connector.getSectorSource(), dataset.name(), time, answer);
  }

  /** A rejected file must not leave new identities or observations that could affect a different fund. */
  private SectorOutcome evaluate(Request request, Fetch fetch, List<Attempt> results, int interval) {
    Decision decision = transaction.execute(status -> {
      Locked locked = lock(request);
      if (locked == null) {
        return null;
      }
      LocalDate cutoff = fetch.time().toLocalDate().minusDays(maxAgeDays);
      SecuritySectorProfile profile = locked.profile();
      LocalDate date = profile.getAsOfDate();
      SectorCalculation calculation = calculate(fetch, date != null && date.isAfter(cutoff) ? date : cutoff);
      results.add(new Attempt(fetch, calculation));
      SecuritySectorProfile previous = profile.getContentHash() == null ? null : profile;
      Decision action = SectorPublicationPolicy.decide(previous, store.hasHoldings(previous), fetch.source(),
          fetch.answer().asOfDate(), calculation.distribution(), cutoff);
      if (action == Decision.NEXT || action == Decision.KEEP) {
        status.setRollbackOnly();
      } else {
        store.publish(profile, action, fetch.source(), fetch.answer(), fetch.time(), calculation.distribution(), null);
        attempts.finish(locked.config(), request.config(), results, interval, true);
      }
      return action;
    });
    if (decision == null) {
      return SectorOutcome.SUPERSEDED;
    }
    return switch (decision) {
    case NEXT -> null;
    case KEEP -> finish(request, results, interval, true);
    default -> results.getLast().calculation().outcome();
    };
  }

  private SectorCalculation calculate(Fetch fetch, LocalDate cutoff) {
    CompositionAnswer answer = fetch.answer();
    if (fetch.source() == SectorSource.DERIVED && answer.content() instanceof AggregatedContent content) {
      EconomicSector sector = EconomicSector.valueOf(content.sectors().getFirst().providerKey());
      Distribution distribution = new Distribution(CompositionKind.CATEGORY, SectorAssignment.CATEGORY_ESTIMATE,
          SectorQuality.VALID, 1.0, 1.0, sector == EconomicSector.NON_EQUITY ? 0.0 : 1.0, 0.0, 0.0, List.of(),
          Map.of(sector, 1.0));
      return new SectorCalculation(SectorOutcome.VALID, distribution, List.of(), List.of());
    }
    if (answer.content() == null || answer.asOfDate() != null && answer.asOfDate().isBefore(cutoff)) {
      return SectorCalculator.calculate(answer, null, cutoff);
    }
    List<RawPosition> rows = answer.content() instanceof HoldingsContent content ? content.positions() : List.of();
    SectorMappings mappings = resolver.resolveHoldings(fetch.source(), rows, answer.asOfDate(), false);
    return SectorPublicationPolicy.assess(SectorCalculator.calculate(answer, mappings, cutoff));
  }

  private SectorOutcome finish(Request request, List<Attempt> results, int interval, boolean accepted) {
    if (results.isEmpty()) {
      return SectorOutcome.SKIPPED;
    }
    return transaction.execute(_ -> {
      Locked locked = lock(request);
      if (locked == null) {
        return SectorOutcome.SUPERSEDED;
      }
      attempts.finish(locked.config(), request.config(), results, interval, accepted);
      return results.getLast().calculation().outcome();
    });
  }

  private SectorOutcome direct(Request request) {
    Locked locked = lock(request);
    if (locked == null) {
      return SectorOutcome.SUPERSEDED;
    }
    EquityIssue issue = resolver.resolveDirect(request.security());
    LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
    Distribution distribution = issue == null ? null : SectorCalculator.direct(issue.getSector());
    SectorOutcome result = issue == null ? SectorOutcome.INSUFFICIENT
        : distribution.quality() == SectorQuality.VALID ? SectorOutcome.VALID : SectorOutcome.PARTIAL;
    var answer = new CompositionAnswer(result, null, null, null, true, null, null, Replication.UNKNOWN, null, null,
        null, 0);
    if (issue != null) {
      boolean unchanged = issue.getIdEquityIssue().equals(locked.profile().getIdEquityIssue())
          && distribution.contentHash().equals(locked.profile().getContentHash());
      store.publish(locked.profile(), unchanged ? Decision.FETCHED : Decision.REPLACE, SectorSource.DERIVED, answer,
          now, distribution, issue.getIdEquityIssue());
    }
    var attempt = new Attempt(new Fetch(SectorSource.DERIVED, "issue", now, answer),
        new SectorCalculation(result, distribution, List.of(), List.of()));
    attempts.finish(locked.config(), request.config(), List.of(attempt), 0, issue != null);
    return result;
  }

  private Locked lock(Request request) {
    Security current = securities.findByIdForSecurityAction(request.id()).orElse(null);
    if (current == null || !SectorConfigService.sameClassification(current, request.security())) {
      return null;
    }
    SecuritySectorConfig config = configs.findForUpdate(request.id()).orElse(null);
    if (!request.matches(config)) {
      return null;
    }
    SecuritySectorProfile profile = profiles.findForUpdate(request.id()).orElse(null);
    if (SectorPublicationPolicy.protectedProfile(profile)) {
      return null;
    }
    if (profile == null) {
      profile = new SecuritySectorProfile();
      profile.setIdSecuritycurrency(request.id());
    }
    return new Locked(config, profile);
  }

  /** Completes pending classifications without a download, committing each profile separately. */
  public void recomputePending() {
    if (features.isSector()) {
      for (Integer id : profiles.findPendingIds()) {
        transaction.executeWithoutResult(_ -> store.recompute(id));
      }
    }
  }
}
