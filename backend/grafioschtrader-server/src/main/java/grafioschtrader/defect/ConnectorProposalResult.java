package grafioschtrader.defect;

import java.util.List;

import grafioschtrader.gtnet.PeerListing;

/**
 * What a search found for one security, stored as JSON in {@code securitycurrency_connector_proposal.result_json}. A
 * list of connectors is null when that connector was not defective at the time of the search.
 *
 * @param history    the history connectors, the most suitable one first
 * @param intraday   the intraday connectors, the most suitable one first
 * @param dividend   the dividend connectors, the most suitable one first
 * @param peers      how other GTNet instances carry the security; null in a result stored before they were asked for it
 * @param listings   other stock exchanges with their connectors, searched when none delivers for the present one. One
 *                   that is not recorded here has no connectors
 * @param unanswered what did not answer
 * @param base       the values of the security the search started from; null for a currency pair and in a result stored
 *                   before they were recorded, which then proposes connectors and ends only
 */
record ConnectorProposalResult(List<ConnectorOption> history, List<ConnectorOption> intraday,
    List<ConnectorOption> dividend, List<PeerListing> peers, List<ListingOption> listings, Unanswered unanswered,
    SearchBase base) {

  /**
   * How many answers are missing. A missing answer never means that there is nothing.
   *
   * @param history  history connectors that failed or did not answer in time for the present stock exchange
   * @param listings the same for the other stock exchanges
   * @param dividend dividend connectors that failed or did not answer in time
   * @param peers    GTNet instances that did not answer
   */
  record Unanswered(int history, int listings, int dividend, int peers) {
    static final Unanswered NONE = new Unanswered(0, 0, 0, 0);
  }

  ConnectorProposalResult {
    listings = listings == null ? List.of() : List.copyOf(listings);
    unanswered = unanswered == null ? Unanswered.NONE : unanswered;
  }

  List<ConnectorOption> of(DefectField field) {
    return switch (field) {
    case ID_CONNECTOR_HISTORY -> history;
    case ID_CONNECTOR_INTRA -> intraday;
    case ID_CONNECTOR_DIVIDEND -> dividend;
    default -> null;
    };
  }
}
