package grafioschtrader.sector;

import java.time.LocalDate;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.context.MessageSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.common.ClientClock;
import grafiosch.entities.User;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.reportviews.securityaccount.SectorAllocationDto.ProfileDto;
import grafioschtrader.reportviews.securityaccount.SectorReportInfoDto;
import grafioschtrader.reportviews.securityaccount.SectorReportInfoDto.AffectedDto;
import grafioschtrader.reportviews.securityaccount.SectorReportInfoDto.PriceMissingDto;
import grafioschtrader.reportviews.securityaccount.SecurityPositionSummary;
import grafioschtrader.repository.ProviderValueMapJpaRepository;
import grafioschtrader.repository.SecurityCommodityWeightJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritySectorConfigJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.repository.SecuritySectorWeightJpaRepository;
import grafioschtrader.sector.SectorCalculation.CommodityKey;
import grafioschtrader.sector.SectorCalculation.CommodityWeight;
import grafioschtrader.sector.SectorCalculation.Weight;
import grafioschtrader.sector.SectorCalculation.WeightKey;
import grafioschtrader.service.GlobalparametersService;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.HoldingType;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorAssignment;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.SectorTaxonomy;

/** Reads one consistent set of published profiles and weights for both sector reports. */
@Service
public class SectorReportDataService {
  private static final String BOND_SECTOR_DATASET = HoldingType.BOND.sectorDataset();
  private final SectorAccessService access;
  private final SecurityJpaRepository securities;
  private final SecuritySectorProfileJpaRepository profiles;
  private final SecuritySectorWeightJpaRepository weights;
  private final SecurityCommodityWeightJpaRepository commodityWeights;
  private final SecuritySectorConfigJpaRepository configs;
  private final ProviderValueMapJpaRepository mappings;
  private final MessageSource messages;
  private final GlobalparametersService parameters;

  public SectorReportDataService(SectorAccessService access, SecurityJpaRepository securities,
      SecuritySectorProfileJpaRepository profiles, SecuritySectorWeightJpaRepository weights,
      SecurityCommodityWeightJpaRepository commodityWeights, SecuritySectorConfigJpaRepository configs,
      ProviderValueMapJpaRepository mappings, MessageSource messages, GlobalparametersService parameters) {
    this.access = access;
    this.securities = securities;
    this.profiles = profiles;
    this.weights = weights;
    this.commodityWeights = commodityWeights;
    this.configs = configs;
    this.mappings = mappings;
    this.messages = messages;
    this.parameters = parameters;
  }

  /**
   * Only the published distribution is used, also during a pending refresh.
   *
   * @param weights               published weights by sleeve and sector
   * @param profile               origin of the publication, with the assignment and taxonomy of the whole profile
   * @param equityTaxonomy        vocabulary of the source for equity sectors, null when it has none
   * @param bondTaxonomy          vocabulary of the source for bond issuer sectors, null when it has none
   * @param idBondIssuer          issuer chosen for a direct bond, independently of its sector distribution
   * @param privateBondIssuerName free-text issuer of a private direct bond, visible only to its owning tenant
   * @param commodityWeights      published commodity weights for {@link AssetclassType#COMMODITIES}, empty otherwise
   */
  public record Classification(Map<WeightKey, Weight> weights, ProfileDto profile, SectorTaxonomy equityTaxonomy,
      SectorTaxonomy bondTaxonomy, Integer idBondIssuer, String privateBondIssuerName,
      Map<CommodityKey, CommodityWeight> commodityWeights) {

    public Classification(Map<WeightKey, Weight> weights, ProfileDto profile, SectorTaxonomy equityTaxonomy,
        SectorTaxonomy bondTaxonomy, Integer idBondIssuer, String privateBondIssuerName) {
      this(weights, profile, equityTaxonomy, bondTaxonomy, idBondIssuer, privateBondIssuerName, Map.of());
    }

    public Classification {
      commodityWeights = commodityWeights == null ? Map.of() : Map.copyOf(commodityWeights);
    }

    /** Sums the signed weights of all sleeves by sector, for dominant-sector grouping and company concentration. */
    public Map<EconomicSector, Double> bySector() {
      Map<EconomicSector, Double> summed = new EnumMap<>(EconomicSector.class);
      weights.forEach((key, value) -> summed.merge(key.sector(), value.weight(), Double::sum));
      return summed;
    }

    /**
     * Origin of one published entry. Each sleeve keeps its own assignment, and a provider taxonomy is named only for a
     * PROVIDER assignment: the bond vocabulary for a sleeve that resolves to a bond class, else the equity vocabulary.
     *
     * @param key    sleeve and sector of the entry
     * @param weight published entry
     * @param held   asset class of the held instrument, which a HELD sleeve stands for
     * @return the profile of the contribution
     */
    public ProfileDto profileFor(WeightKey key, Weight weight, AssetclassType held) {
      SectorAssignment assignment = weight.sectorAssignment() == null ? profile.sectorAssignment()
          : weight.sectorAssignment();
      SectorTaxonomy taxonomy = null;
      if (assignment == SectorAssignment.PROVIDER) {
        AssetclassType resolved = key.sleeve().resolve(held);
        taxonomy = resolved == AssetclassType.FIXED_INCOME || resolved == AssetclassType.CONVERTIBLE_BOND ? bondTaxonomy
            : equityTaxonomy;
        taxonomy = taxonomy == null ? SectorTaxonomy.UNKNOWN : taxonomy;
      }
      return profile.withAssignment(assignment, taxonomy);
    }
  }

