package grafioschtrader.sector;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;

import grafioschtrader.types.EconomicSector;
import grafioschtrader.types.SectorSource;

/**
 * What the GTNet peers said about one equity issue during a load. The statement of one peer is used as a whole, so that
 * a single reference to the peer describes the origin. It also keeps which peers have answered at all, because only
 * their silence about an issue withdraws what they stated before.
 */
public final class PeerClassification {

  /**
   * The valid row of one peer.
   *
   * @param idGNet    peer that sent it
   * @param sector    mapped sector, null for no sector or for one this version does not know
   * @param sectorKey sector as sent, null for none
   * @param origin    source of the sector at the peer, null when unknown
   * @param asOfDate  date the source states for the sector, null when unknown
   * @param name      name of the issue, null for none
   * @param country   ISO code of the issuer's country, null for none
   */
  public record Statement(Integer idGNet, EconomicSector sector, String sectorKey, SectorSource origin,
      LocalDate asOfDate, String name, String country) {

    private static final int NOTHING = 3;

    private int rank() {
      return sector != null ? 0 : sectorKey != null ? 1 : country != null ? 2 : NOTHING;
    }
  }

  private final Set<Integer> answered = new HashSet<>();
  private Statement best;

  /**
   * Adds the answer of a peer whose batch was delivered and readable. A mapped sector is better than an unknown one,
   * and this is better than a country alone; among equal ones the first peer wins.
   *
   * @param idGNet    peer that answered
   * @param statement its valid row, null when the peer does not know the issue
   */
  public void add(Integer idGNet, Statement statement) {
    answered.add(idGNet);
    if (statement != null && statement.rank() < (best == null ? Statement.NOTHING : best.rank())) {
      best = statement;
    }
  }

  /** @return the best statement, null when no peer has stated a sector or a country */
  public Statement best() {
    return best;
  }

  public boolean hasSector() {
    return best != null && best.sector() != null;
  }

  /** @return true when at least one peer has answered for the issue, even if it does not know it */
  public boolean isAnswered() {
    return !answered.isEmpty();
  }

  /** @return true when this peer has answered for the issue; never for a deleted peer */
  boolean isAnsweredBy(Integer idGNet) {
    return idGNet != null && answered.contains(idGNet);
  }
}
