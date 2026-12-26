package grafioschtrader.defect;

import java.util.List;

/**
 * What a search found for one security, stored as JSON in {@code securitycurrency_connector_proposal.result_json}. A
 * list is null when that connector was not defective at the time of the search.
 *
 * @param history  the history connectors, the most suitable one first
 * @param intraday the intraday connectors, the most suitable one first
 */
record ConnectorProposalResult(List<ConnectorOption> history, List<ConnectorOption> intraday) {

  List<ConnectorOption> of(DefectField field) {
    return field == DefectField.ID_CONNECTOR_HISTORY ? history : intraday;
  }
}
