package grafioschtrader.dto;

import java.util.List;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "Outcome of sending the notice about a security traded or held outside its active range")
public class OutsideActiveRangeNoticeResult {

  @Schema(description = "Number of users a message was handed to")
  public final int sentUsers;

  @Schema(description = """
      Names of the clients for which delivery failed; the failure is logged on the server. The other clients were
      notified nevertheless.""")
  public final List<String> failedTenantNames;

  public OutsideActiveRangeNoticeResult(int sentUsers, List<String> failedTenantNames) {
    this.sentUsers = sentUsers;
    this.failedTenantNames = failedTenantNames;
  }
}
