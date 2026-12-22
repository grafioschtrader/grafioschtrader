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
import grafioschtrader.entities.EquityIssueObservation.EquityIssueObservationKey;
import grafioschtrader.entities.ProviderValueMap;
import grafioschtrader.entities.ProviderValueMap.ProviderValueMapKey;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueObservationJpaRepository;
import grafioschtrader.repository.ProviderValueMapJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;
import grafioschtrader.types.CountryKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.HoldingType;
import grafioschtrader.types.SectorCheck;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;

/**
 * Maintains the last answer of each dataset and the canonical classification of an issue. Both a new answer and a
 * corrected provider key use the same precedence and conflict checks, without asking a second source for confirmation.
 */
@Service
@Transactional
public class EquityObservationService {

  /** Dataset of provider_value_map that maps a country name the built-in list does not know to an ISO code. */
  public static final String COUNTRY = SectorMappings.COUNTRY;
  /** Dataset of the observation and of the sector keys a GTNet peer supplies. */
  public static final String PEER_DATASET = "sector";
  private static final int COUNTRY_KEY_LENGTH = 60;

  /** Precedence of the sources for the sector. A peer comes last: every local sector wins, whenever it arrives. */
  private static final List<SectorSource> PRIORITY = List.of(SectorSource.MANUAL, SectorSource.FINDB,
      SectorSource.EULERPOOL, SectorSource.ISHARES, SectorSource.XTRACKERS, SectorSource.SPDR, SectorSource.INVESCO,
      SectorSource.VANECK, SectorSource.AMUNDI, SectorSource.LANDG, SectorSource.HOLDINGS_FILE, SectorSource.YAHOO,
      SectorSource.GTNET);

  /** Orders observations by the precedence of their source, the latest answer first within a source. */
  public static final Comparator<EquityIssueObservation> BY_PRECEDENCE = Comparator
      .comparingInt((EquityIssueObservation row) -> PRIORITY.indexOf(row.getSource()))
      .thenComparing(EquityIssueObservation::getAnswerTime, Comparator.nullsLast(Comparator.reverseOrder()))
      .thenComparing(EquityIssueObservation::getDataset);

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
   * Called with a managed issue while writing a composition or applying fetched observations. An answer in substance
   * replaces the whole row. Any other outcome records only the attempt and leaves the last answer as it is, so that an
   * outage of a source does not erase the sector it supplied before.
   *
   * @param issue       managed issue the answer is about
   * @param source      source of the answer
   * @param answer      sector key, name and country as the source supplied them
   * @param countryKind meaning of the country in this source: issuer country or location of risk
   * @return the managed observation
   */
  EquityIssueObservation record(EquityIssue issue, SectorSource source, ClassificationAnswer answer,
      CountryKind countryKind) {
    EquityIssueObservation row = find(issue, source, answer.dataset()).orElseGet(EquityIssueObservation::new);
    row.setIdEquityIssue(issue.getIdEquityIssue());
    row.setSource(source);
    row.setDataset(answer.dataset());
    row.setAttemptTime(LocalDateTime.now(ZoneOffset.UTC));
    row.setOutcome(answer.outcome());
    row.setHttpStatus(answer.httpStatus() == 0 ? null : (short) answer.httpStatus());
    if (answer.outcome().isAnswer()) {
      row.setAnswerTime(row.getAttemptTime());
      replaceContent(row, source, answer, countryKind);
    }
    // A name of a peer only fills a gap
    if (answer.name() != null && !answer.name().isBlank()
        && (source != SectorSource.GTNET || issue.getName() == null)) {
      issue.setName(answer.name(), source);
    }
    return observations.save(row);
  }

  private Optional<EquityIssueObservation> find(EquityIssue issue, SectorSource source, String dataset) {
    return observations.findById(new EquityIssueObservationKey(issue.getIdEquityIssue(), source.getValue(), dataset));
  }

  private void replaceContent(EquityIssueObservation row, SectorSource source, ClassificationAnswer answer,
      CountryKind countryKind) {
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
    row.setOriginSource(null);
    row.setIdGNet(null);
  }

