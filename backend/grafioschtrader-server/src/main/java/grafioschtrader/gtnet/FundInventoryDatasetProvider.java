package grafioschtrader.gtnet;

import java.util.List;

import org.springframework.stereotype.Component;

import grafiosch.gnet.dataset.GNetDataset;
import grafiosch.gnet.dataset.GNetDatasetAnswer;
import grafiosch.gnet.dataset.IGNetDatasetProvider;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.gtnet.SharedFundCompositions.Shared;
import grafioschtrader.gtnet.model.FundInventoryDatasetV1;
import grafioschtrader.gtnet.model.FundInventoryDatasetV1.Answer;
import grafioschtrader.gtnet.model.FundInventoryDatasetV1.Offer;
import grafioschtrader.gtnet.model.FundInventoryDatasetV1.Query;

/** Tells peers of which public funds this installation has a composition it may pass on. */
@Component
public class FundInventoryDatasetProvider implements IGNetDatasetProvider<Query, Answer> {

  private final FeatureConfig features;
  private final SharedFundCompositions compositions;

  public FundInventoryDatasetProvider(FeatureConfig features, SharedFundCompositions compositions) {
    this.features = features;
    this.compositions = compositions;
  }

  @Override
  public GNetDataset<Query, Answer> dataset() {
    return FundInventoryDatasetV1.DATASET;
  }

  @Override
  public boolean isAvailable() {
    return features.isSector();
  }

  @Override
  public int entryCount(Query query) {
    return query.isins().size();
  }

  @Override
  public GNetDatasetAnswer<Answer> answer(Query query) {
    List<Offer> offers = compositions.find(query.isins()).values().stream().map(Shared::offer).toList();
    return new GNetDatasetAnswer<>(new Answer(offers), offers.size(), offers.size());
  }
}
