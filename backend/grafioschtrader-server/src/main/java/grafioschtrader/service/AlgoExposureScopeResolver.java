package grafioschtrader.service;

import java.util.*;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import grafioschtrader.algo.strategy.model.AlgoStrategyImplementationType;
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
        .filter(s -> s.isActivatable()
            && s.getAlgoStrategyImplementations() == AlgoStrategyImplementationType.AS_EXPOSURE_SIGNAL)
        .map(s -> new Scope(s, List.copyOf(byNode.get(s.getIdAlgoAssetclassSecurity())))).toList();
  }
}
