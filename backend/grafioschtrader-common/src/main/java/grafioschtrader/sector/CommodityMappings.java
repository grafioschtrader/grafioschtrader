package grafioschtrader.sector;

import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import grafioschtrader.types.CommodityGroup;
import grafioschtrader.types.CommodityType;

/**
 * Source-specific commodity provider mappings and shared normalisation rules for {@code provider_value_map}.
 *
 * @param groups normalised provider key to {@link CommodityGroup}
 * @param types  normalised provider key to concrete {@link CommodityType}
 */
public record CommodityMappings(Map<String, CommodityGroup> groups, Map<String, CommodityType> types) {

  /** Dataset name in {@code provider_value_map} for level-1 commodity groups. */
  public static final String GROUP_DATASET = "commodityGroup";

  /** Dataset name in {@code provider_value_map} for level-2 individual commodity types. */
  public static final String TYPE_DATASET = "commodityType";

  /** Empty lookup table for sources without configured commodity mappings. */
  public static final CommodityMappings EMPTY = new CommodityMappings(Map.of(), Map.of());

  private static final Pattern WHITESPACE = Pattern.compile("\\s+");

  public CommodityMappings {
    groups = groups == null ? Map.of() : Map.copyOf(groups);
    types = types == null ? Map.of() : Map.copyOf(types);
  }

  /** Whether {@code dataset} is one of the two commodity mapping datasets. */
  public static boolean isCommodityDataset(String dataset) {
    return GROUP_DATASET.equals(dataset) || TYPE_DATASET.equals(dataset);
  }

  /**
   * Normalises a commodity provider key identically for seeds, administrator saves, lookups and unmapped diagnostics:
   * trims outer whitespace, collapses internal whitespace runs to a single space and lowercases with
   * {@link Locale#ROOT}.
   *
   * @param raw original provider string
   * @return normalised key, or null when absent or blank
   */
  public static String normalizeKey(String raw) {
    if (raw == null) {
      return null;
    }
    String trimmed = raw.strip();
    if (trimmed.isEmpty()) {
      return null;
    }
    return WHITESPACE.matcher(trimmed).replaceAll(" ").toLowerCase(Locale.ROOT);
  }

  /** Resolves a raw provider key to a commodity group after normalisation. */
  public CommodityGroup group(String raw) {
    String key = normalizeKey(raw);
    return key == null ? null : groups.get(key);
  }

  /** Resolves a raw provider key to a concrete commodity type after normalisation. */
  public CommodityType type(String raw) {
    String key = normalizeKey(raw);
    if (key == null) {
      return null;
    }
    CommodityType matched = types.get(key);
    return matched != null && matched.isConcrete() ? matched : null;
  }
}
