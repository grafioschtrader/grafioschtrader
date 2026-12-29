package grafioschtrader.defect;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import grafioschtrader.gtnet.PeerListing;

/**
 * Turns the statements of other instances that a security has no price data any more into options. Such a statement is
 * never the proof: a search of this installation has to have found no source either.
 */
final class NoPriceEvaluation {

  private NoPriceEvaluation() {
  }

  /**
   * Judges the marking of a security whose history connector is defective.
   *
   * @param result             the result of the search
   * @param lastDeliveredPrice the day of the newest price a connector delivered here, null when there was none
   * @param today              the current day
   * @return the options, the latest day first; empty when nobody marks the security or a source delivers prices
   */
  static List<NoPriceOption> evaluate(ConnectorProposalResult result, LocalDate lastDeliveredPrice, LocalDate today) {
    List<PeerListing> peers = result.peers();
    if (peers == null || result.history() == null || !result.listings().isEmpty()
        || peers.stream().anyMatch(peer -> peer.replaced() || peer.isEnded(today)) || result.history().stream()
            .anyMatch(option -> option.problem() != ConnectorOptionProblem.CONNECTOR_OUTDATED)) {
      return List.of();
    }
    List<LocalDate> days = peers.stream().map(PeerListing::noDataSince).filter(Objects::nonNull).distinct()
        .sorted(Comparator.reverseOrder()).toList();
    LocalDate noTradingSince = commonNoTradingSince(peers);
    Optional<LocalDate> latestPrice = Stream
        .of(Stream.ofNullable(lastDeliveredPrice), peers.stream().flatMap(peer -> peer.lastDeliveredPrice().stream()),
            result.history().stream().map(ConnectorOption::lastDate).filter(Objects::nonNull))
        .flatMap(dates -> dates).max(LocalDate::compareTo);
    return days.stream().map(day -> {
      NoPriceProblem problem = null;
      if (latestPrice.filter(price -> price.isAfter(day)).isPresent()) {
        problem = NoPriceProblem.NO_PRICE_LATER_PRICES;
      } else if (days.size() > 1 || lastDeliveredPrice == null
          || lastDeliveredPrice.isBefore(day.minusDays(EndEvaluation.TOLERANCE_DAYS))) {
        problem = NoPriceProblem.NO_PRICE_DIFFERENT_DATES;
      } else if (result.unanswered().history() + result.unanswered().listings() + result.unanswered().peers() > 0) {
        problem = NoPriceProblem.NO_PRICE_SEARCH_INCOMPLETE;
      }
      return new NoPriceOption(day, noTradingSince, PeerFacts.domains(peers, peer -> day.equals(peer.noDataSince())),
          problem);
    }).toList();
  }

  /** The day all instances that have marked the security state as its first without trading, null without one. */
  private static LocalDate commonNoTradingSince(List<PeerListing> peers) {
    Set<LocalDate> days = new HashSet<>();
    peers.stream().filter(peer -> peer.noDataSince() != null || peer.noTradingSince() != null)
        .forEach(peer -> days.add(peer.noTradingSince()));
    return days.size() == 1 ? days.iterator().next() : null;
  }
}
