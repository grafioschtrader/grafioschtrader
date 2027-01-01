package grafioschtrader.defect;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import grafioschtrader.defect.ConnectorCorrection.NewConnector;
import grafioschtrader.gtnet.PeerListing;
import grafioschtrader.gtnet.model.SecurityStateDatasetV1.FeedUse;

/** Judges the other exchanges a search has found working connectors for. */
final class ListingEvaluation {

  private ListingEvaluation() {
  }

  /**
   * Adds to each option what speaks against it.
   *
   * @param result the result of the search
   * @param ownMic the MIC of the present exchange of the security, may be null
   * @return the options in the order of the search
   */
  static List<ListingOption> evaluate(ConnectorProposalResult result, String ownMic) {
    return result.listings().stream().map(option -> option.withProblem(problemOf(option, result, ownMic))).toList();
  }

  /**
   * The option for an exchange on which connectors were tested. One with deviating prices only explains why the
   * exchange is no solution.
   *
   * @param mic               MIC of the exchange
   * @param name              name of the exchange
   * @param history           the history connectors there, the most suitable one first
   * @param intraday          the intraday connectors there, the most suitable one first
   * @param peers             how other instances carry the security
   * @param deliveringHistory the present history connector when it works and only the intraday one is defective,
   *                          otherwise null. It is kept if it delivers there, and an exchange without an intraday
   *                          connector repairs nothing then
   * @return the option, empty when the exchange is no solution
   */
  static Optional<ListingOption> optionAt(String mic, String name, List<ConnectorOption> history,
      List<ConnectorOption> intraday, List<PeerListing> peers, NewConnector deliveringHistory) {
    ConnectorOption bestIntraday = intraday.stream().filter(option -> option.problem() == null).findFirst()
        .orElse(null);
    List<ConnectorOption> usable = history.stream().filter(option -> option.problem() == null).toList();
    Optional<ConnectorOption> best;
    if (deliveringHistory == null) {
      best = usable.stream().findFirst().or(() -> history.stream()
          .filter(option -> option.problem() == ConnectorOptionProblem.CONNECTOR_DEVIATING).findFirst());
    } else {
      best = bestIntraday == null ? Optional.empty()
          : usable.stream().filter(option -> option.isAddress(deliveringHistory)).findFirst()
              .or(() -> usable.stream().findFirst());
    }
    return best.map(option -> new ListingOption(mic, name, option, bestIntraday,
        PeerFacts.domains(peers, peer -> mic.equals(peer.mic())), null));
  }

  /**
   * Whether an instance loads prices of the security on an exchange, so that the exchange is worth a hint although
   * nothing can be tested there.
   */
  static boolean isTradedAt(PeerListing peer, String mic, LocalDate today) {
    return mic.equals(peer.mic()) && !peer.isEnded(today) && peer.noDataSince() == null
        && peer.workingFeed(FeedUse.HISTORY).isPresent();
  }

  private static ListingProblem problemOf(ListingOption option, ConnectorProposalResult result, String ownMic) {
    if (option.history() == null) {
      return ListingProblem.LISTING_UNKNOWN_EXCHANGE;
    }
    if (option.history().problem() != null) {
      return ListingProblem.LISTING_DEVIATING;
    }
    boolean thirdMic = result.peers().stream().filter(peer -> peer.workingFeed(FeedUse.HISTORY).isPresent())
        .map(PeerListing::mic).filter(Objects::nonNull)
        .anyMatch(mic -> !mic.equals(option.mic()) && !mic.equals(ownMic));
    if (thirdMic) {
      return ListingProblem.LISTING_DIFFERENT_MICS;
    }
    if (!option.history().confirmed()) {
      return ListingProblem.LISTING_UNCONFIRMED;
    }
    if (result.history() == null && !isPresentHistory(option.history(), result.base())) {
      return ListingProblem.LISTING_PRESENT_DELIVERS;
    }
    return result.unanswered().history() + result.unanswered().peers() > 0 ? ListingProblem.LISTING_SEARCH_INCOMPLETE
        : null;
  }

  /** Whether the closing prices already come from this address, so that they show where the security is traded. */
  private static boolean isPresentHistory(ConnectorOption history, SearchBase base) {
    return base != null && history.isAddress(new NewConnector(base.idConnectorHistory(), base.urlHistoryExtend()));
  }
}
