package grafioschtrader.connector.sector;

import grafioschtrader.connector.fundamental.FundamentalFeedSupport.HttpAnswer;
import grafioschtrader.types.Replication;
import grafioschtrader.types.SectorOutcome;

/** Translates provider failures into attempt outcomes without putting request URLs or credentials in diagnostics. */
final class SectorResponse {
  private SectorResponse() {
  }

  static ClassificationAnswer failure(SectorOutcome outcome, String dataset, String reason, int status) {
    return new ClassificationAnswer(outcome, dataset, null, null, null, null, reason, status);
  }

  static ClassificationAnswer httpFailure(String dataset, HttpAnswer response) {
    return failure(httpOutcome(response.status()), dataset, "HTTP " + response.status(), response.status());
  }

  static CompositionAnswer fundFailure(SectorOutcome outcome, String reason, int status) {
    return new CompositionAnswer(outcome, null, null, null, false, null, null, Replication.UNKNOWN, null, null, reason,
        status);
  }

  static CompositionAnswer fundHttpFailure(int status) {
    return fundFailure(httpOutcome(status), "HTTP " + status, status);
  }

  private static SectorOutcome httpOutcome(int status) {
    return switch (status) {
    case 404 -> SectorOutcome.NOT_FOUND;
    case 401, 403 -> SectorOutcome.REFUSED;
    case 408, 429 -> SectorOutcome.TRANSIENT_FAILURE;
    default -> status >= 500 ? SectorOutcome.TRANSIENT_FAILURE : SectorOutcome.INVALID;
    };
  }
}
