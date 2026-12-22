package grafioschtrader.connector.sector;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

import grafioschtrader.connector.fundamental.FundamentalFeedSupport;
import grafioschtrader.connector.yahoo.YahooFundamentalConnector;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorMatchMethod;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;
import tools.jackson.databind.JsonNode;

/** Reads the sector allocation of the equity sleeve and the allocation of the whole fund independently. */
@Component
public class YahooCompositionConnector implements IFundCompositionConnector {
  private static final String DATASET = "sectorWeightings";
  private final YahooFundamentalConnector yahoo;
  private final SectorSources sources;

  public YahooCompositionConnector(YahooFundamentalConnector yahoo, SectorSources sources) {
    this.yahoo = yahoo;
    this.sources = sources;
  }

  @Override
  public SectorSource getSectorSource() {
    return SectorSource.YAHOO;
  }

  @Override
  public List<String> getDatasets() {
    return List.of(DATASET);
  }

  @Override
  public boolean isAvailable() {
    return sources.includes(getSectorSource());
  }

  @Override
  public boolean supports(Security fund, SecuritySectorConfig config) {
    return fund.getIdTenantPrivate() == null && !IFundCompositionConnector.isCommodity(fund)
        && yahoo.symbol(fund) != null;
  }

  @Override
  public Duration getPause() {
    return Duration.ofMillis(650);
  }

  @Override
  public CompositionAnswer load(Security fund, SecuritySectorConfig config) throws Exception {
    if (!isAvailable() || !supports(fund, config)) {
      return SectorResponse.fundFailure(SectorOutcome.SKIPPED, "No enabled symbol lookup", 0);
    }
    var response = YahooFundamentalConnector.quoteSummary(yahoo.symbol(fund), "assetProfile,topHoldings");
    if (response.status() != 200) {
      return SectorResponse.fundHttpFailure(response.status());
    }
    return parse(response.body());
  }

  /** A zero stock allocation needs no equity sector list, even for a fully invested bond fund. */
  static CompositionAnswer parse(String body) {
    JsonNode root = FundamentalFeedSupport.parse(body);
    if (root == null || !root.has("quoteSummary")) {
      return SectorResponse.fundFailure(SectorOutcome.STRUCTURE_CHANGED, "Missing quoteSummary", 200);
    }
    JsonNode top = root.at("/quoteSummary/result/0/topHoldings");
    if (top.isMissingNode() || top.isNull()) {
      return SectorResponse.fundFailure(SectorOutcome.NOT_FOUND, "Missing topHoldings", 200);
    }
    JsonNode rows = top.path(DATASET);
    AssetSplit assets = split(top);
    boolean noStocks = assets.stock() != null && assets.stock() == 0.0;
    if (!rows.isArray() && !(noStocks && (rows.isMissingNode() || rows.isNull()))) {
      return SectorResponse.fundFailure(SectorOutcome.STRUCTURE_CHANGED, "Missing sectorWeightings", 200);
    }
    List<RawSectorWeight> weights = new ArrayList<>();
    for (JsonNode row : rows) {
      if (!row.isObject() || row.isEmpty()) {
        return SectorResponse.fundFailure(SectorOutcome.STRUCTURE_CHANGED, "Invalid sector row", 200);
      }
      for (var field : row.properties()) {
        Double value = fraction(field.getValue());
        if (value == null) {
          return SectorResponse.fundFailure(SectorOutcome.STRUCTURE_CHANGED, "Invalid sector weight", 200);
        }
        weights.add(new RawSectorWeight(DATASET, field.getKey(), value));
      }
    }
    return new CompositionAnswer(SectorOutcome.VALID, new AggregatedContent(weights, assets), WeightUnit.FRACTION,
        WeightBasis.EQUITY_SLEEVE, true, null, null, Replication.UNKNOWN, SectorMatchMethod.SYMBOL, null, null, 200);
  }

  private static Double fraction(JsonNode node) {
    return FundamentalFeedSupport.number(node, node.isObject() ? "/raw" : "");
  }

  private static AssetSplit split(JsonNode top) {
    Double stock = fraction(top.path("stockPosition"));
    Double bond = fraction(top.path("bondPosition"));
    Double cash = fraction(top.path("cashPosition"));
    Double other = fraction(top.path("otherPosition"));
    Double preferred = fraction(top.path("preferredPosition"));
    Double convertible = fraction(top.path("convertiblePosition"));
    boolean complete = stock != null && bond != null && cash != null && other != null && preferred != null
        && convertible != null;
    return new AssetSplit(stock, bond, cash, other, preferred, convertible, complete);
  }
}
