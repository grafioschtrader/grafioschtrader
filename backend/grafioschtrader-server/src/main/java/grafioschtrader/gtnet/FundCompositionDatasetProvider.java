package grafioschtrader.gtnet;

import java.util.Collections;

import org.springframework.stereotype.Component;

import grafiosch.gnet.dataset.GNetDataset;
import grafiosch.gnet.dataset.GNetDatasetAnswer;
import grafiosch.gnet.dataset.IGNetDatasetProvider;
import grafioschtrader.config.FeatureConfig;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Answer;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Composition;
import grafioschtrader.gtnet.model.FundCompositionDatasetV1.Query;

/**
 * Sends the composition of one public fund. The selection is repeated, so a fund that has become private since the
 * inventory is answered like an unknown one.
 */
@Component
public class FundCompositionDatasetProvider implements IGNetDatasetProvider<Query, Answer> {

  private final FeatureConfig features;
  private final SharedFundCompositions compositions;

  public FundCompositionDatasetProvider(FeatureConfig features, SharedFundCompositions compositions) {
    this.features = features;
    this.compositions = compositions;
  }

  @Override
  public GNetDataset<Query, Answer> dataset() {
    return FundCompositionDatasetV1.DATASET;
  }

  @Override
  public boolean isAvailable() {
    return features.isSector();
  }

  @Override
  public int entryCount(Query query) {
    return 1;
  }

  @Override
  public GNetDatasetAnswer<Answer> answer(Query query) {
    Composition composition = compositions.find(Collections.singletonList(query.isin())).values().stream().findFirst()
        .map(compositions::read).orElse(null);
    return composition == null ? new GNetDatasetAnswer<>(new Answer(null), 0, 0)
        : new GNetDatasetAnswer<>(new Answer(composition), 1, composition.rows());
  }
}
