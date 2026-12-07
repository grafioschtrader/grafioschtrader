package grafioschtrader.service;

import java.util.Map;
import java.util.Set;

import grafioschtrader.algo.strategy.model.exposure.ExposureRegime;

/**
 * How exposure signals shape a rebalancing plan.
 *
 * @param scale    effective fraction of the strategic weight of a leaf, by security id
 * @param frozen   leaves held unchanged; they take no part in the plan and get a hold line
 * @param excluded leaves taken out of their class because a line of their own moves them; no hold line
 * @param live     regimes portfolio monitoring decided, by security id. The plan turns them into signal lines, scales
 *                 and frozen leaves itself, because only it knows the equity and the exposure of the day.
 */
public record ExposureScales(Map<Integer, Double> scale, Set<Integer> frozen, Set<Integer> excluded,
    Map<Integer, ExposureRegime> live) {
  public static final ExposureScales NONE = new ExposureScales(Map.of(), Set.of());

  public ExposureScales {
    scale = Map.copyOf(scale);
    frozen = Set.copyOf(frozen);
    excluded = Set.copyOf(excluded);
    live = Map.copyOf(live);
  }

  public ExposureScales(Map<Integer, Double> scale, Set<Integer> frozen) {
    this(scale, frozen, Set.of(), Map.of());
  }

  /** Regimes of the monitored hierarchy, for the live plan. */
  public static ExposureScales live(Map<Integer, ExposureRegime> regimes) {
    return new ExposureScales(Map.of(), Set.of(), Set.of(), regimes);
  }

  /** Whether the leaf of this security takes no part in the allocation of its class. */
  boolean removes(Integer idSecurity) {
    return frozen.contains(idSecurity) || excluded.contains(idSecurity);
  }
}
