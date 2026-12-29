package grafioschtrader.defect;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

import grafioschtrader.gtnet.PeerListing;
import grafioschtrader.types.DistributionFrequency;

/**
 * Turns the distribution frequencies other instances state for a security with a defective dividend connector into
 * options.
 */
final class FrequencyEvaluation {

  /** A security that has distributed within this time is not proposed as one that distributes nothing. */
  static final int MONTHS_WITHOUT_DISTRIBUTION = 24;

  private FrequencyEvaluation() {
  }

  /**
   * Judges the frequencies.
   *
   * @param result       the result of the search
   * @param present      the present frequency of the security
   * @param lastDividend the newest ex-date stored here, null when there is none
   * @param today        the current day
   * @return one option per frequency that differs from the present one
   */
  static List<FrequencyOption> evaluate(ConnectorProposalResult result, DistributionFrequency present,
      LocalDate lastDividend, LocalDate today) {
    List<PeerListing> peers = result.peers();
    if (peers == null || result.dividend() == null) {
      return List.of();
    }
    LocalDate recent = today.minusMonths(MONTHS_WITHOUT_DISTRIBUTION);
    boolean distributes = lastDividend != null && !lastDividend.isBefore(recent) || result.dividend().stream()
        .map(ConnectorOption::lastDate).filter(Objects::nonNull).anyMatch(date -> !date.isBefore(recent));
    boolean agreed = peers.stream().map(PeerListing::distributionFrequency).filter(Objects::nonNull).distinct()
        .count() == 1;
    boolean answered = result.unanswered().dividend() + result.unanswered().peers() == 0;
    return peers.stream().map(PeerListing::distributionFrequency).filter(Objects::nonNull).distinct().sorted()
        .filter(frequency -> frequency != present && !(frequency == DistributionFrequency.DF_NONE && distributes))
        .map(frequency -> new FrequencyOption(frequency,
            PeerFacts.domains(peers, peer -> peer.distributionFrequency() == frequency),
            frequency == DistributionFrequency.DF_NONE && agreed && answered))
        .toList();
  }
}
