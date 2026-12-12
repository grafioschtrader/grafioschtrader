package grafioschtrader.connector.sector;

import java.util.List;

/** Sector weights of the stated basis and, when available, the allocation of the whole fund by asset class. */
public record AggregatedContent(List<RawSectorWeight> sectors, AssetSplit assetSplit) implements CompositionContent {

  public AggregatedContent {
    sectors = List.copyOf(sectors);
  }
}
