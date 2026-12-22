package grafioschtrader.service;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafiosch.BaseConstants;
import grafiosch.common.ClientClock;
import grafioschtrader.algo.strategy.model.AlgoStrategyImplementationType;
import grafioschtrader.algo.strategy.model.alerts.AlertConfigAdapter;
import grafioschtrader.algo.strategy.model.rebalacing.RebalancingTop;
import grafioschtrader.dto.AlgoHierarchyDto;
import grafioschtrader.entities.AlgoAssetclass;
import grafioschtrader.entities.AlgoSecurity;
import grafioschtrader.entities.AlgoStrategy;
import grafioschtrader.entities.AlgoTop;
import grafioschtrader.entities.AlgoTopAssetSecurity;
import grafioschtrader.entities.HoldSecurityaccountSecurity;
import grafioschtrader.repository.AlgoAssetclassJpaRepository;
import grafioschtrader.repository.AlgoStrategyJpaRepository;
import grafioschtrader.repository.AlgoTopJpaRepository;
import grafioschtrader.repository.HoldSecurityaccountSecurityJpaRepository;

/** Loads the overview and decides all allocation and instrument warnings for the client. */
@Service
public class AlgoHierarchyViewService {
  private final AlgoTopJpaRepository tops;
  private final AlgoAssetclassJpaRepository assetclasses;
  private final AlgoTopReadinessService readinessService;

  @org.springframework.beans.factory.annotation.Autowired
  private AlgoMonitoringService monitoring;

  @org.springframework.beans.factory.annotation.Autowired
  private HoldSecurityaccountSecurityJpaRepository holdSecurityaccountSecurityJpaRepository;

  @org.springframework.beans.factory.annotation.Autowired
  private AlgoStrategyJpaRepository strategies;

  /** Uses tenant-scoped repositories so simulation viewers read only their home tenant's hierarchy. */
  public AlgoHierarchyViewService(AlgoTopJpaRepository tops, AlgoAssetclassJpaRepository assetclasses,
      AlgoTopReadinessService readinessService) {
    this.tops = tops;
    this.assetclasses = assetclasses;
    this.readinessService = readinessService;
  }

  /**
   * Returns the hierarchy, totals and warning fields in a single response after checking ownership. The red markers are
   * the findings of the readiness check, so that the tree and the refusal of a replay can never disagree.
   */
  @Transactional(readOnly = true)
  public AlgoHierarchyDto getHierarchy(Integer idTenant, Integer idAlgoTop) {
    AlgoTop top = tops.findByIdTenantAndIdAlgoAssetclassSecurity(idTenant, idAlgoTop);
    if (top == null) {
      throw new SecurityException(BaseConstants.CLIENT_SECURITY_BREACH);
    }
    List<AlgoAssetclass> children = assetclasses.findByIdTenantAndIdAlgoAssetclassParent(idTenant, idAlgoTop);
    top.addedPercentage = (float) children.stream().mapToDouble(AlgoHierarchyViewService::percentage).sum();
    top.readiness = readinessService.check(top, children, AlgoTopReadinessService.currentLocale());
    Map<Integer, Set<String>> invalidFields = new HashMap<>();
    top.readiness.issues().stream().filter(issue -> issue.field() != null && issue.idNode() != null)
        .forEach(issue -> invalidFields.computeIfAbsent(issue.idNode(), _ -> new HashSet<>()).add(issue.field()));
    Map<Integer, Set<String>> warningFields = new HashMap<>();
    LocalDate today = LocalDate.now();
    children.forEach(assetclass -> markExpired(assetclass, today, warningFields));
    resolveRanges(top, children);
    boolean assigned = monitoring.isAssigned(idTenant, idAlgoTop);
    if (assigned) {
      setHoldings(idTenant, children);
    }
    return new AlgoHierarchyDto(top, children, invalidFields, warningFields, assigned,
        monitoring.canEdit(idTenant, idAlgoTop));
  }

  /**
   * Shows next to each instrument of the monitored hierarchy how many units the tenant holds today, so that its target
   * weighting can be read against the actual portfolio. The units of all securities accounts are summed; a margin
   * position counts with its nominal units.
   */
  private void setHoldings(Integer idTenant, List<AlgoAssetclass> children) {
    Map<Integer, Double> unitsBySecurity = holdSecurityaccountSecurityJpaRepository
        .findOpenPositionsAtDate(idTenant, ClientClock.today()).stream()
        .collect(Collectors.groupingBy(hold -> hold.getHssk().getIdSecuritycurrency(),
            Collectors.summingDouble(HoldSecurityaccountSecurity::getHodlings)));
    for (AlgoAssetclass assetclass : children) {
      if (assetclass.getAlgoSecurityList() != null) {
        for (AlgoSecurity member : assetclass.getAlgoSecurityList()) {
          if (member.getSecurity() != null) {
            Double units = unitsBySecurity.get(member.getSecurity().getIdSecuritycurrency());
            member.holdings = units == null || units == 0 ? null : units;
          }
        }
      }
    }
  }

  /** An instrument whose trading already ended is highlighted in yellow; it does not make the strategy unusable. */
  private void markExpired(AlgoAssetclass assetclass, LocalDate today, Map<Integer, Set<String>> warningFields) {
    if (assetclass.getAlgoSecurityList() == null) {
      return;
    }
    for (AlgoSecurity member : assetclass.getAlgoSecurityList()) {
      if (member.getSecurity() != null && member.getSecurity().getActiveToDate() != null
          && member.getSecurity().getActiveToDate().isBefore(today)) {
        warningFields.computeIfAbsent(member.getId(), _ -> new HashSet<>()).add("security.activeToDate");
      }
    }
  }

