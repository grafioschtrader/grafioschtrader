package grafioschtrader.connector.sector;

import java.io.IOException;
import java.time.Duration;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import grafioschtrader.connector.fundamental.FundamentalFeedSupport;
import grafioschtrader.connector.sector.IssuerCompositionConnector.Rejection;
import grafioschtrader.entities.Security;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import tools.jackson.databind.JsonNode;

/** Resolves a SIX listing and reads the underlying of the verified commodity share class. */
@Component
public class SixCommodityConnector extends CommodityClassificationConnector {
  private static final String BASE = "https://www.six-group.com/";
  private static final String MOVIE = BASE + "itf/fqs/delayed/movie.json?select=ISIN,ValorId,ProductLine&where=ISIN=";
  private static final Pattern VALOR = Pattern.compile("[A-Z]{2}[A-Z0-9]{9}[0-9][A-Za-z]{3}\\d");

  public SixCommodityConnector(SectorSources sources, @Value("${gt.sector.file.max.bytes:20971520}") long maxBytes) {
    super(sources, SectorSource.SIX, maxBytes, Duration.ofSeconds(1));
  }

  @Override
  CompositionAnswer lookup(Security fund, String isin) throws IOException, InterruptedException, Rejection {
    String valor = fund.getUrlHistoryExtend();
    if (!"gt.datafeed.six".equals(fund.getIdConnectorHistory()) || !validValor(valor, isin)) {
      valor = valorId(download(MOVIE + isin, null), isin);
      Thread.sleep(getPause());
    }
    return parse(download(BASE + "sheldon/fund_details/v2/" + valor + "/fund/info.json", null), isin);
  }

  private static boolean validValor(String value, String isin) {
    return value != null && value.startsWith(isin) && VALOR.matcher(value).matches();
  }

  /** FQS returns positional columns in the order requested by MOVIE. Prefer a fund listing. */
  static String valorId(String body, String isin) throws Rejection {
    JsonNode root = FundamentalFeedSupport.parse(body);
    if (root == null || !root.path("rowData").isArray()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing SIX listings");
    }
    String first = null;
    for (JsonNode row : root.path("rowData")) {
      String valor = row.path(1).asString(null);
      if (isin.equals(row.path(0).asString(null)) && validValor(valor, isin)) {
        if ("ET".equals(row.path(2).asString(null))) {
          return valor;
        }
        if (first == null) {
          first = valor;
        }
      }
    }
    if (first == null) {
      throw new Rejection(SectorOutcome.NOT_FOUND, "No SIX listing for the ISIN");
    }
    return first;
  }

  static CompositionAnswer parse(String body, String isin) throws Rejection {
    JsonNode root = FundamentalFeedSupport.parse(body);
    if (root == null || !root.path("itemList").isArray()) {
      throw new Rejection(SectorOutcome.STRUCTURE_CHANGED, "Missing SIX fund list");
    }
    JsonNode item = root.at("/itemList/0");
    JsonNode general = item.path("general");
    if (!isin.equals(general.path("isin").asString(null))
        || !"Commodities".equalsIgnoreCase(general.path("assetClass").asString(null))) {
      throw new Rejection(SectorOutcome.NOT_FOUND, "No matching SIX commodity fund");
    }
    Replication replication = switch (general.path("replicationMethod").asString("")) {
    case "Physical" -> Replication.PHYSICAL;
    case "Synthetic" -> Replication.SYNTHETIC;
    default -> Replication.UNKNOWN;
    };
    return single(item.path("underlying").asString(null), replication);
  }
}
