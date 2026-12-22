package grafioschtrader.connector.sector;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import grafioschtrader.connector.fundamental.FundamentalFeedSupport;
import grafioschtrader.connector.instrument.eulerpool.EulerpoolFeedConnector;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorMatchMethod;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;
import tools.jackson.databind.JsonNode;

/** Requests Eulerpool holdings first. A sector list is a separate attempt and is used only as a fallback. */
@Component
public class EulerpoolCompositionConnector implements IFundCompositionConnector {
  private static final String HOLDINGS = "holdings";
  private static final String SECTORS = "sectors";
  private final EulerpoolFeedConnector feed;
  private final SectorSources sources;

  public EulerpoolCompositionConnector(EulerpoolFeedConnector feed, SectorSources sources) {
    this.feed = feed;
    this.sources = sources;
  }

  @Override
  public SectorSource getSectorSource() {
    return SectorSource.EULERPOOL;
  }

  @Override
  public List<String> getDatasets() {
    return List.of(HOLDINGS, SECTORS);
  }

  @Override
  public boolean isAvailable() {
    return sources.includes(getSectorSource());
  }

  @Override
  public boolean supports(Security fund, SecuritySectorConfig config) {
    return fund.getIdTenantPrivate() == null && !IFundCompositionConnector.isCommodity(fund)
        && EquityIdentifiers.validIsin(fund.getIsin()) != null;
  }

  @Override
  public boolean stopsSource(CompositionAnswer answer) {
    return feed.isActivated() && IFundCompositionConnector.super.stopsSource(answer);
  }

  @Override
  public Duration getPause() {
    return Duration.ofMillis(650);
  }

  @Override
  public CompositionAnswer load(Security fund, SecuritySectorConfig config) throws Exception {
    return load(fund, config, HOLDINGS);
  }

  @Override
  public CompositionAnswer load(Security fund, SecuritySectorConfig config, String dataset) throws Exception {
    if (!isAvailable() || !supports(fund, config)) {
      return SectorResponse.fundFailure(SectorOutcome.SKIPPED, "No enabled fund lookup", 0);
    }
    boolean holdings = HOLDINGS.equals(dataset);
    var response = feed.loadFundData(EquityIdentifiers.validIsin(fund.getIsin()), holdings);
    if (response.status() != 200) {
      return SectorResponse.fundHttpFailure(response.status());
    }
    JsonNode rows = FundamentalFeedSupport.parse(response.body());
    if (rows == null || !rows.isArray()) {
      return SectorResponse.fundFailure(SectorOutcome.STRUCTURE_CHANGED, "Expected an array", 200);
    }
    if (rows.isEmpty()) {
      return SectorResponse.fundFailure(SectorOutcome.NOT_FOUND, "Empty dataset", 200);
    }
    List<RawPosition> positions = new ArrayList<>();
    List<RawSectorWeight> weights = new ArrayList<>();
    for (JsonNode row : rows) {
      Double percentage = FundamentalFeedSupport.number(row, holdings ? "/percent" : "/exposure");
      if (percentage == null || !row.has(holdings ? "isin" : "industry")) {
        return SectorResponse.fundFailure(SectorOutcome.STRUCTURE_CHANGED, "Missing identifier or weight", 200);
      }
      if (holdings) {
        positions.add(new RawPosition(FundamentalFeedSupport.text(row, "/isin"), null,
            FundamentalFeedSupport.text(row, "/symbol"), FundamentalFeedSupport.text(row, "/name"), null,
            FundamentalFeedSupport.text(row, "/assetType"), null, percentage, null));
      } else {
        weights.add(new RawSectorWeight(SECTORS, FundamentalFeedSupport.text(row, "/industry"), percentage));
      }
    }
    CompositionContent content = holdings ? new HoldingsContent(positions) : new AggregatedContent(weights, null);
    // updated_at is the provider's import time. The effective date of the composition remains unknown.
    return new CompositionAnswer(SectorOutcome.VALID, content, WeightUnit.PERCENT, WeightBasis.WHOLE_FUND, true, null,
        null, Replication.UNKNOWN, SectorMatchMethod.ISIN, null, null, 200);
  }
}
