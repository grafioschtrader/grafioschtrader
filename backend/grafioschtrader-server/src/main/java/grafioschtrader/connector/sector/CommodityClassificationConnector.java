package grafioschtrader.connector.sector;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;

import grafioschtrader.connector.sector.IssuerCompositionConnector.Rejection;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorMatchMethod;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;

/** Shared lookup and response rules for undated commodity labels published by exchanges and fund directories. */
abstract class CommodityClassificationConnector implements IFundCompositionConnector {
  private final SectorSources sources;
  private final SectorSource source;
  private final long maxBytes;
  private final Duration pause;

  CommodityClassificationConnector(SectorSources sources, SectorSource source, long maxBytes, Duration pause) {
    this.sources = sources;
    this.source = source;
    this.maxBytes = maxBytes;
    this.pause = pause;
  }

  @Override
  public SectorSource getSectorSource() {
    return source;
  }

  @Override
  public List<String> getDatasets() {
    return List.of("commodity");
  }

  @Override
  public boolean isAvailable() {
    return sources.includes(source);
  }

  @Override
  public Duration getPause() {
    return pause;
  }

  @Override
  public boolean supports(Security fund, SecuritySectorConfig config) {
    if (!IFundCompositionConnector.publicCommodityFund(fund)) {
      return false;
    }
    String isin = EquityIdentifiers.validIsin(fund.getIsin());
    return isin != null && (source == SectorSource.SIX || !isin.startsWith("US"));
  }

  @Override
  public boolean supports(Security fund, SecuritySectorConfig config, String dataset) {
    return "commodity".equals(dataset) && supports(fund, config);
  }

  @Override
  public CompositionAnswer load(Security fund, SecuritySectorConfig config) throws IOException, InterruptedException {
    return load(fund, config, "commodity");
  }

  @Override
  public CompositionAnswer load(Security fund, SecuritySectorConfig config, String dataset)
      throws IOException, InterruptedException {
    if (!isAvailable() || !supports(fund, config, dataset)) {
      return SectorResponse.fundFailure(SectorOutcome.SKIPPED, "No enabled commodity lookup", 0);
    }
    try {
      return lookup(fund, EquityIdentifiers.validIsin(fund.getIsin()));
    } catch (Rejection rejection) {
      return rejection.answer().withMatchMethod(SectorMatchMethod.ISIN);
    }
  }

  abstract CompositionAnswer lookup(Security fund, String isin) throws IOException, InterruptedException, Rejection;

  String download(String url, String language) throws IOException, InterruptedException, Rejection {
    var answer = IssuerDownload.metadata(url, language == null ? "application/json" : "text/html", language, maxBytes,
        pause);
    return new String(IssuerCompositionConnector.accept(answer), StandardCharsets.UTF_8);
  }

  /** Keep even a broad index label intact until the administrator's mappings have been applied. */
  static CompositionAnswer single(String label, Replication replication) {
    if (label == null || label.isBlank()) {
      return new CompositionAnswer(SectorOutcome.INSUFFICIENT, null, null, null, false, null, null, replication,
          SectorMatchMethod.ISIN, null, "Missing commodity classification", 200);
    }
    return new CompositionAnswer(SectorOutcome.VALID, CommodityContent.single(label), WeightUnit.FRACTION,
        WeightBasis.WHOLE_FUND, true, null, null, replication, SectorMatchMethod.ISIN, null, null, 200);
  }
}
