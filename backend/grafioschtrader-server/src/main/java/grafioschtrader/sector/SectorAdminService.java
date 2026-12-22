package grafioschtrader.sector;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.connector.sector.EquityIdentifiers;
import grafioschtrader.dto.sector.SectorAdminDto.ConflictDto;
import grafioschtrader.dto.sector.SectorAdminDto.ListingDto;
import grafioschtrader.dto.sector.SectorAdminDto.MappingDto;
import grafioschtrader.dto.sector.SectorAdminDto.MappingOverviewDto;
import grafioschtrader.dto.sector.SectorAdminDto.MarketClassOverviewDto;
import grafioschtrader.dto.sector.SectorAdminDto.MarketClassRowDto;
import grafioschtrader.dto.sector.SectorAdminDto.ObservationDto;
import grafioschtrader.dto.sector.SectorAdminDto.ReplicationCandidateDto;
import grafioschtrader.dto.sector.SectorAdminDto.UnmappedKeyDto;
import grafioschtrader.entities.CountryMarketClass;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.EquityIssueListing;
import grafioschtrader.entities.EquityIssueObservation;
import grafioschtrader.entities.ProviderValueMap;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorAttempt;
import grafioschtrader.repository.CountryMarketClassJpaRepository;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueListingJpaRepository;
import grafioschtrader.repository.EquityIssueObservationJpaRepository;
import grafioschtrader.repository.ProviderValueMapJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritySectorAttemptJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.sector.SectorCalculation.UnmappedKey;
import grafioschtrader.sector.SectorCalculation.UnresolvedPosition;
import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.DecisionOrigin;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.HoldingType;
import grafioschtrader.types.MarketClass;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorCheck;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SectorTaxonomy;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads the sector administration views and saves provider mappings and market classes. The resource admits
 * administrators only; private holdings files never contribute keys, names or observations.
 */
@Service
@Transactional(readOnly = true)
public class SectorAdminService {
  static final String EXCHANGE = "exchange";
  static final String ASSET_CLASS = "assetClass";
  private static final int EXAMPLES = 5;

  private final CountryMarketClassJpaRepository marketClasses;
  private final ProviderValueMapJpaRepository mappings;
  private final SecuritySectorAttemptJpaRepository attempts;
  private final EquityIssueObservationJpaRepository observations;
  private final EquityIssueJpaRepository issues;
  private final EquityIssueListingJpaRepository listings;
  private final SecuritySectorConfigJpaRepository configs;
  private final SecurityJpaRepository securities;
  private final EquityObservationService classification;
  private final EquityIssueService resolver;
  private final ObjectMapper mapper;

  public SectorAdminService(ProviderValueMapJpaRepository mappings, SecuritySectorAttemptJpaRepository attempts,
      EquityIssueObservationJpaRepository observations, EquityIssueJpaRepository issues,
      EquityIssueListingJpaRepository listings, SecuritySectorConfigJpaRepository configs,
      SecurityJpaRepository securities, EquityObservationService classification, EquityIssueService resolver,
      ObjectMapper mapper, CountryMarketClassJpaRepository marketClasses) {
    this.marketClasses = marketClasses;
    this.mappings = mappings;
    this.resolver = resolver;
    this.attempts = attempts;
    this.observations = observations;
    this.issues = issues;
    this.listings = listings;
    this.configs = configs;
    this.securities = securities;
    this.classification = classification;
    this.mapper = mapper;
  }

  /** Lists configured countries alongside countries observed on issuers and issues. */
  public MarketClassOverviewDto marketClassOverview() {
    var rows = marketClasses.overview().stream()
        .map(row -> new MarketClassRowDto((String) row[0],
            row[1] == null ? null : MarketClass.getByValue(((Number) row[1]).byteValue()),
            ((Number) row[2]).doubleValue(), ((Number) row[3]).intValue(), ((Number) row[4]).intValue()))
        .toList();
    return new MarketClassOverviewDto(rows, List.of(MarketClass.values()));
  }