  /**
   * Whether a position stays outside the sector classification: Forex, a currency instrument or a non-investable index,
   * such as an ETF on a currency pair. A CFD on a share, fund or commodity is classified through its proxy. An outside
   * position enters a report once at its account value, without leverage, and never as unclassified.
   *
   * @param security held instrument, not a cash account
   * @return true when no sector profile applies to it
   */
  public static boolean outsideClassification(Security security) {
    return SectorProxyService.excluded(security);
  }

  /**
   * Signed exposure of one valued position. A classifiable CFD contributes its notional. Every other position
   * contributes its account value times the leverage factor. The notional is {@code valueSecurityMC} when that figure
   * still equals the sum over the open margin lots, and the sum when a close has overwritten it.
   *
   * @param summary position after the main-currency conversion
   * @return unrounded exposure in the reporting currency
   */
  public static double positionExposure(SecurityPositionSummary summary) {
    if (SectorProxyService.classifiableCfd(summary.getSecurity())) {
      return marginNotional(summary);
    }
    return summary.accountValueSecurityMC * summary.getSecurity().getLeverageFactor();
  }

  /** Sum of {@code openUnits × valuePerPoint × closePrice × reportExchangeRate} over lots that are still open. */
  private static double marginNotional(SecurityPositionSummary summary) {
    double price = summary.closePrice == null ? 0.0 : summary.closePrice;
    double rate = summary.reportExchangeRate;
    double sum = 0.0;
    for (var open : summary.getTransactionsMarginOpenUnitsMap().values()) {
      if (!open.markForRemove && open.openTransaction != null) {
        sum += open.openUnits * open.openTransaction.getValuePerPoint() * price * rate;
      }
    }
    return sameAmount(sum, summary.valueSecurityMC) ? summary.valueSecurityMC : sum;
  }

  /** Equal within a tight relative tolerance, so the order of the lot sum does not hide an overwritten valuation. */
  private static boolean sameAmount(double left, double right) {
    double scale = Math.max(1.0, Math.max(Math.abs(left), Math.abs(right)));
    return Math.abs(left - right) <= 1e-6 * scale;
  }

  /**
   * Reads the published profiles, weights, decisions and proxy targets of all classifiable positions at once. A
   * position without a profile is classified as fully UNCLASSIFIED. A position or proxy target the active tenant may
   * not read aborts the report rather than leaking a private composition.
   *
   * @param positions positions in the authorized reporting scope
   * @return classification by security id, excluding cash, Forex and currency CFDs
   */
  @Transactional(readOnly = true)
  public Map<Integer, Classification> load(List<SecurityPositionSummary> positions) {
    return loadSecurities(positions.stream().map(SecurityPositionSummary::getSecurity).toList());
  }

