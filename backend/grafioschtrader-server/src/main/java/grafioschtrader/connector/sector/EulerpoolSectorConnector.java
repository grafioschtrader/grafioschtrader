package grafioschtrader.connector.sector;

import java.time.Duration;

import org.springframework.stereotype.Component;

import grafioschtrader.connector.fundamental.FundamentalFeedSupport;
import grafioschtrader.connector.fundamental.FundamentalFeedSupport.HttpAnswer;
import grafioschtrader.connector.instrument.eulerpool.EulerpoolFeedConnector;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import tools.jackson.databind.JsonNode;

/** Reads the equity profile by ISIN using the same optional key and rate limiter as the price connector. */
@Component
public class EulerpoolSectorConnector implements IEquitySectorConnector {

  private static final String DATASET = "sector";
  private final EulerpoolFeedConnector feed;
  private final SectorSources sources;

  public EulerpoolSectorConnector(EulerpoolFeedConnector feed, SectorSources sources) {
    this.feed = feed;
    this.sources = sources;
  }

  @Override
  public SectorSource getSectorSource() {
    return SectorSource.EULERPOOL;
  }

  @Override
  public boolean isAvailable() {
    return sources.includes(getSectorSource());
  }

  @Override
  public boolean supports(EquityIssueKey key) {
    return key.isin() != null;
  }

  @Override
  public Duration getPause() {
    return Duration.ofMillis(650);
  }

  @Override
  public boolean stopsSource(ClassificationAnswer answer) {
    return feed.isActivated() && IEquitySectorConnector.super.stopsSource(answer);
  }

  @Override
  public ClassificationAnswer classify(EquityIssueKey key) throws Exception {
    if (!isAvailable() || !supports(key)) {
      return SectorResponse.failure(SectorOutcome.SKIPPED, DATASET, "No enabled ISIN lookup", 0);
    }
    HttpAnswer response = feed.loadEquityProfile(key.isin());
    if (response.status() != 200) {
      return SectorResponse.httpFailure(DATASET, response);
    }
    JsonNode root = FundamentalFeedSupport.parse(response.body());
    if (root == null || !root.has("isin")) {
      return SectorResponse.failure(SectorOutcome.STRUCTURE_CHANGED, DATASET, "Missing profile ISIN", 200);
    }
    if (!key.isin().equals(FundamentalFeedSupport.text(root, "/isin"))) {
      return SectorResponse.failure(SectorOutcome.INVALID, DATASET, "Different profile ISIN", 200);
    }
    String sector = FundamentalFeedSupport.text(root, "/sector");
    return new ClassificationAnswer(sector == null ? SectorOutcome.NOT_FOUND : SectorOutcome.VALID, DATASET, sector,
        FundamentalFeedSupport.text(root, "/name"),
        EquityIdentifiers.countryCode(FundamentalFeedSupport.text(root, "/country")), null, null, 200);
  }
}