  /** A null classification clears the assignment. The next report reads the change directly. */
  @Transactional
  public void saveMarketClass(String countryCode, MarketClass marketClass, Integer administrator) {
    if (countryCode == null || countryCode.length() != 2
        || !countryCode.equals(EquityIdentifiers.countryCode(countryCode))) {
      throw new DataViolationException("country.code", "gt.sector.marketclass.code", null);
    }
    if (marketClass == null) {
      marketClasses.deleteById(countryCode);
    } else {
      marketClasses.save(new CountryMarketClass(countryCode, marketClass, administrator));
    }
  }

  private record Key(SectorSource source, String dataset, String providerKey) {
  }

  /** Collects the affected funds and issues of one unmapped key. */
  private static final class Usage {
    final Set<Integer> securities = new HashSet<>();
    final Set<Integer> issues = new HashSet<>();
    final List<String> examples = new ArrayList<>();
    double weight;
  }

  /**
   * Lists all mappings and every key still without one: the unmapped keys and unresolved exchanges of the last attempts
   * of public funds, and the keys of equity observations whose sector could not be mapped.
   *
   * @return mappings ordered by source, dataset and key; unmapped keys largest weight first
   */
  public MappingOverviewDto mappingOverview() {
    List<MappingDto> rows = mappings.findAll().stream()
        .map(m -> new MappingDto(m.getSource(), m.getDataset(), m.getProviderKey(), m.getTarget(), m.getTaxonomy()))
        .sorted(Comparator.comparing((MappingDto m) -> m.source().name()).thenComparing(MappingDto::dataset)
            .thenComparing(MappingDto::providerKey))
        .toList();
    Set<Key> known = rows.stream().map(m -> new Key(m.source(), m.dataset(), m.providerKey()))
        .collect(Collectors.toSet());
    Map<Key, Usage> unmapped = new LinkedHashMap<>();
    collectAttempts(known, unmapped);
    collectObservations(known, unmapped);
    List<UnmappedKeyDto> open = unmapped.entrySet().stream()
        .map(e -> new UnmappedKeyDto(e.getKey().source(), e.getKey().dataset(), e.getKey().providerKey(),
            e.getValue().securities.size(), e.getValue().issues.size(), e.getValue().weight,
            List.copyOf(e.getValue().examples)))
        .sorted(Comparator.comparingDouble(UnmappedKeyDto::weight).reversed()
            .thenComparing(Comparator.comparingInt(UnmappedKeyDto::issueCount).reversed())
            .thenComparing(UnmappedKeyDto::providerKey))
        .toList();
    return new MappingOverviewDto(rows, open, List.of(HoldingType.values()), List.of(EconomicSector.values()),
        List.of(SectorTaxonomy.values()), List.of(CommodityGroup.values()),
        Arrays.stream(CommodityType.values()).filter(CommodityType::isConcrete).toList());
  }

  private void collectAttempts(Set<Key> known, Map<Key, Usage> unmapped) {
    List<SecuritySectorAttempt> rows = attempts.findPublicWithDiagnostics();
    Map<Integer, String> names = securities
        .findAllById(rows.stream().map(SecuritySectorAttempt::getIdSecuritycurrency).distinct().toList()).stream()
        .collect(Collectors.toMap(Security::getIdSecuritycurrency, Security::getName));
    for (SecuritySectorAttempt attempt : rows) {
      Integer id = attempt.getIdSecuritycurrency();
      String name = names.get(id);
      for (UnmappedKey key : read(attempt.getUnmapped(), new TypeReference<List<UnmappedKey>>() {
      })) {
        addFund(known, unmapped, new Key(attempt.getSource(), key.dataset(), key.key()), id, name, key.weight());
      }
      for (UnresolvedPosition position : read(attempt.getUnresolved(), new TypeReference<List<UnresolvedPosition>>() {
      })) {
        if (position.exchange() != null && !position.exchange().isBlank()) {
          addFund(known, unmapped, new Key(attempt.getSource(), EXCHANGE, position.exchange()), id, name,
              position.weight());
        }
      }
    }
  }

  private static void addFund(Set<Key> known, Map<Key, Usage> unmapped, Key key, Integer id, String name,
      double weight) {
    if (key.providerKey() != null && !known.contains(key)) {
      Usage usage = unmapped.computeIfAbsent(key, _ -> new Usage());
      if (usage.securities.add(id) && usage.examples.size() < EXAMPLES && name != null) {
        usage.examples.add(name);
      }
      usage.weight += Math.abs(weight);
    }
  }

