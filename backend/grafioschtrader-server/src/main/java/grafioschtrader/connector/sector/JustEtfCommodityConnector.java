package grafioschtrader.connector.sector;

import java.io.IOException;
import java.time.Duration;

import org.jsoup.Jsoup;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import grafioschtrader.connector.sector.IssuerCompositionConnector.Rejection;
import grafioschtrader.entities.Security;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;

/** Reads the English investment focus from a verified justETF profile. */
@Component
public class JustEtfCommodityConnector extends CommodityClassificationConnector {
  public JustEtfCommodityConnector(SectorSources sources,
      @Value("${gt.sector.file.max.bytes:20971520}") long maxBytes) {
    super(sources, SectorSource.JUST_ETF, maxBytes, Duration.ofSeconds(1));
  }

  @Override
  CompositionAnswer lookup(Security fund, String isin) throws IOException, InterruptedException, Rejection {
    return parse(download("https://www.justetf.com/en/etf-profile.html?isin=" + isin, "en-US,en;q=0.9"), isin);
  }

  static CompositionAnswer parse(String html, String isin) throws Rejection {
    var page = Jsoup.parse(html);
    var header = page.selectFirst("[data-testid=etf-profile-header_isin-value]");
    if (header == null || !header.text().contains(isin)) {
      throw new Rejection(SectorOutcome.NOT_FOUND, "No matching justETF profile");
    }
    var focus = page.selectFirst("[data-testid=tl_etf-basics_value_investment-focus]");
    if (focus == null) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing justETF investment focus");
    }
    String label = focus.text().replaceFirst("\\s*\\([A-Z]{3}\\s+Hedged\\)$", "").replaceFirst(",\\s*World$", "");
    return single(label, Replication.UNKNOWN);
  }
}
