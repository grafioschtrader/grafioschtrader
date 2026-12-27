package grafioschtrader.defect;

import java.util.List;

/**
 * What a search found for one security, stored as JSON in {@code securitycurrency_connector_proposal.result_json}. A
 * list of connectors is null when that connector was not defective at the time of the search.
 *
 * @param history  the history connectors, the most suitable one first
 * @param intraday the intraday connectors, the most suitable one first
 * @param dividend the dividend connectors, the most suitable one first
 * @param peers    how other GTNet instances carry the security; null in a result stored before they were asked for it
 */
record ConnectorProposalResult(List<ConnectorOption> history, List<ConnectorOption> intraday,
    List<ConnectorOption> dividend, List<PeerListing> peers) {

  List<ConnectorOption> of(DefectField field) {
    return switch (field) {
    case ID_CONNECTOR_HISTORY -> history;
    case ID_CONNECTOR_INTRA -> intraday;
    case ID_CONNECTOR_DIVIDEND -> dividend;
    default -> null;
    };
  }
}