  /**
   * Loads published classifications with the same tenant and proxy checks for watchlists and held positions.
   *
   * @param securitiesInScope instruments of the requested report
   * @return classifications keyed by security id, including unclassified instruments
   */
  @Transactional(readOnly = true)
  public Map<Integer, Classification> loadSecurities(List<Security> securitiesInScope) {
    var instruments = securitiesInScope.stream()
        .filter(s -> s.getId() > 0 && (!s.isMarginInstrument() || SectorProxyService.classifiableCfd(s))).toList();
    if (instruments.stream().anyMatch(s -> !access.canRead(s))) {
      throw new AccessDeniedException("No read access to this sector profile");
    }
    var ids = instruments.stream().map(Security::getId).toList();
    if (ids.isEmpty()) {
      return Map.of();
    }
    var published = profiles.findAllById(ids).stream()
        .collect(Collectors.toMap(SecuritySectorProfile::getIdSecuritycurrency, Function.identity()));
    var decisions = configs.findAllById(ids).stream()
        .collect(Collectors.toMap(SecuritySectorConfig::getIdSecuritycurrency, Function.identity()));
    Map<Integer, Map<WeightKey, Weight>> distributions = new HashMap<>();
    for (var row : weights.findByIdSecuritycurrencyIn(ids)) {
      distributions.computeIfAbsent(row.getIdSecuritycurrency(), _ -> new TreeMap<>()).put(
          new WeightKey(row.getSleeve(), row.getSector()),
          new Weight(row.getWeight(), row.getGrossWeight(), row.getSectorAssignment()));
    }
    var commodityIds = instruments.stream()
        .filter(s -> s.getAssetClass().getCategoryType() == AssetclassType.COMMODITIES).map(Security::getId).toList();
    Map<Integer, Map<CommodityKey, CommodityWeight>> commodityDistributions = new HashMap<>();
    if (!commodityIds.isEmpty()) {
      for (var row : commodityWeights.findByIdSecuritycurrencyIn(commodityIds)) {
        commodityDistributions.computeIfAbsent(row.getIdSecuritycurrency(), _ -> new TreeMap<>()).put(
            new CommodityKey(row.getCommodityGroup(), row.getCommodityType()),
            new CommodityWeight(row.getWeight(), row.getGrossWeight()));
      }
    }

    var targetIds = published.values().stream().map(SecuritySectorProfile::getIdCompositionSecuritycurrency)
        .filter(Objects::nonNull).distinct().toList();
    var targets = securities.findAllById(targetIds).stream()
        .collect(Collectors.toMap(Security::getId, Function.identity()));
    var sources = profiles.findAllById(targetIds).stream()
        .collect(Collectors.toMap(SecuritySectorProfile::getIdSecuritycurrency, SecuritySectorProfile::getSource));
    boolean provider = published.values().stream().anyMatch(p -> p.getSectorAssignment() == SectorAssignment.PROVIDER)
        || distributions.values().stream().flatMap(d -> d.values().stream())
            .anyMatch(w -> w.sectorAssignment() == SectorAssignment.PROVIDER);
    var taxonomies = provider ? providerTaxonomies() : new ProviderTaxonomies(Map.of(), Map.of());

    Map<Integer, Classification> result = new HashMap<>();
    for (Security security : instruments) {
      Integer id = security.getId();
      var profile = published.get(id);
      var config = decisions.get(id);
      Integer idBondIssuer = config != null && security.isBondDirectInvestment() ? config.getIdBondIssuer() : null;
      String privateBondIssuerName = config != null && security.isBondDirectInvestment()
          && security.getIdTenantPrivate() != null ? config.getPrivateBondIssuerName() : null;
      boolean needsConfirmation = config != null && config.isNeedsConfirmation();
      if (profile == null) {
        result.put(id, new Classification(unclassified(null),
            new ProfileDto(null, null, null, null, null, null, null, null, false, needsConfirmation, false, null, null),
            null, null, idBondIssuer, privateBondIssuerName));
        continue;
      }
      Integer targetId = profile.getIdCompositionSecuritycurrency();
      Security target = targets.get(targetId);
      if (targetId != null && (target == null || !access.canRead(target)
          || !SectorAccessService.readable(target, security.getIdTenantPrivate()))) {
        throw new AccessDeniedException("No read access to this sector proxy");
      }
      var source = targetId == null ? profile.getSource() : sources.get(targetId);
      var equityTaxonomy = taxonomies.equity().get(source);
      var bondTaxonomy = taxonomies.bond().get(source);
      var taxonomy = profile.getSectorAssignment() == SectorAssignment.PROVIDER
          ? equityTaxonomy == null ? Objects.requireNonNullElse(bondTaxonomy, SectorTaxonomy.UNKNOWN) : equityTaxonomy
          : null;
      boolean unconfirmed = targetId == null && profile.getCompositionKind() == CompositionKind.HOLDINGS
          && (config == null || config.getReplication() == Replication.UNKNOWN);
      var details = new ProfileDto(profile.getCompositionKind(), profile.getSectorAssignment(), profile.getSource(),
          taxonomy, targetId, target == null ? null : target.getName(), profile.getQuality(), profile.getAsOfDate(),
          unconfirmed, needsConfirmation, profile.isRecomputePending(), profile.getUnidentifiedGrossWeight(),
          profile.getUnresolvedGrossWeight());
      Map<WeightKey, Weight> securityWeights = legacyDerivedBond(security, profile)
          ? unclassified(profile.getSectorAssignment())
          : distributions.getOrDefault(id, unclassified(profile.getSectorAssignment()));
      result.put(id, new Classification(securityWeights, details, equityTaxonomy, bondTaxonomy, idBondIssuer,
          privateBondIssuerName, commodityDistributions.getOrDefault(id, Map.of())));
    }
    return result;
  }

  private static Map<WeightKey, Weight> unclassified(SectorAssignment assignment) {
    return Map.of(new WeightKey(SectorSleeve.HELD, EconomicSector.UNCLASSIFIED), new Weight(1.0, 1.0, assignment));
  }

