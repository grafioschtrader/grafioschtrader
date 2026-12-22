package grafioschtrader.connector.sector;

import java.util.List;

import grafioschtrader.connector.sector.EquityIssueKey.Listing;
import grafioschtrader.types.CompositionKind;
import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorSleeve;
import grafioschtrader.types.SectorSource;

/**
 * Composition of a GTNet peer after its validation. Unlike the content of a provider it carries GT values and weights
 * that already refer to the whole fund, so neither mappings nor a normalisation apply.
 *
 * @param idGNet                  peer that supplied it
 * @param origin                  source at the peer, null for one this version does not know
 * @param kind                    HOLDINGS or AGGREGATED; the manual distribution of a peer is an aggregate here
 * @param rawWeightSum            sum of the original weights at the peer
 * @param grossWeight             sum of all gross weights
 * @param unidentifiedGrossWeight gross weight of the equities the peer could not name
 * @param weights                 sleeves and sectors; with HOLDINGS the equities are missing and follow from the rest
 * @param positions               equities of a composition with holdings
 * @param bonds                   bond issuers of a composition with holdings
 */
public record PeerContent(Integer idGNet, SectorSource origin, CompositionKind kind, double rawWeightSum,
    double grossWeight, double unidentifiedGrossWeight, List<SleeveWeight> weights, List<Position> positions,
    List<Bond> bonds) implements CompositionContent {

  public PeerContent {
    weights = List.copyOf(weights);
    positions = List.copyOf(positions);
    bonds = List.copyOf(bonds);
  }

  public record SleeveWeight(SectorSleeve sleeve, EconomicSector sector, double weight, double grossWeight) {
  }

  /** Normalised identifiers, at most one of them. A row whose identifier cannot be used has neither. */
  public record Position(String isin, Listing listing, double weight, double grossWeight) {
  }

  public record Bond(String issuerKey, SectorSleeve sleeve, double weight, double grossWeight, Double localWeight,
      Double knownWeight) {
  }
}
