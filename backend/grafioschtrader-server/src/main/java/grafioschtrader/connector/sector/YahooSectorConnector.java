package grafioschtrader.connector.sector;

import java.time.Duration;
import java.util.Objects;

import org.springframework.stereotype.Component;

import grafioschtrader.connector.fundamental.FundamentalFeedSupport;
import grafioschtrader.connector.fundamental.FundamentalFeedSupport.HttpAnswer;
import grafioschtrader.connector.yahoo.YahooFundamentalConnector;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import tools.jackson.databind.JsonNode;

/** Reads Yahoo's equity classification using the symbol and authentication of the fundamental load. */
@Component
public class YahooSectorConnector implements IEquitySectorConnector {

  private static final String DATASET = "assetProfile";
  private final YahooFundamentalConnector yahoo;
  private final SectorSources sources;

  public YahooSectorConnector(YahooFundamentalConnector yahoo, SectorSources sources) {
    this.yahoo = yahoo;
    this.sources = sources;
  }

  @Override
  public SectorSource getSectorSource() {
    return SectorSource.YAHOO;
  }

  @Override
  public boolean isAvailable() {
    return sources.includes(getSectorSource());
  }

  private String symbol(EquityIssueKey key) {
    if (key.security() != null) {
      return yahoo.symbol(key.security());
    }
    return key.listings().stream().map(l -> FundamentalFeedSupport.derivedYahooSymbol(l.mic(), l.symbol()))
        .filter(Objects::nonNull).findFirst().orElse(null);
  }

  @Override
  public boolean supports(EquityIssueKey key) {
    return symbol(key) != null;
  }

  @Override
  public Duration getPause() {
    return Duration.ofMillis(650);
  }

  @Override
  public ClassificationAnswer classify(EquityIssueKey key) throws Exception {
    String ticker = isAvailable() ? symbol(key) : null;
    if (ticker == null) {
      return SectorResponse.failure(SectorOutcome.SKIPPED, DATASET, "No enabled symbol lookup", 0);
    }
    HttpAnswer response = YahooFundamentalConnector.quoteSummary(ticker, "assetProfile,topHoldings");
    if (response.status() != 200) {
      return SectorResponse.httpFailure(DATASET, response);
    }
    JsonNode root = FundamentalFeedSupport.parse(response.body());
    if (root == null || !root.has("quoteSummary")) {
      return SectorResponse.failure(SectorOutcome.STRUCTURE_CHANGED, DATASET, "Missing quoteSummary", 200);
    }
    JsonNode profile = root.at("/quoteSummary/result/0/assetProfile");
    String sector = FundamentalFeedSupport.text(profile, "/sector");
    String dataset = DATASET;
    if (sector == null) {
      sector = FundamentalFeedSupport.text(profile, "/sectorKey");
      dataset = "sectorKey";
    }
    return new ClassificationAnswer(sector == null ? SectorOutcome.NOT_FOUND : SectorOutcome.VALID, dataset, sector,
        null, EquityIdentifiers.countryCode(FundamentalFeedSupport.text(profile, "/country")), null, null, 200);
  }
}
