package grafioschtrader.service;

import java.util.Map;
import java.util.Set;

/** Effective fractions of strategic leaf targets; frozen leaves take no part in the current plan. */
public record ExposureScales(Map<Integer, Double> scale, Set<Integer> frozen) {
  public static final ExposureScales NONE = new ExposureScales(Map.of(), Set.of());

  public ExposureScales {
    scale = Map.copyOf(scale);
    frozen = Set.copyOf(frozen);
  }
}
