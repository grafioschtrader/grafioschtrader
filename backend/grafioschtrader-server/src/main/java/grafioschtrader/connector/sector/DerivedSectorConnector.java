package grafioschtrader.connector.sector;

import java.time.Duration;
import java.util.List;

import org.springframework.stereotype.Component;

import grafioschtrader.config.FeatureConfig;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.types.AssetclassType;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorOutcome;
import grafioschtrader.types.SectorSource;
import grafioschtrader.types.WeightBasis;
import grafioschtrader.types.WeightUnit;

/** Classifies non-equity categories locally and supplies the real-estate estimate after fund sources fail. */
@Component
public class DerivedSectorConnector implements IFundCompositionConnector {
  private final FeatureConfig features;

  public DerivedSectorConnector(FeatureConfig features) {
    this.features = features;
  }

  @Override
  public SectorSource getSectorSource() {
    return SectorSource.DERIVED;
  }

  @Override
  public List<String> getDatasets() {
    return List.of("category");
  }

  @Override
  public boolean isAvailable() {
    return features.isSector();
  }

  @Override
  public Duration getPause() {
    return Duration.ZERO;
  }

  @Override
  public boolean supports(Security fund, SecuritySectorConfig config) {
    return switch (fund.getAssetClass().getCategoryType()) {
    case MONEY_MARKET, COMMODITIES, CREDIT_DERIVATIVE, REAL_ESTATE -> true;
    default -> false;
    };
  }

  @Override
  public CompositionAnswer load(Security fund, SecuritySectorConfig config) {
    if (fund.getAssetClass().getCategoryType() == AssetclassType.COMMODITIES) {
      return new CompositionAnswer(SectorOutcome.PARTIAL, CommodityContent.single(null), WeightUnit.FRACTION,
          WeightBasis.WHOLE_FUND, true, null, null, Replication.UNKNOWN, null, null, null, 0);
    }
    EconomicSector sector = fund.getAssetClass().getCategoryType() == AssetclassType.REAL_ESTATE
        ? EconomicSector.REAL_ESTATE
        : EconomicSector.NON_EQUITY;
    var content = new AggregatedContent(List.of(new RawSectorWeight("category", sector.name(), 1.0)), null);
    return new CompositionAnswer(SectorOutcome.VALID, content, WeightUnit.FRACTION, WeightBasis.WHOLE_FUND, true, null,
        null, Replication.UNKNOWN, null, null, null, 0);
  }
}