  private void collectObservations(Set<Key> known, Map<Key, Usage> unmapped) {
    List<EquityIssueObservation> sectors = observations.findUnmapped();
    List<EquityIssueObservation> countries = observations.findUnmappedCountries();
    Map<Integer, EquityIssue> byId = issues
        .findAllById(Stream.concat(sectors.stream(), countries.stream()).map(EquityIssueObservation::getIdEquityIssue)
            .distinct().toList())
        .stream().collect(Collectors.toMap(EquityIssue::getIdEquityIssue, Function.identity()));
    sectors.forEach(
        row -> addIssue(known, unmapped, new Key(row.getSource(), row.getDataset(), row.getRawKey()), row, byId));
    countries.forEach(row -> addIssue(known, unmapped,
        new Key(row.getSource(), EquityObservationService.COUNTRY, row.getCountryKey()), row, byId));
  }

  private static void addIssue(Set<Key> known, Map<Key, Usage> unmapped, Key key, EquityIssueObservation row,
      Map<Integer, EquityIssue> byId) {
    if (!known.contains(key)) {
      Usage usage = unmapped.computeIfAbsent(key, _ -> new Usage());
      EquityIssue issue = byId.get(row.getIdEquityIssue());
      if (usage.issues.add(row.getIdEquityIssue()) && usage.examples.size() < EXAMPLES && issue != null) {
        usage.examples.add(issue.getName() != null ? issue.getName() : issue.getIsin());
      }
    }
  }

  private <T> List<T> read(String json, TypeReference<List<T>> type) {
    return json == null ? List.of() : mapper.readValue(json, type);
  }

  /**
   * Saves a mapping after checking its target against the dataset, then applies it to the observations or queues the
   * affected funds for a refresh.
   *
   * @param mapping key and target chosen by the administrator
   * @return the saved mapping
   */
  @Transactional
  public MappingDto saveMapping(MappingDto mapping) {
    String dataset = mapping.dataset() == null ? "" : mapping.dataset().strip();
    boolean commodity = CommodityMappings.isCommodityDataset(dataset);
    String key = commodity ? CommodityMappings.normalizeKey(mapping.providerKey())
        : mapping.providerKey() == null ? "" : mapping.providerKey().strip();
    String target = mapping.target() == null ? "" : mapping.target().strip();
    if (mapping.source() == null || dataset.isEmpty() || dataset.length() > 30 || key == null || key.isEmpty()
        || key.length() > 80 || !validTarget(dataset, target)) {
      throw new DataViolationException("provider.key", "gt.sector.mapping.invalid", null);
    }
    ProviderValueMap row = new ProviderValueMap();
    row.setSource(mapping.source());
    row.setDataset(dataset);
    row.setProviderKey(commodity ? key : mapping.providerKey());
    row.setTarget(target);
    row.setTaxonomy(commodity || EXCHANGE.equals(dataset) || ASSET_CLASS.equals(dataset)
        || EquityObservationService.COUNTRY.equals(dataset) ? null : mapping.taxonomy());
    ProviderValueMap saved = classification.saveMapping(row);
    return new MappingDto(saved.getSource(), saved.getDataset(), saved.getProviderKey(), saved.getTarget(),
        saved.getTaxonomy());
  }

