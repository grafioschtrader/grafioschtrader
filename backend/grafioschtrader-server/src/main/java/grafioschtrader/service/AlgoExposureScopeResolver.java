package grafioschtrader.service;

import java.util.*;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.entities.*;
import grafioschtrader.repository.*;

/** Resolves signal strategies against hierarchy leaves, independently of the watchlist used by alerts. */
@Service
public class AlgoExposureScopeResolver {
  private final AlgoAssetclassJpaRepository buckets;
  private final AlgoSecurityJpaRepository members;
  private final AlgoStrategyJpaRepository strategies;

  public AlgoExposureScopeResolver(AlgoAssetclassJpaRepository buckets, AlgoSecurityJpaRepository members,
      AlgoStrategyJpaRepository strategies) {
    this.buckets = buckets;
    this.members = members;
    this.strategies = strategies;
  }

  public record Scope(AlgoStrategy strategy, List<AlgoSecurity> leaves) {
  }

  /**
   * The leaves an activatable exposure signal controls: those with a signal on the leaf itself, on its class or on the
   * AlgoTop. Shared by the readiness check, the tree and the rebalancing, so all three agree with {@link #resolve} on
   * which leaves take the signal role.
   *
   * @param idTop            node id of the AlgoTop
   * @param membersByBucket  leaves per class node id
   * @param strategiesByNode strategies per node id of the hierarchy
   * @return node ids of the controlled leaves
   */
  public static Set<Integer> controlledLeaves(Integer idTop, Map<Integer, List<AlgoSecurity>> membersByBucket,
      Map<Integer, List<AlgoStrategy>> strategiesByNode) {
    boolean top = hasSignal(strategiesByNode, idTop);
    Set<Integer> controlled = new HashSet<>();
    membersByBucket.forEach((idBucket, leaves) -> {
      boolean bucket = top || hasSignal(strategiesByNode, idBucket);
      for (AlgoSecurity leaf : leaves)
        if (leaf.getSecurity() != null && (bucket || hasSignal(strategiesByNode, leaf.getIdAlgoAssetclassSecurity())))
          controlled.add(leaf.getIdAlgoAssetclassSecurity());
    });
    return controlled;
  }

  private static boolean hasSignal(Map<Integer, List<AlgoStrategy>> strategiesByNode, Integer idNode) {
    return strategiesByNode.getOrDefault(idNode, List.of()).stream()
        .anyMatch(AlgoAllocationRange::isActiveExposureSignal);
  }

  @Transactional(readOnly = true)
  public List<Scope> resolve(AlgoTop top, AlgoReplayAllocation allocation) {
    Map<Integer, List<AlgoSecurity>> byNode = new LinkedHashMap<>();
    List<AlgoSecurity> all = new ArrayList<>();
    byNode.put(top.getId(), all);
    for (var bucket : buckets.findByIdTenantAndIdAlgoAssetclassParent(top.getIdTenant(), top.getId())) {
      List<AlgoSecurity> leaves = members.findByIdAlgoSecurityParentAndIdTenant(bucket.getId(), top.getIdTenant());
      if (allocation != null)
        leaves = allocation.securities(leaves);
      leaves = leaves.stream().filter(m -> m.getSecurity() != null).toList();
      byNode.put(bucket.getId(), leaves);
      leaves.forEach(leaf -> byNode.put(leaf.getId(), List.of(leaf)));
      all.addAll(leaves);
    }
    return strategies
        .findByIdTenantAndIdAlgoAssetclassSecurityInOrderByIdAlgoRuleStrategy(top.getIdTenant(), byNode.keySet())
        .stream()
        .filter(AlgoAllocationRange::isActiveExposureSignal)
        .map(s -> new Scope(s, List.copyOf(byNode.get(s.getIdAlgoAssetclassSecurity())))).toList();
  }
}