  /**
   * Attaches to every node the allocation range the rebalancing works with, so the tree can show a derived limit next
   * to an explicit one. The client cannot derive it itself: it needs the class tolerance, the security band, whether an
   * entry strategy owns the class and whether an exposure signal controls the leaf. Without a readable rebalancing
   * configuration a derived strategic limit stays empty.
   */
  private void resolveRanges(AlgoTop top, List<AlgoAssetclass> children) {
    Set<Integer> nodeIds = new HashSet<>(Set.of(top.getId()));
    children.forEach(bucket -> {
      nodeIds.add(bucket.getId());
      members(bucket).forEach(member -> nodeIds.add(member.getId()));
    });
    Map<Integer, List<AlgoStrategy>> byNode = strategies
        .findByIdTenantAndIdAlgoAssetclassSecurityInOrderByIdAlgoRuleStrategy(top.getIdTenant(), nodeIds).stream()
        .collect(Collectors.groupingBy(AlgoStrategy::getIdAlgoAssetclassSecurity));
    RebalancingTop config = rebalancingConfig(byNode.getOrDefault(top.getId(), List.of()));
    attach(top, AlgoAllocationRange.top(top), AlgoAllocationRange.Role.STRATEGIC);
    Map<Integer, List<AlgoSecurity>> membersByBucket = new HashMap<>();
    children.forEach(bucket -> membersByBucket.put(bucket.getId(), members(bucket)));
    Set<Integer> controlled = AlgoExposureScopeResolver.controlledLeaves(top.getId(), membersByBucket, byNode);
    for (AlgoAssetclass bucket : children) {
      boolean owned = isEntry(byNode, bucket.getId())
          || members(bucket).stream().anyMatch(member -> isEntry(byNode, member.getId()));
      AlgoAllocationRange.Role role = owned ? AlgoAllocationRange.Role.OWNED : AlgoAllocationRange.Role.STRATEGIC;
      boolean derivable = owned || config != null;
      double threshold = config == null || config.getThresholdPercentage() == null ? 0
          : config.getThresholdPercentage();
      attach(bucket, derivable ? AlgoAllocationRange.classRange(bucket, percentage(bucket), 1, owned, threshold) : null,
          role);
      double band = bucket.getSecurityDeviationPercentage() != null ? bucket.getSecurityDeviationPercentage()
          : config == null || config.getSecurityDeviationPercentage() == null ? 0
              : config.getSecurityDeviationPercentage();
      for (AlgoSecurity member : members(bucket)) {
        if (member.getPercentage() != null && controlled.contains(member.getId())) {
          attach(member, AlgoAllocationRange.signalLeafRange(member), AlgoAllocationRange.Role.SIGNAL);
        } else if (member.getPercentage() != null) {
          var range = derivable ? AlgoAllocationRange.leafRange(member, percentage(member), 1, owned, band) : null;
          attach(member, range == null || owned ? range : clampedLeaf(range), role);
        }
      }
    }
  }

  /** A strategic leaf shows the capacity the allocator works with: never below 0 or above 100, nothing at weight 0. */
  private static AlgoAllocationRange.Range clampedLeaf(AlgoAllocationRange.Range range) {
    double lower = Math.max(0, range.lower());
    double upper = range.target() == 0 ? 0 : Math.min(100, range.upper());
    return new AlgoAllocationRange.Range(range.target(), range.target() - lower, upper - range.target(),
        range.lowerExplicit(), range.upperExplicit());
  }

  private static void attach(AlgoTopAssetSecurity node, AlgoAllocationRange.Range range,
      AlgoAllocationRange.Role role) {
    boolean lowerExplicit = node.getLowerPercentage() != null;
    boolean upperExplicit = node.getUpperPercentage() != null;
    node.setResolvedRange(new AlgoTopAssetSecurity.ResolvedRange(
        lowerExplicit ? node.getLowerPercentage() : range == null ? null : range.lower(),
        upperExplicit ? node.getUpperPercentage() : range == null ? null : range.upper(), lowerExplicit, upperExplicit,
        role.name()));
  }

  private static RebalancingTop rebalancingConfig(List<AlgoStrategy> topStrategies) {
    return topStrategies.stream()
        .filter(s -> s.getAlgoStrategyImplementations() == AlgoStrategyImplementationType.AS_HOLDING_TOP_REBALANCING)
        .findFirst().map(s -> {
          try {
            return AlertConfigAdapter.read(s, RebalancingTop.class);
          } catch (RuntimeException e) {
            return null;
          }
        }).orElse(null);
  }

  private static boolean isEntry(Map<Integer, List<AlgoStrategy>> byNode, Integer idNode) {
    return byNode.getOrDefault(idNode, List.of()).stream()
        .anyMatch(s -> AlgoAllocationRange.isEntryStrategy(s.getAlgoStrategyImplementations()));
  }

  private static List<AlgoSecurity> members(AlgoAssetclass bucket) {
    return bucket.getAlgoSecurityList() == null ? List.of() : bucket.getAlgoSecurityList();
  }

  private static double percentage(AlgoTopAssetSecurity node) {
    return node.getPercentage() == null ? 0 : node.getPercentage();
  }
}
