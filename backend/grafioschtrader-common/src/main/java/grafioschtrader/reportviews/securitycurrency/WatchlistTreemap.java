package grafioschtrader.reportviews.securitycurrency;

import java.util.List;

import grafioschtrader.types.WatchlistTreemapPeriod;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Market map of a watchlist: the area of a tile is the market capitalisation of a stock in the main currency of the
 * tenant, its colour the price change over the period. Built by the backend as a flat node list; the client only maps
 * it to a Plotly treemap trace.
 */
@Schema(description = "Market map of the stocks of a watchlist, as a flat node list")
public record WatchlistTreemap(@Schema(description = "Period of every price change") WatchlistTreemapPeriod period,
    @Schema(description = "Main currency of the tenant, the currency of every area") String mainCurrency,
    @Schema(description = "Number of instruments of the watchlist that are no active direct stocks") int notApplicableCount,
    @Schema(description = "Nodes grouped by asset class, root first. Empty when no stock can be drawn.") List<WatchlistTreemapNode> nodes,
    @Schema(description = "Stocks that cannot be drawn") List<WatchlistTreemapExcluded> excluded,
    @Schema(description = "Alternative grouping of the same stocks, empty when sector classification is disabled") List<SectorBranch> sectorGroups) {

  /** References the existing stock nodes so that prices and logo metadata travel only once. */
  @Schema(description = "One sector and its stocks in descending order of market capitalisation")
  public record SectorBranch(@Schema(description = "Sector node with the sector totals") WatchlistTreemapNode group,
      @Schema(description = "Ids of the stock nodes in this sector") List<String> stockIds) {
  }
}
