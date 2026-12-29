package grafioschtrader.defect;

import java.util.List;
import java.util.function.Predicate;

import grafioschtrader.gtnet.PeerListing;

/** Common questions to the statements of other instances about one security. */
final class PeerFacts {

  private PeerFacts() {
  }

  /** The domains of the instances whose statement meets the condition, ordered by name. */
  static List<String> domains(List<PeerListing> peers, Predicate<PeerListing> condition) {
    return peers.stream().filter(condition).map(PeerListing::domain).distinct().sorted().toList();
  }
}
