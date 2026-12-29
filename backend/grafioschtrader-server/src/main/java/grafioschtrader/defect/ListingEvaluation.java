package grafioschtrader.defect;

import java.util.List;
import java.util.Objects;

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

  private static ListingProblem problemOf(ListingOption option, ConnectorProposalResult result, String ownMic) {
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
    return result.unanswered().history() + result.unanswered().peers() > 0 ? ListingProblem.LISTING_SEARCH_INCOMPLETE
        : null;
  }
}
