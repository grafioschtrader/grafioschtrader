package grafioschtrader.gtnet;

import java.util.Comparator;
import java.util.List;

import org.springframework.stereotype.Component;

import grafiosch.gnet.dataset.GNetDataset;
import grafiosch.gnet.dataset.GNetDatasetAnswer;
import grafiosch.gnet.dataset.IGNetDatasetProvider;
import grafioschtrader.connector.instrument.generic.ConnectorOfferService;
import grafioschtrader.entities.GenericConnectorDef;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Answer;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Offer;
import grafioschtrader.gtnet.model.GenericConnectorDatasetV1.Query;
import grafioschtrader.repository.GenericConnectorDefJpaRepository;
import grafioschtrader.types.GTNetDefinitionState;

/**
 * Answers peers that ask for the definitions of generic connectors an administrator offers. Whether one may be sent is
 * decided with every query, since a connector can be deactivated or changed after it was offered.
 */
@Component
public class GenericConnectorDatasetProvider implements IGNetDatasetProvider<Query, Answer> {

  private final GenericConnectorDefJpaRepository connectorDefs;
  private final ConnectorOfferService offerService;

  public GenericConnectorDatasetProvider(GenericConnectorDefJpaRepository connectorDefs,
      ConnectorOfferService offerService) {
    this.connectorDefs = connectorDefs;
    this.offerService = offerService;
  }

  @Override
  public GNetDataset<Query, Answer> dataset() {
    return GenericConnectorDatasetV1.DATASET;
  }

  @Override
  public int entryCount(Query query) {
    if (query.shortId() != null && query.afterShortId() != null || isBlank(query.shortId())
        || isBlank(query.afterShortId())) {
      throw new IllegalArgumentException("Either shortId or afterShortId");
    }
    return 1;
  }

  private static boolean isBlank(String text) {
    return text != null && text.isBlank();
  }

  @Override
  public GNetDatasetAnswer<Answer> answer(Query query) {
    // Filtered and ordered here, because the collation of the database orders differently
    List<Offer> offers = connectorDefs.findActivatedByGtNetDefState(GTNetDefinitionState.OFFERED.getValue()).stream()
        .filter(def -> query.shortId() == null || query.shortId().equals(def.getShortId()))
        .filter(def -> query.afterShortId() == null || def.getShortId().compareTo(query.afterShortId()) > 0)
        .sorted(Comparator.comparing(GenericConnectorDef::getShortId)).flatMap(def -> offerService.toOffer(def).stream())
        .limit(GenericConnectorDatasetV1.PAGE_SIZE + 1).toList();
    boolean more = offers.size() > GenericConnectorDatasetV1.PAGE_SIZE;
    List<Offer> page = more ? offers.subList(0, GenericConnectorDatasetV1.PAGE_SIZE) : offers;
    return new GNetDatasetAnswer<>(new Answer(page, more ? page.getLast().connector().shortId() : null),
        page.isEmpty() ? 0 : 1, page.size());
  }
}
