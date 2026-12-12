package grafioschtrader.sector;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import grafioschtrader.sector.SectorCalculation.Holding;
import grafioschtrader.types.EconomicSector;

/** Compares publications by their economic content even when files arrive in a different order. */
public final class SectorContentHash {

  private SectorContentHash() {
  }

  /**
   * Uses length-prefixed issue keys and the exact double representation so a symbol cannot alter the boundaries of the
   * input. The sector order follows the stored values, independently of enum declaration order.
   *
   * @param holdings one net row per issue, identified by ISIN or smallest listing
   * @param weights  published distribution
   * @return lowercase hexadecimal SHA-256
   */
  public static String calculate(List<Holding> holdings, Map<EconomicSector, Double> weights) {
    StringBuilder material = new StringBuilder();
    holdings.stream().sorted(Comparator.comparing(Holding::issueKey)).forEach(holding -> {
      String key = holding.issueKey();
      material.append(key.length()).append(':').append(key).append('=').append(holding.weight()).append('\n');
    });
    material.append('#');
    weights.keySet().stream().sorted(Comparator.comparingInt(EconomicSector::getValue))
        .forEach(sector -> material.append(sector.getValue()).append('=').append(weights.get(sector)).append('\n'));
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