  private static boolean legacyDerivedBond(Security security, SecuritySectorProfile profile) {
    AssetclassType category = security.getAssetClass().getCategoryType();
    return (category == AssetclassType.FIXED_INCOME || category == AssetclassType.CONVERTIBLE_BOND)
        && profile.getSource() == SectorSource.DERIVED && profile.getCompositionKind() == CompositionKind.CATEGORY;
  }

  /** Vocabularies of each source, kept apart for equity sectors and bond issuer sectors. */
  private record ProviderTaxonomies(Map<SectorSource, SectorTaxonomy> equity, Map<SectorSource, SectorTaxonomy> bond) {
  }

  private ProviderTaxonomies providerTaxonomies() {
    Map<SectorSource, SectorTaxonomy> equity = new EnumMap<>(SectorSource.class);
    Map<SectorSource, SectorTaxonomy> bond = new EnumMap<>(SectorSource.class);
    for (var mapping : mappings.findByDatasetIn(List.of("sectorWeightings", "sectors", BOND_SECTOR_DATASET))) {
      if (mapping.getTaxonomy() != null) {
        var families = BOND_SECTOR_DATASET.equals(mapping.getDataset()) ? bond : equity;
        families.merge(mapping.getSource(), mapping.getTaxonomy(), (a, b) -> a == b ? a : SectorTaxonomy.UNKNOWN);
      }
    }
    return new ProviderTaxonomies(equity, bond);
  }

  /**
   * Summarises the publication state of the classifications used by a report: the as-of range, the positions with an
   * undated or stale profile, with unconfirmed replication, awaiting confirmation or recalculation, and the positions
   * without a price. For a past valuation date it adds the translated note that today's classification was used.
   *
   * @param positions       positions after the main currency conversion
   * @param classifications current publications keyed by the held security
   * @param untilDate       valuation date, independent of the age of today's publications
   * @return dates and warnings counted once per position before splitting it among sectors
   */
  public SectorReportInfoDto reportInfo(List<SecurityPositionSummary> positions,
      Map<Integer, Classification> classifications, LocalDate untilDate) {
    LocalDate today = ClientClock.today();
    LocalDate cutoff = today.minusDays(parameters.getSectorMaxAgeDays());
    LocalDate from = null;
    LocalDate to = null;
    var stale = new AffectedPositions();
    var unconfirmed = new AffectedPositions();
    var confirmation = new AffectedPositions();
    var pending = new AffectedPositions();
    for (var position : positions) {
      var classification = classifications.get(position.getSecurity().getId());
      if (classification == null || position.accountValueSecurityMC == 0) {
        continue;
      }
      ProfileDto profile = classification.profile();
      LocalDate date = profile.asOfDate();
      if (date != null) {
        from = from == null || date.isBefore(from) ? date : from;
        to = to == null || date.isAfter(to) ? date : to;
      }
      if (profile.compositionKind() != null && (date == null || date.isBefore(cutoff))) {
        stale.add(position);
      }
      if (profile.replicationUnconfirmed()) {
        unconfirmed.add(position);
      }
      if (profile.needsConfirmation()) {
        confirmation.add(position);
      }
      if (profile.recomputePending()) {
        pending.add(position);
      }
    }
    var missing = positions.stream().filter(p -> p.priceMissing).map(p -> p.getSecurity().getName()).sorted().toList();
    String note = null;
    if (untilDate.isBefore(today)) {
      var user = (User) SecurityContextHolder.getContext().getAuthentication().getDetails();
      note = messages.getMessage("gt.sector.report.history", null, user.createAndGetJavaLocale());
    }
    return new SectorReportInfoDto(from, to, stale.summary(), unconfirmed.summary(), confirmation.summary(),
        pending.summary(), new PriceMissingDto(missing.size(), missing), note, productLinks(positions));
  }

  /**
   * Collects the product hyperlinks of the held securities, so that a report row naming a security can open the page of
   * its issuer without loading the security. Cash positions and securities without a link are left out.
   *
   * @param positions positions of the report
   * @return product hyperlinks keyed by the id of the security
   */
  public static Map<Integer, String> productLinks(List<SecurityPositionSummary> positions) {
    Map<Integer, String> links = new HashMap<>();
    for (var position : positions) {
      var security = position.getSecurity();
      if (security.getId() != null && security.getId() > 0 && security.getProductLink() != null
          && !security.getProductLink().isBlank()) {
        links.putIfAbsent(security.getId(), security.getProductLink());
      }
    }
    return links;
  }

  private static class AffectedPositions {
    private int count;
    private double amount;

    private void add(SecurityPositionSummary position) {
      count++;
      amount += position.accountValueSecurityMC;
    }

    private AffectedDto summary() {
      return new AffectedDto(count, amount);
    }
  }
}