  /**
   * Records what the peers said about an issue in the one observation all peers share. The content of a peer that has
   * not answered this time stays, because a failure or an ended agreement does not make it wrong. Only a sector known
   * here replaces a sector, and only the answer of the same peer withdraws it.
   *
   * @param issue managed issue the answers are about
   * @param peers answers of this load
   */
  void recordPeers(EquityIssue issue, PeerClassification peers) {
    var stored = find(issue, SectorSource.GTNET, PEER_DATASET)
        .filter(row -> row.getRawKey() != null || row.getCountryKey() != null).orElse(null);
    var best = peers.best();
    boolean withdrawn = stored != null && peers.isAnsweredBy(stored.getIdGNet());
    if (!peers.hasSector() && !withdrawn && (best == null || stored != null && stored.getSector() != null)) {
      return;
    }
    var answer = best == null
        ? new ClassificationAnswer(SectorOutcome.NOT_FOUND, PEER_DATASET, null, null, null, null, null, 0)
        : new ClassificationAnswer(SectorOutcome.VALID, PEER_DATASET, best.sectorKey(), best.name(), best.country(),
            best.sectorKey() == null ? null : best.asOfDate(), null, 0);
    EquityIssueObservation row = record(issue, SectorSource.GTNET, answer, CountryKind.ISSUER);
    if (best != null) {
      row.setOriginSource(best.sectorKey() == null ? null : best.origin());
      row.setIdGNet(best.idGNet());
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
    if (CommodityMappings.isCommodityDataset(dataset)) {
      String normalized = CommodityMappings.normalizeKey(mapping.getProviderKey());
      if (normalized == null || normalized.length() > 80) {
        throw new IllegalArgumentException("Invalid commodity mapping key");
      }
      if (CommodityMappings.GROUP_DATASET.equals(dataset)) {
        CommodityGroup.valueOf(mapping.getTarget());
      } else {
        CommodityType type = CommodityType.valueOf(mapping.getTarget());
        if (!type.isConcrete()) {
          throw new IllegalArgumentException("Commodity type target must be concrete");
        }
      }
      mapping.setProviderKey(normalized);
      mapping.setTaxonomy(null);
      ProviderValueMap saved = mappings.save(mapping);
      byte source = mapping.getSource().getValue();
      LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
      configurations.requestMappingRefresh(source, dataset, saved.getProviderKey(), now);
      configurations.requestCommoditySourceRefresh(source, AssetclassType.COMMODITIES.getValue(),
          SectorSource.MANUAL.getValue(), SectorSource.HOLDINGS_FILE.getValue(), now);
      return saved;
    }
    boolean exchange = "exchange".equals(dataset);
    boolean assetClass = "assetClass".equals(dataset);
    if (assetClass) {
      HoldingType.valueOf(mapping.getTarget());
    } else if (!exchange && !COUNTRY.equals(dataset)) {
      EconomicSector.valueOf(mapping.getTarget());
    }
    ProviderValueMap saved = mappings.save(mapping);
    byte source = mapping.getSource().getValue();
    configurations.requestMappingRefresh(source, dataset, mapping.getProviderKey(), LocalDateTime.now(ZoneOffset.UTC));
    if (COUNTRY.equals(dataset)) {
      applyCountryMapping(mapping);
    } else if (!assetClass && !exchange) {
      for (var row : observations.findBySourceAndDatasetAndRawKey(source, dataset, mapping.getProviderKey())) {
        issues.findForUpdate(row.getIdEquityIssue()).ifPresent(issue -> {
          row.setSector(EconomicSector.valueOf(mapping.getTarget()));
          select(issue);
        });
      }
    }
    return saved;
  }

  /** Re-evaluates classification, country and agreement after an import, a merge or a changed mapping. */
  void select(EquityIssue issue) {
    List<EquityIssueObservation> rows = observations.findByIdEquityIssue(issue.getIdEquityIssue()).stream()
        .sorted(BY_PRECEDENCE).toList();
    EconomicSector previous = issue.getSector();
    boolean manual = issue.getSectorSource() == SectorSource.MANUAL && previous != null;
    if (!manual) {
      var winner = rows.stream().filter(row -> row.getSector() != null).findFirst().orElse(null);
      issue.setSector(winner == null ? null : winner.getSector());
      issue.setSectorSource(winner == null ? null : winner.getSource());
      issue.setSectorAsOf(winner == null ? null : winner.getAsOfDate());
    }
    if (issue.getCountrySource() != SectorSource.MANUAL) {
      chooseCountry(rows).ifPresentOrElse(row -> {
        issue.setCountryCode(row.getCountryCode());
        issue.setCountrySource(row.getSource());
        issue.setCountryKind(row.getCountryKind() == null ? CountryKind.ISSUER : row.getCountryKind());
      }, () -> withdrawPeerCountry(issue));
    }
    issue.setSectorCheck(check(issue.getSector(), manual, rows));
    issue.setUpdatedTime(LocalDateTime.now(ZoneOffset.UTC));
    if (previous != issue.getSector()) {
      markDependentProfiles(issue.getIdEquityIssue());
    }
  }

  /** A country without any observation left is kept, unless it was the statement of a peer. */
  private static void withdrawPeerCountry(EquityIssue issue) {
    if (issue.getCountrySource() == SectorSource.GTNET) {
      issue.setCountryCode(null);
      issue.setCountrySource(null);
      issue.setCountryKind(null);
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
        .sorted(
            Comparator.comparing((EquityIssueObservation row) -> row.getCountryKind() == CountryKind.LOCATION_OF_RISK))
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

  /** A peer may have used the same source as this installation, so its agreement or contradiction proves nothing. */
  private static SectorCheck check(EconomicSector sector, boolean manual, List<EquityIssueObservation> rows) {
    int matches = manual ? 1 : 0;
    for (var row : rows) {
      if (row.getSector() != null && row.getSource() != SectorSource.GTNET) {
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
