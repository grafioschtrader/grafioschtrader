package grafioschtrader.connector.sector;

import java.io.IOException;
import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import grafioschtrader.connector.fundamental.FundamentalFeedSupport;
import grafioschtrader.connector.sector.IssuerCompositionConnector.Rejection;
import grafioschtrader.entities.Security;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import tools.jackson.databind.JsonNode;

/** Optional extraETF directory lookup, preferring the individual commodity over its group. */
@Component
public class ExtraEtfCommodityConnector extends CommodityClassificationConnector {
  public ExtraEtfCommodityConnector(SectorSources sources,
      @Value("${gt.sector.file.max.bytes:20971520}") long maxBytes) {
    super(sources, SectorSource.EXTRA_ETF, maxBytes, Duration.ofMillis(1200));
  }

  @Override
  CompositionAnswer lookup(Security fund, String isin) throws IOException, InterruptedException, Rejection {
    return parse(download("https://extraetf.com/api-v2/detail/?isin=" + isin, null), isin);
  }

  static CompositionAnswer parse(String body, String isin) throws Rejection {
    JsonNode root = FundamentalFeedSupport.parse(body);
    if (root == null || !root.path("results").isArray()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing extraETF results");
    }
    JsonNode item = root.at("/results/0");
    if (!isin.equals(item.path("isin").asString(null))) {
      throw new Rejection(SectorOutcome.NOT_FOUND, "No matching extraETF fund");
    }
    JsonNode synthetic = item.path("is_synthetic_replication");
    Replication replication = !synthetic.isBoolean() ? Replication.UNKNOWN
        : synthetic.asBoolean() ? Replication.SYNTHETIC : Replication.PHYSICAL;
    String label = item.path("commodity_type_name").asString(null);
    return single(label == null || label.isBlank() ? item.path("commodity_class_name").asString(null) : label,
        replication);
  }
}
