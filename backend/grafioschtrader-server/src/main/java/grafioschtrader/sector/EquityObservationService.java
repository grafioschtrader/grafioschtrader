package grafioschtrader.sector;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.connector.sector.ClassificationAnswer;
import grafioschtrader.connector.sector.EquityIdentifiers;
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
import grafioschtrader.types.CountryKind;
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

  /** Dataset of provider_value_map that maps a country name the built-in list does not know to an ISO code. */
  public static final String COUNTRY = "country";
  private static final int COUNTRY_KEY_LENGTH = 60;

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

  /**
   * Called with a managed issue while writing a composition or applying fetched observations.
   *
   * @param issue       managed issue the answer is about
   * @param source      source of the answer
   * @param answer      sector key, name and country as the source supplied them
   * @param countryKind meaning of the country in this source: issuer country or location of risk
   */
  void record(EquityIssue issue, SectorSource source, ClassificationAnswer answer, CountryKind countryKind) {
    EquityIssueObservation row = new EquityIssueObservation();
    row.setIdEquityIssue(issue.getIdEquityIssue());
    row.setSource(source);
    row.setDataset(answer.dataset());
    row.setRawKey(answer.providerKey());
    // Holdings files fill an empty cell with a dash; a text without a letter names no country.
    String country = answer.country() == null || answer.country().chars().noneMatch(Character::isLetter) ? null
        : answer.country().strip();
    if (country != null && country.length() > COUNTRY_KEY_LENGTH) {
      country = country.substring(0, COUNTRY_KEY_LENGTH);
    }
    row.setCountryKey(country);
    row.setCountryCode(country == null ? null : countryCode(source, country));
    row.setCountryKind(country == null ? null : countryKind);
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

  /** A provider mapping completes the built-in list of country names. */
  private String countryCode(SectorSource source, String country) {
    String code = EquityIdentifiers.countryCode(country);
    return code != null ? code
        : mappings.findById(new ProviderValueMapKey(source.getValue(), COUNTRY, country))
            .map(ProviderValueMap::getTarget).orElse(null);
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
    if (COUNTRY.equals(dataset)) {
      ProviderValueMap saved = mappings.save(mapping);
      applyCountryMapping(mapping);
      return saved;
    }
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
      chooseCountry(rows).ifPresent(row -> {
        issue.setCountryCode(row.getCountryCode());
        issue.setCountrySource(row.getSource());
        issue.setCountryKind(row.getCountryKind() == null ? CountryKind.ISSUER : row.getCountryKind());
      });
    }
    issue.setSectorCheck(check(issue.getSector(), manual, rows));
    issue.setUpdatedTime(LocalDateTime.now(ZoneOffset.UTC));
    if (previous != issue.getSector()) {
      markDependentProfiles(issue.getIdEquityIssue());
    }
  }

  /**
   * Chooses the country of an issue. An issuer country from a company profile always wins over a location of risk from
   * a holdings file, because the source priority, which ranks the issuer files above Yahoo for sectors, says nothing
   * about which meaning of country is wanted.
   *
   * @param rows observations in source priority, newest first within a source
   * @return the observation supplying the country, empty when no observation names a known country
   */
  static Optional<EquityIssueObservation> chooseCountry(List<EquityIssueObservation> rows) {
    return rows.stream().filter(row -> row.getCountryCode() != null)
        .sorted(Comparator.comparing(
            (EquityIssueObservation row) -> row.getCountryKind() == CountryKind.LOCATION_OF_RISK))
        .findFirst();
  }

  /** Resolves every recorded country name of the mapped key and chooses the country of the affected issues again. */
  private void applyCountryMapping(ProviderValueMap mapping) {
    for (var row : observations.findBySourceAndCountryKey(mapping.getSource().getValue(), mapping.getProviderKey())) {
      issues.findForUpdate(row.getIdEquityIssue()).ifPresent(issue -> {
        row.setCountryCode(mapping.getTarget());
        select(issue);
      });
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
