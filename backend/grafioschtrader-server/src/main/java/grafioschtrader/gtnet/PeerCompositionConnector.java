package grafioschtrader.gtnet;

import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import grafiosch.gnet.dataset.GNetDatasetSession;
import grafioschtrader.connector.sector.CompositionAnswer;
import grafioschtrader.connector.sector.IFundCompositionConnector;
import grafioschtrader.entities.Security;
import grafioschtrader.entities.SecuritySectorConfig;
import grafioschtrader.gtnet.model.FundInventoryDatasetV1.Offer;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.SectorSource;

/**
 * One offer of one GTNet peer for one fund, asked like any other source. It lives as long as the load it was obtained
 * in and is therefore no bean.
 */
public final class PeerCompositionConnector implements IFundCompositionConnector {

  private final GTNetFundExchangeService exchange;
  private final GNetDatasetSession session;
  private final Integer idGNet;
  private final Offer offer;

  PeerCompositionConnector(GTNetFundExchangeService exchange, GNetDatasetSession session, Integer idGNet, Offer offer) {
    this.exchange = exchange;
    this.session = session;
    this.idGNet = idGNet;
    this.offer = offer;
  }

  Offer offer() {
    return offer;
  }

  /** @return the effective date the peer offers, null when its source states none */
  public LocalDate asOfDate() {
    return offer.asOfDate();
  }

  @Override
  public SectorSource getSectorSource() {
    return SectorSource.GTNET;
  }

  @Override
  public List<String> getDatasets() {
    return List.of(CompositionKind.HOLDINGS.name().equals(offer.kind()) ? "holdings" : "sectors");
  }

  /** False as soon as the agreement has ended, the peer has refused or the time of the load is used up. */
  @Override
  public boolean isAvailable() {
    return exchange.isSupplier(session, idGNet);
  }

  @Override
  public boolean supports(Security fund, SecuritySectorConfig config) {
    return true;
  }

  @Override
  public CompositionAnswer load(Security fund, SecuritySectorConfig config) {
    return exchange.composition(session, idGNet, fund.getIdSecuritycurrency(), offer);
  }

  @Override
  public Duration getPause() {
    return Duration.ZERO;
  }

  /** The failure of one peer says nothing about the offer of the next one. */
  @Override
  public boolean stopsSource(CompositionAnswer answer) {
    return false;
  }
}
