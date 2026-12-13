package grafioschtrader.sector;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.connector.sector.ClassificationAnswer;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.EquityIssueObservation;
import grafioschtrader.entities.ProviderValueMap;
import grafioschtrader.entities.ProviderValueMap.ProviderValueMapKey;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueObservationJpaRepository;
import grafioschtrader.repository.ProviderValueMapJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.HoldingType;
import grafioschtrader.types.SectorCheck;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;

/**
 * Maintains the last observation of each dataset and the canonical classification of an issue. Both a new answer and a
 * corrected provider key use the same precedence and conflict checks, without asking a second source for confirmation.
 */
@Service
@Transactional
public class EquityObservationService {

  static final List<SectorSource> PRIORITY = List.of(SectorSource.MANUAL, SectorSource.FINDB, SectorSource.EULERPOOL,
      SectorSource.ISHARES, SectorSource.XTRACKERS, SectorSource.SPDR, SectorSource.INVESCO, SectorSource.VANECK,
      SectorSource.AMUNDI, SectorSource.HOLDINGS_FILE, SectorSource.YAHOO);

  private final EquityIssueJpaRepository issues;
  private final EquityIssueObservationJpaRepository observations;
  private final ProviderValueMapJpaRepository mappings;
  private final SecuritySectorProfileJpaRepository profiles;
  private final SecuritySectorConfigJpaRepository configurations;

  public EquityObservationService(EquityIssueJpaRepository issues, EquityIssueObservationJpaRepository observations,
      ProviderValueMapJpaRepository mappings, SecuritySectorProfileJpaRepository profiles,
      SecuritySectorConfigJpaRepository configurations) {
    this.issues = issues;
    this.observations = observations;
    this.mappings = mappings;
    this.profiles = profiles;
    this.configurations = configurations;
  }

  /** Resolves a provider key within its dataset. Missing mappings leave the original observation available. */
  @Transactional(readOnly = true)
  public EconomicSector mappedSector(SectorSource source, ClassificationAnswer answer) {
    if (answer.outcome() != SectorOutcome.VALID || answer.providerKey() == null) {
      return null;
    }
    return mappings.findById(new ProviderValueMapKey(source.getValue(), answer.dataset(), answer.providerKey()))
        .map(row -> EconomicSector.valueOf(row.getTarget())).orElse(null);
  }

  /** Called with a managed issue while writing a composition or applying fetched observations. */
  void record(EquityIssue issue, SectorSource source, ClassificationAnswer answer) {
    EquityIssueObservation row = new EquityIssueObservation();
    row.setIdEquityIssue(issue.getIdEquityIssue());
    row.setSource(source);
    row.setDataset(answer.dataset());
    row.setRawKey(answer.providerKey());
    row.setCountryCode(answer.countryCode());
    row.setSector(mappedSector(source, answer));
    row.setAsOfDate(answer.asOfDate());
    row.setAttemptTime(LocalDateTime.now(ZoneOffset.UTC));
    row.setOutcome(answer.outcome());
    row.setHttpStatus(answer.httpStatus() == 0 ? null : (short) answer.httpStatus());
    observations.save(row);
    if (answer.name() != null && !answer.name().isBlank()) {
      issue.setName(answer.name());
    }
  }

  /**
   * Saves an administrator's mapping and applies it to the affected observations. Changes that require a file to be
   * read again instead leave a pending refresh request for each affected security.
   *
   * @param mapping new or corrected provider key
   * @return persisted mapping
   */
  public ProviderValueMap saveMapping(ProviderValueMap mapping) {
    String dataset = mapping.getDataset();
    boolean exchange = "exchange".equals(dataset);
    boolean assetClass = "assetClass".equals(dataset);
    if (assetClass) {
      HoldingType.valueOf(mapping.getTarget());
    } else if (!exchange) {
      EconomicSector.valueOf(mapping.getTarget());
    }
    ProviderValueMap saved = mappings.save(mapping);
    byte source = mapping.getSource().getValue();
    if (assetClass || exchange) {
      configurations.requestMappingRefresh(source, dataset, mapping.getProviderKey(),
          LocalDateTime.now(ZoneOffset.UTC));
    } else {
      for (var row : observations.findBySourceAndDatasetAndRawKey(source, dataset, mapping.getProviderKey())) {
        if (row.getOutcome() == SectorOutcome.VALID) {
          issues.findForUpdate(row.getIdEquityIssue()).ifPresent(issue -> {
            row.setSector(EconomicSector.valueOf(mapping.getTarget()));
            select(issue);
          });
        }
      }
    }
    return saved;
  }

  /** Re-evaluates classification, country and agreement after an import, a merge or a changed mapping. */
  void select(EquityIssue issue) {
    List<EquityIssueObservation> rows = observations.findByIdEquityIssue(issue.getIdEquityIssue()).stream()
        .sorted(Comparator.comparingInt((EquityIssueObservation row) -> PRIORITY.indexOf(row.getSource()))
            .thenComparing(EquityIssueObservation::getAttemptTime, Comparator.reverseOrder())
            .thenComparing(EquityIssueObservation::getDataset))
        .toList();
    EconomicSector previous = issue.getSector();
    boolean manual = issue.getSectorSource() == SectorSource.MANUAL && previous != null;
    if (!manual) {
      var winner = rows.stream().filter(row -> row.getSector() != null).findFirst().orElse(null);
      issue.setSector(winner == null ? null : winner.getSector());
      issue.setSectorSource(winner == null ? null : winner.getSource());
      issue.setSectorAsOf(winner == null ? null : winner.getAsOfDate());
    }
    if (issue.getCountrySource() != SectorSource.MANUAL) {
      rows.stream().filter(row -> row.getCountryCode() != null).findFirst().ifPresent(row -> {
        issue.setCountryCode(row.getCountryCode());
        issue.setCountrySource(row.getSource());
      });
    }
    issue.setSectorCheck(check(issue.getSector(), manual, rows));
    issue.setUpdatedTime(LocalDateTime.now(ZoneOffset.UTC));
    if (previous != issue.getSector()) {
      markDependentProfiles(issue.getIdEquityIssue());
    }
  }

  private static SectorCheck check(EconomicSector sector, boolean manual, List<EquityIssueObservation> rows) {
    int matches = manual ? 1 : 0;
    for (var row : rows) {
      if (row.getSector() != null) {
        if (row.getSector() != sector) {
          return SectorCheck.CONFLICT;
        }
        matches++;
      }
    }
    return matches > 1 ? SectorCheck.AGREED : SectorCheck.UNCHECKED;
  }

  /** Mark direct holdings, funds and every level of their proxy chains in the same transaction as the change. */
  void markDependentProfiles(Integer issueId) {
    List<SecuritySectorProfile> affected = profiles.findByIssueOrHolding(issueId);
    Set<Integer> visited = new HashSet<>();
    while (!affected.isEmpty()) {
      Set<Integer> targets = new HashSet<>();
      for (SecuritySectorProfile profile : affected) {
        if (visited.add(profile.getIdSecuritycurrency())) {
          profile.setRecomputePending(true);
          targets.add(profile.getIdSecuritycurrency());
        }
      }
      affected = targets.isEmpty() ? List.of() : profiles.findByIdCompositionSecuritycurrencyIn(targets);
    }
  }
}
