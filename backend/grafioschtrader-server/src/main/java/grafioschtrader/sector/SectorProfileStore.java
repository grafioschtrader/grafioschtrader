package grafioschtrader.sector;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.EquityIssueKey.Listing;
import grafioschtrader.entities.EquityIssue;
import grafioschtrader.entities.FundHolding;
import grafioschtrader.entities.SecuritySectorProfile;
import grafioschtrader.entities.SecuritySectorWeight;
import grafioschtrader.repository.EquityIssueJpaRepository;
import grafioschtrader.repository.EquityIssueListingJpaRepository;
import grafioschtrader.repository.FundHoldingJpaRepository;
import grafioschtrader.repository.SecuritySectorProfileJpaRepository;
import grafioschtrader.repository.SecuritySectorWeightJpaRepository;
import grafioschtrader.sector.SectorCalculation.Distribution;
import grafioschtrader.sector.SectorCalculation.Holding;
import grafioschtrader.sector.SectorPublicationPolicy.Decision;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorSource;

/** Writes a complete publication under the caller's lock. Reclassification leaves the original fetch time intact. */
@Service
@Transactional(propagation = Propagation.MANDATORY)
class SectorProfileStore {
  private final SecuritySectorProfileJpaRepository profiles;
  private final SecuritySectorWeightJpaRepository weights;
  private final FundHoldingJpaRepository holdings;
  private final EquityIssueJpaRepository issues;
  private final EquityIssueListingJpaRepository listings;
  private final EquityIssueService resolver;

  SectorProfileStore(SecuritySectorProfileJpaRepository profiles, SecuritySectorWeightJpaRepository weights,
      FundHoldingJpaRepository holdings, EquityIssueJpaRepository issues, EquityIssueListingJpaRepository listings,
      EquityIssueService resolver) {
    this.profiles = profiles;
    this.weights = weights;
    this.holdings = holdings;
    this.issues = issues;
    this.listings = listings;
    this.resolver = resolver;
  }

  boolean hasHoldings(SecuritySectorProfile current) {
    return current != null && current.getCompositionKind() == CompositionKind.HOLDINGS
        && holdings.existsByIdSecuritycurrency(current.getIdSecuritycurrency());
  }

  /** The caller already excluded rejected and protected profiles. Only replacement may change child rows. */
  void publish(SecuritySectorProfile profile, Decision decision, SectorSource source, CompositionAnswer answer,
      LocalDateTime fetched, Distribution distribution, Integer issueId) {
    profile.setFetchedTime(fetched);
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
  }

  private void replaceWeights(Integer id, Map<EconomicSector, Double> distribution) {
    double sum = distribution.values().stream().mapToDouble(Double::doubleValue).sum();
    if (!Double.isFinite(sum) || Math.abs(sum - 1.0) > 1e-9) {
      throw new IllegalArgumentException("Sector weights must sum to one");
    }
    Map<EconomicSector, SecuritySectorWeight> old = weights.findByIdSecuritycurrency(id).stream()
        .collect(Collectors.toMap(SecuritySectorWeight::getSector, Function.identity()));
    distribution.forEach((sector, value) -> {
      SecuritySectorWeight row = old.remove(sector);
      if (row == null) {
        row = new SecuritySectorWeight();
        row.setIdSecuritycurrency(id);
        row.setSector(sector);
        row.setWeight(value);
        weights.save(row);
      } else {
        row.setWeight(value);
      }
    });
    weights.deleteAll(old.values());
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
    List<FundHolding> rows = holdings.findByIdSecuritycurrency(profile.getIdSecuritycurrency());
    List<Integer> ids = rows.stream().map(FundHolding::getIdEquityIssue).toList();
    Map<Integer, String> keys = new HashMap<>();
    Map<Integer, EconomicSector> sectors = new HashMap<>();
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
    return SectorCalculator.recalculate(profile, positions, sectors);
  }
}
