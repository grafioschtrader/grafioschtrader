package grafioschtrader.dto;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;

import grafioschtrader.entities.SecurityAction;
import grafioschtrader.entities.SecurityActionApplication;
import grafioschtrader.entities.SecurityTransfer;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * DTO returned by the /api/securityaction/tree endpoint. Contains all data needed to render the SecurityAction
 * TreeTable: system-wide ISIN change actions, the current tenant's application status, and the tenant's own security
 * transfers.
 */
@Schema(description = "Combined tree data for security actions and transfers displayed in the SecurityAction TreeTable.")
public class SecurityActionTreeData {

  @Schema(description = "All system-wide security actions ordered by date descending")
  public List<SecurityAction> systemActions;

  @Schema(description = "Map of security action ID to the current tenant's application, for actions the tenant has applied")
  public Map<Integer, SecurityActionApplication> appliedByCurrentTenant;

  @Schema(description = "The current tenant's security transfers ordered by date descending")
  public List<SecurityTransfer> clientTransfers;

  @Schema(description = """
      IDs of the system actions that concern the current tenant: the tenant held the old security when the action took
      effect, has transactions on it after the action date, or has applied the action. A user who is not an
      administrator receives only these actions in systemActions.""")
  public Set<Integer> affectedByCurrentTenant;

  @Schema(description = """
      Actions the current tenant cannot apply yet, by the ID of the action: the date of the earlier action that delivers
      its old security and has to be applied first.""")
  public Map<Integer, LocalDate> earlierActionDates;

  public SecurityActionTreeData() {
  }

  public SecurityActionTreeData(List<SecurityAction> systemActions,
      Map<Integer, SecurityActionApplication> appliedByCurrentTenant, List<SecurityTransfer> clientTransfers,
      Set<Integer> affectedByCurrentTenant, Map<Integer, LocalDate> earlierActionDates) {
    this.systemActions = systemActions;
    this.appliedByCurrentTenant = appliedByCurrentTenant;
    this.clientTransfers = clientTransfers;
    this.affectedByCurrentTenant = affectedByCurrentTenant;
    this.earlierActionDates = earlierActionDates;
  }
}
