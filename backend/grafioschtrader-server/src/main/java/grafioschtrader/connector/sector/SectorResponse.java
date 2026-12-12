package grafioschtrader.connector.sector;

import grafioschtrader.connector.fundamental.FundamentalFeedSupport.HttpAnswer;
import grafioschtrader.types.SectorOutcome;

/** Translates provider failures into attempt outcomes without putting request URLs or credentials in diagnostics. */
final class SectorResponse {
  private SectorResponse() {
  }

  static ClassificationAnswer failure(SectorOutcome outcome, String dataset, String reason, int status) {
    return new ClassificationAnswer(outcome, dataset, null, null, null, null, reason, status);
  }

  static ClassificationAnswer httpFailure(String dataset, HttpAnswer response) {
    SectorOutcome outcome = switch (response.status()) {
    case 404 -> SectorOutcome.NOT_FOUND;
    case 401, 403 -> SectorOutcome.REFUSED;
    case 408, 429 -> SectorOutcome.TRANSIENT_FAILURE;
    default -> response.status() >= 500 ? SectorOutcome.TRANSIENT_FAILURE : SectorOutcome.INVALID;
    };
    return failure(outcome, dataset, "HTTP " + response.status(), response.status());
  }
}
