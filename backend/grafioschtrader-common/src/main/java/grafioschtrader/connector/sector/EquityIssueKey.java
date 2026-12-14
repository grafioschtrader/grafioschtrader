package grafioschtrader.connector.sector;

import java.util.List;

import grafioschtrader.entities.Security;

/**
 * Public identifiers available to a classification source. A constituent may have no tradable GT security. Listings are
 * unblocked and ordered by MIC and symbol for a reproducible choice of listing.
 */
public record EquityIssueKey(String isin, List<Listing> listings, Security security) {

  public EquityIssueKey {
    listings = List.copyOf(listings);
  }

  /** The full symbol includes the share class and is part of the stable issue key. */
  public record Listing(String mic, String symbol) {
    public String key() {
      return mic + ":" + symbol;
    }
  }
}