  private static boolean validTarget(String dataset, String target) {
    if (EXCHANGE.equals(dataset)) {
      return target.matches("[A-Z0-9]{4}");
    }
    if (EquityObservationService.COUNTRY.equals(dataset)) {
      return target.length() == 2 && target.equals(EquityIdentifiers.countryCode(target));
    }
    try {
      if (ASSET_CLASS.equals(dataset)) {
        HoldingType.valueOf(target);
      } else if (CommodityMappings.GROUP_DATASET.equals(dataset)) {
        CommodityGroup.valueOf(target);
      } else if (CommodityMappings.TYPE_DATASET.equals(dataset)) {
        return CommodityType.valueOf(target).isConcrete();
      } else {
        EconomicSector.valueOf(target);
      }
      return true;
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  /**
   * Lists issues whose sources disagree, whose merge is blocked or which have blocked listings, with every observation
   * and the blocked listings. Private files record no observation and appear nowhere in this list.
   *
   * @return the issues ordered by name
   */
  public List<ConflictDto> conflicts() {
    List<EquityIssue> rows = issues.findConflicts(SectorCheck.CONFLICT.getValue());
    List<Integer> ids = rows.stream().map(EquityIssue::getIdEquityIssue).toList();
    if (ids.isEmpty()) {
      return List.of();
    }
    Map<Integer, List<ObservationDto>> seen = new HashMap<>();
    observations.findByIdEquityIssueIn(ids).stream()
        .sorted(Comparator.comparing(EquityIssueObservation::getAttemptTime).reversed())
        .forEach(o -> seen.computeIfAbsent(o.getIdEquityIssue(), _ -> new ArrayList<>()).add(new ObservationDto(
            o.getSource(), o.getDataset(), o.getRawKey(), o.getSector(), o.getAsOfDate(), o.getAttemptTime())));
    Map<Integer, List<ListingDto>> blocked = new HashMap<>();
    for (EquityIssueListing l : listings.findByIdEquityIssueInAndBlockedTrue(ids)) {
      blocked.computeIfAbsent(l.getIdEquityIssue(), _ -> new ArrayList<>())
          .add(new ListingDto(l.getMic(), l.getSymbol(), l.getRawSymbol(), l.getSource()));
    }
    Map<Integer, List<Integer>> partners = mergePartners(rows);
    return rows.stream()
        .map(i -> new ConflictDto(i.getIdEquityIssue(), i.getIsin(), i.getName(), i.getSector(), i.getSectorSource(),
            i.getSectorCheck(), i.getManualReason(), i.isMergeBlocked(), i.getCompanyKey(), i.getCompanyKeyOrigin(),
            partners.getOrDefault(i.getIdEquityIssue(), List.of()), seen.getOrDefault(i.getIdEquityIssue(), List.of()),
            blocked.getOrDefault(i.getIdEquityIssue(), List.of())))
        .toList();
  }

  /** Pairs the two issues of each blocked merge, as far as the local index still links them. */
  private Map<Integer, List<Integer>> mergePartners(List<EquityIssue> rows) {
    Map<Integer, List<Integer>> partners = new HashMap<>();
    if (rows.stream().noneMatch(EquityIssue::isMergeBlocked) || !resolver.loadIndex()) {
      return partners;
    }
    for (EquityIssue listingOnly : issues.findByMergeBlockedTrueAndIsinIsNull()) {
      Integer partner = resolver.mergePartner(listingOnly);
      if (partner != null) {
        partners.computeIfAbsent(listingOnly.getIdEquityIssue(), _ -> new ArrayList<>()).add(partner);
        partners.computeIfAbsent(partner, _ -> new ArrayList<>()).add(listingOnly.getIdEquityIssue());
      }
    }
    return partners;
  }

  /**
   * Lists public funds with published holdings whose replication is unknown, largest value held over all tenants first,
   * together with the verdict the name rule would give.
   *
   * @param currency currency of the administrator's tenant, in which the held value is expressed
   * @return the funds awaiting a replication decision
   */
  public List<ReplicationCandidateDto> replicationCandidates(String currency) {
    return configs
        .findReplicationCandidates(currency, Replication.UNKNOWN.getValue(), CompositionKind.HOLDINGS.getValue())
        .stream().map(r -> {
          String name = (String) r[1];
          String lower = name.toLowerCase(Locale.ROOT);
          return new ReplicationCandidateDto(((Number) r[0]).intValue(), name, (String) r[2], (String) r[3],
              DecisionOrigin.getByValue(((Number) r[4]).byteValue()),
              lower.contains("swap") || lower.contains("synthetic") ? Replication.SYNTHETIC.name() : null, date(r[5]),
              r[6] == null ? null : ((Number) r[6]).doubleValue(), currency);
        }).toList();
  }

  private static LocalDate date(Object value) {
    return value instanceof java.sql.Date date ? date.toLocalDate() : (LocalDate) value;
  }
}
