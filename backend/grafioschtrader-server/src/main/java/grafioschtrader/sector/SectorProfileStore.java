package grafioschtrader.sector;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.exceptions.DataViolationException;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.EquityIssueKey.Listing;
import grafioschtrader.connector.sector.PeerContent;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.FundHolding;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecurityCommodityWeight;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.entities.SecuritySectorWeight;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueListingJpaRepository;
import grafioschtrader.repository.FundHoldingJpaRepository;
import grafioschtrader.repository.SecurityCommodityWeightJpaRepository;
import grafioschtrader.repository.SecurityJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.repository.SecuritySectorWeightJpaRepository;
import grafioschtrader.repository.TenantJpaRepository;
import grafioschtrader.sector.SectorCalculation.CommodityCoverage;
import grafioschtrader.sector.SectorCalculation.CommodityKey;
import grafioschtrader.sector.SectorCalculation.CommodityWeight;
import grafioschtrader.sector.SectorCalculation.Distribution;
import grafioschtrader.sector.SectorCalculation.Holding;
import grafioschtrader.sector.SectorCalculation.Weight;
import grafioschtrader.sector.SectorCalculation.WeightKey;
import grafioschtrader.sector.SectorPublicationPolicy.Decision;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorSource;

/** Writes a complete publication under the caller's lock. Reclassification leaves the original fetch time intact. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
class SectorProfileStore {
  private final SecurityJpaRepository securities;
  private final SecuritySectorProfileJpaRepository profiles;
  private final SecuritySectorWeightJpaRepository weights;
  private final SecurityCommodityWeightJpaRepository commodityWeights;
  private final FundHoldingJpaRepository holdings;
  private final BondIssuerService bonds;
  private final EquityIssueJpaRepository issues;
  private final EquityIssueListingJpaRepository listings;
  private final EquityIssueService resolver;
  private final TenantJpaRepository tenants;
  private final int maxTenantRows;

  SectorProfileStore(SecurityJpaRepository securities, SecuritySectorProfileJpaRepository profiles,
      SecuritySectorWeightJpaRepository weights, SecurityCommodityWeightJpaRepository commodityWeights,
      FundHoldingJpaRepository holdings, EquityIssueJpaRepository issues, EquityIssueListingJpaRepository listings,
      EquityIssueService resolver, TenantJpaRepository tenants, BondIssuerService bonds,
      @Value("${gt.sector.holdings.tenant.max.rows:20000}") int maxTenantRows) {
    this.securities = securities;
    this.tenants = tenants;
    this.maxTenantRows = maxTenantRows;
    this.profiles = profiles;
    this.weights = weights;
    this.commodityWeights = commodityWeights;
    this.holdings = holdings;
    this.bonds = bonds;
    this.issues = issues;
    this.listings = listings;
    this.resolver = resolver;
  }

  SecuritySectorProfile forUpdate(Integer id) {
    return profiles.findForUpdate(id).orElseGet(() -> {
      var profile = new SecuritySectorProfile();
      profile.setIdSecuritycurrency(id);
      return profile;
    });
  }

  boolean hasHoldings(SecuritySectorProfile current) {
    return current != null && current.getCompositionKind() == CompositionKind.HOLDINGS
        && (holdings.existsByIdSecuritycurrency(current.getIdSecuritycurrency())
            || bonds.hasHoldings(current.getIdSecuritycurrency()));
  }

  /** A replacement frees its old rows. Copies of a public composition also count towards private storage. */
  boolean fits(Security security, int rows) {
    Integer tenant = security.getIdTenantPrivate();
    if (tenant == null || rows == 0) {
      return true;
    }
    tenants.lockMonitoringTenant(tenant).orElseThrow();
    return holdings.countOtherPrivateHoldings(tenant, security.getIdSecuritycurrency()) + rows <= maxTenantRows;
  }

  void checkCapacity(Security security, int rows) {
    if (!fits(security, rows)) {
      throw new DataViolationException("sector.holdings.file", "gt.sector.holdings.limit",
          new Object[] { maxTenantRows });
    }
  }

  /** Copies the terminal target, including the one explicit holding required for a direct equity proxy. */
  boolean copy(Security security, SecuritySectorProfile profile, SecuritySectorProfile target) {
    Integer id = target.getIdSecuritycurrency();
    List<FundHolding> rows;
    if (target.getCompositionKind() == CompositionKind.ISSUE) {
      var position = new FundHolding();
      position.setIdEquityIssue(target.getIdEquityIssue());
      position.setGrossWeight(1.0);
      position.setWeight(1.0);
      rows = List.of(position);
    } else {
      rows = holdings.findByIdSecuritycurrency(id);
    }
    var bondRows = bonds.positions(id);
    if (!fits(security, rows.size() + bondRows.size())) {
      return false;
    }
    Map<WeightKey, Weight> copiedWeights = loadWeights(id);
    Map<CommodityKey, CommodityWeight> copiedCommodityWeights = loadCommodityWeights(id);
    var distribution = new Distribution(target.getCompositionKind(), target.getSectorAssignment(), target.getQuality(),
        target.getRawWeightSum(), target.getGrossWeight(), target.getEquityWeight(), target.getNonEquityWeight(),
        target.getUnresolvedGrossWeight(), target.getUnidentifiedGrossWeight(), positions(rows, new HashMap<>()),
        bondRows, copiedWeights, copiedCommodityWeights);
    profile.setSource(SectorSource.PROXY);
    profile.setIdCompositionSecuritycurrency(id);
    profile.setOriginSource(null);
    profile.setIdGNet(null);
    profile.setIdEquityIssue(target.getIdEquityIssue());
    profile.setFetchedTime(target.getFetchedTime());
    profile.setAsOfDate(target.getAsOfDate());
    profile.setPublishedDate(target.getPublishedDate());
    profile.setSourceVersion(target.getSourceVersion());
    profile.setManualIdUser(null);
    profile.setManualReason(null);
    writeDistribution(profile, distribution);
    replaceHoldings(profile.getIdSecuritycurrency(), distribution.holdings());
    bonds.copy(profile.getIdSecuritycurrency(), bondRows);
    return true;
  }

  /** The caller already excluded rejected and protected profiles. Only replacement may change child rows. */
  void publish(SecuritySectorProfile profile, Decision decision, SectorSource source, CompositionAnswer answer,
      LocalDateTime fetched, Distribution distribution, Integer issueId) {
    profile.setFetchedTime(fetched);
    if (decision == Decision.FETCHED || decision == Decision.METADATA) {
      bonds.publish(profile.getIdSecuritycurrency(), distribution.bondHoldings(), false);
    }
    // A repeated confirmation names the last peer. Every other source clears the origin.
    PeerContent peer = source == SectorSource.GTNET && answer.content() instanceof PeerContent content ? content : null;
    profile.setOriginSource(peer == null ? null : peer.origin());
    profile.setIdGNet(peer == null ? null : peer.idGNet());
    if (decision == Decision.FETCHED) {
      return;
    }
    profile.setSource(source);
    profile.setAsOfDate(answer.asOfDate());
    profile.setPublishedDate(answer.publishedDate());
    profile.setSourceVersion(answer.sourceVersion());
    profile.setQuality(distribution.quality());
    if (decision == Decision.METADATA) {
      return;
    }
    profile.setIdEquityIssue(issueId);
    profile.setIdCompositionSecuritycurrency(null);
    if (!SectorPublicationPolicy.protectedProfile(profile)) {
      profile.setManualIdUser(null);
      profile.setManualReason(null);
    }
    writeDistribution(profile, distribution);
    replaceHoldings(profile.getIdSecuritycurrency(), distribution.holdings());
    bonds.publish(profile.getIdSecuritycurrency(), distribution.bondHoldings(), true);
    resolver.deleteUnreferenced();
  }

  private void writeDistribution(SecuritySectorProfile profile, Distribution distribution) {
    profile.setCompositionKind(distribution.compositionKind());
    profile.setSectorAssignment(distribution.sectorAssignment());
    profile.setQuality(distribution.quality());
    profile.setRawWeightSum(distribution.rawWeightSum());
    profile.setGrossWeight(distribution.grossWeight());
    profile.setEquityWeight(distribution.equityWeight());
    profile.setIdentifiedWeight(distribution.identifiedWeight());
    profile.setNonEquityWeight(distribution.nonEquityWeight());
    profile.setUnresolvedGrossWeight(distribution.unresolvedGrossWeight());
    profile.setUnidentifiedGrossWeight(distribution.unidentifiedGrossWeight());
    profile.setContentHash(distribution.contentHash());
    profile.setComputedTime(LocalDateTime.now(ZoneOffset.UTC));
    profile.setRecomputePending(false);
    profiles.saveAndFlush(profile);
    replaceWeights(profile.getIdSecuritycurrency(), distribution.weights());
    replaceCommodityWeights(profile.getIdSecuritycurrency(), distribution.commodityWeights());
  }

  /** Computes the gross economic group and concrete type coverage of a stored commodity profile, or null when empty. */
  CommodityCoverage commodityCoverage(Integer id) {
    return CommodityCoverage.of(loadCommodityWeights(id));
  }

  private void replaceCommodityWeights(Integer id, Map<CommodityKey, CommodityWeight> distribution) {
    Map<CommodityKey, SecurityCommodityWeight> old = commodityWeights.findByIdSecuritycurrency(id).stream().collect(
        Collectors.toMap(w -> new CommodityKey(w.getCommodityGroup(), w.getCommodityType()), Function.identity()));
    if (distribution.isEmpty()) {
      if (!old.isEmpty()) {
        commodityWeights.deleteAll(old.values());
      }
      return;
    }
    double sum = distribution.values().stream().mapToDouble(CommodityWeight::weight).sum();
    if (!Double.isFinite(sum) || Math.abs(sum - 1.0) > 1e-9) {
      throw new IllegalArgumentException("Commodity weights must sum to one");
    }
    distribution.forEach((key, value) -> {
      SecurityCommodityWeight row = old.remove(key);
      boolean insert = row == null;
      if (insert) {
        row = new SecurityCommodityWeight();
        row.setIdSecuritycurrency(id);
        row.setCommodityGroup(key.group());
        row.setCommodityType(key.type());
      }
      row.setWeight(value.weight());
      row.setGrossWeight(value.grossWeight());
      if (insert) {
        commodityWeights.save(row);
      }
    });
    if (!old.isEmpty()) {
      commodityWeights.deleteAll(old.values());
    }
  }

  private Map<CommodityKey, CommodityWeight> loadCommodityWeights(Integer id) {
    Map<CommodityKey, CommodityWeight> map = new TreeMap<>();
    for (SecurityCommodityWeight row : commodityWeights.findByIdSecuritycurrency(id)) {
      map.put(new CommodityKey(row.getCommodityGroup(), row.getCommodityType()),
          new CommodityWeight(row.getWeight(), row.getGrossWeight()));
    }
    return map;
  }

  private void replaceWeights(Integer id, Map<WeightKey, Weight> distribution) {
    double sum = distribution.values().stream().mapToDouble(Weight::weight).sum();
    if (!Double.isFinite(sum) || Math.abs(sum - 1.0) > 1e-9) {
      throw new IllegalArgumentException("Sector weights must sum to one");
    }
    Map<WeightKey, SecuritySectorWeight> old = weights.findByIdSecuritycurrency(id).stream()
        .collect(Collectors.toMap(w -> new WeightKey(w.getSleeve(), w.getSector()), Function.identity()));
    distribution.forEach((key, value) -> {
      SecuritySectorWeight row = old.remove(key);
      boolean insert = row == null;
      if (insert) {
        row = new SecuritySectorWeight();
        row.setIdSecuritycurrency(id);
        row.setSleeve(key.sleeve());
        row.setSector(key.sector());
      }
      row.setWeight(value.weight());
      row.setGrossWeight(value.grossWeight());
      row.setSectorAssignment(value.sectorAssignment());
      if (insert) {
        weights.save(row);
      }
    });
    weights.deleteAll(old.values());
  }

  private Map<WeightKey, Weight> loadWeights(Integer id) {
    Map<WeightKey, Weight> map = new TreeMap<>();
    for (SecuritySectorWeight row : weights.findByIdSecuritycurrency(id)) {
      map.put(new WeightKey(row.getSleeve(), row.getSector()),
          new Weight(row.getWeight(), row.getGrossWeight(), row.getSectorAssignment()));
    }
    return map;
  }

  private void replaceHoldings(Integer id, List<Holding> positions) {
    Map<Integer, FundHolding> old = holdings.findByIdSecuritycurrency(id).stream()
        .collect(Collectors.toMap(FundHolding::getIdEquityIssue, Function.identity()));
    for (Holding position : positions) {
      FundHolding row = old.remove(position.idEquityIssue());
      boolean insert = row == null;
      if (insert) {
        row = new FundHolding();
        row.setIdSecuritycurrency(id);
        row.setIdEquityIssue(position.idEquityIssue());
      }
      row.setWeight(position.weight());
      row.setGrossWeight(position.grossWeight());
      row.setFileName(position.fileName());
      row.setFileSector(position.fileSector());
      if (insert) {
        holdings.save(row);
      }
    }
    holdings.deleteAll(old.values());
  }

  /** Called once for each pending profile. The flag is cleared only when the new weights also commit. */
  void recompute(Integer id) {
    SecuritySectorProfile profile = profiles.findForUpdate(id).orElse(null);
    if (profile == null || !profile.isRecomputePending()) {
      return;
    }
    if (profile.getCompositionKind() == CompositionKind.ISSUE && profile.getIdEquityIssue() != null) {
      EquityIssue issue = issues.findById(profile.getIdEquityIssue()).orElseThrow();
      writeDistribution(profile, SectorCalculator.direct(issue.getSector()));
    } else if (profile.getCompositionKind() == CompositionKind.HOLDINGS) {
      writeDistribution(profile, recalculate(profile));
    } else {
      profile.setRecomputePending(false);
    }
  }

  private Distribution recalculate(SecuritySectorProfile profile) {
    Integer id = profile.getIdSecuritycurrency();
    List<FundHolding> rows = holdings.findByIdSecuritycurrency(id);
    Map<Integer, EconomicSector> sectors = new HashMap<>();
    AssetclassType assetclassType = securities.findById(id).map(s -> s.getAssetClass().getCategoryType())
        .orElse(AssetclassType.EQUITIES);
    return SectorCalculator.recalculate(profile, loadWeights(id), positions(rows, sectors), bonds.positions(id),
        sectors, assetclassType);
  }

  private List<Holding> positions(List<FundHolding> rows, Map<Integer, EconomicSector> sectors) {
    List<Integer> ids = rows.stream().map(FundHolding::getIdEquityIssue).toList();
    Map<Integer, String> keys = new HashMap<>();
    for (EquityIssue issue : issues.findAllById(ids)) {
      if (issue.getIsin() != null) {
        keys.put(issue.getIdEquityIssue(), issue.getIsin());
      }
      if (issue.getSector() != null) {
        sectors.put(issue.getIdEquityIssue(), issue.getSector());
      }
    }
    List<Integer> missing = ids.stream().filter(id -> !keys.containsKey(id)).toList();
    if (!missing.isEmpty()) {
      for (var listing : listings.findByIdEquityIssueInAndBlockedFalse(missing)) {
        String key = new Listing(listing.getMic(), listing.getSymbol()).key();
        keys.merge(listing.getIdEquityIssue(), key, (a, b) -> a.compareTo(b) <= 0 ? a : b);
      }
    }
    List<Holding> positions = new ArrayList<>();
    for (FundHolding row : rows) {
      Integer id = row.getIdEquityIssue();
      if (!keys.containsKey(id)) {
        throw new IllegalStateException("No usable identifier for equity issue " + id);
      }
      positions.add(
          new Holding(id, keys.get(id), row.getWeight(), row.getGrossWeight(), row.getFileName(), row.getFileSector()));
    }
    return positions;
  }
}
