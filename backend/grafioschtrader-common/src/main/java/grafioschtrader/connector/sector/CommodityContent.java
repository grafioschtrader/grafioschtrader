package grafioschtrader.connector.sector;

import java.util.List;

/** Raw commodity exposure supplied by a commodity connector before provider key mapping and reconciliation. */
public record CommodityContent(CommodityPayloadKind kind, List<RawCommodityWeight> groupWeights,
    List<RawCommodityWeight> typeWeights, List<RawCommodityPosition> futuresPositions) implements CompositionContent {

  public CommodityContent {
    groupWeights = groupWeights == null ? List.of() : List.copyOf(groupWeights);
    typeWeights = typeWeights == null ? List.of() : List.copyOf(typeWeights);
    futuresPositions = futuresPositions == null ? List.of() : List.copyOf(futuresPositions);
  }

  /** Convenience factory for connectors returning a single commodity or group classification label. */
  public static CommodityContent single(String label) {
    return new CommodityContent(CommodityPayloadKind.SINGLE_CLASSIFICATION, List.of(),
        label == null ? List.of() : List.of(new RawCommodityWeight(label, 1.0)), List.of());
  }
}
