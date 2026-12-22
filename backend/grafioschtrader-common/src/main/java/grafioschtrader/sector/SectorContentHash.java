package grafioschtrader.sector;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import grafioschtrader.sector.SectorCalculation.BondHolding;
import grafioschtrader.sector.SectorCalculation.CommodityKey;
import grafioschtrader.sector.SectorCalculation.CommodityWeight;
import grafioschtrader.sector.SectorCalculation.Holding;
import grafioschtrader.sector.SectorCalculation.Weight;
import grafioschtrader.sector.SectorCalculation.WeightKey;

/** Compares publications by their economic content even when files arrive in a different order. */
public final class SectorContentHash {

  private SectorContentHash() {
  }

  /**
   * Uses length-prefixed issue keys and the exact double representation so a symbol cannot alter the boundaries of the
   * input. The gross weight of an issue is included, since two issues of one sector could otherwise exchange it
   * unnoticed. The weight order follows the stored sleeve and sector values, independently of enum declaration order.
   *
   * @param holdings one net row per issue, identified by ISIN or smallest listing
   * @param weights  published distribution keyed by sleeve and sector
   * @return lowercase hexadecimal SHA-256
   */
  public static String calculate(List<Holding> holdings, Map<WeightKey, Weight> weights) {
    return calculate(holdings, List.of(), weights, Map.of());
  }

  /** Include issuer turnover and offsetting debt positions even when the sector totals are identical. */
  public static String calculate(List<Holding> holdings, List<BondHolding> bonds, Map<WeightKey, Weight> weights) {
    return calculate(holdings, bonds, weights, Map.of());
  }

  /**
   * Includes commodity weights in a dedicated trailing block when present while keeping hashes without commodity
   * weights bit-identical.
   */
  public static String calculate(List<Holding> holdings, List<BondHolding> bonds, Map<WeightKey, Weight> weights,
      Map<CommodityKey, CommodityWeight> commodityWeights) {
    StringBuilder material = new StringBuilder();
    holdings.stream().sorted(Comparator.comparing(Holding::issueKey)).forEach(holding -> {
      String key = holding.issueKey();
      material.append(key.length()).append(':').append(key).append('=').append(holding.weight()).append(':')
          .append(holding.grossWeight()).append('\n');
    });
    bonds.stream().sorted(Comparator.comparing(BondHolding::issuerKey).thenComparing(BondHolding::sleeve))
        .forEach(b -> material.append('B').append(b.issuerKey().length()).append(':').append(b.issuerKey()).append(':')
            .append(b.sleeve().getValue()).append('=').append(b.weight()).append(':').append(b.grossWeight())
            .append(':').append(b.localWeight()).append(':').append(b.knownWeight()).append('\n'));
    material.append('#');
    weights.entrySet().stream()
        .sorted(Comparator.comparingInt((Map.Entry<WeightKey, Weight> e) -> e.getKey().sleeve().getValue())
            .thenComparingInt(e -> e.getKey().sector().getValue()))
        .forEach(entry -> {
          WeightKey key = entry.getKey();
          Weight value = entry.getValue();
          material.append(key.sleeve().getValue()).append(':').append(key.sector().getValue()).append('=')
              .append(value.weight()).append(':').append(value.grossWeight()).append(':')
              .append(value.sectorAssignment().getValue()).append('\n');
        });
    if (commodityWeights != null && !commodityWeights.isEmpty()) {
      material.append("#C");
      commodityWeights.entrySet().stream()
          .sorted(Comparator.comparingInt((Map.Entry<CommodityKey, CommodityWeight> e) -> e.getKey().group().getValue())
              .thenComparingInt(e -> e.getKey().type().getValue()))
          .forEach(entry -> {
            CommodityKey key = entry.getKey();
            CommodityWeight value = entry.getValue();
            material.append(key.group().getValue()).append(':').append(key.type().getValue()).append('=')
                .append(value.weight()).append(':').append(value.grossWeight()).append('\n');
          });
    }
    return sha256(material.toString());
  }

  static String sha256(String material) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required of every Java platform", e);
    }
  }
}
