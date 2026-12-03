package grafioschtrader.dto;

import java.util.List;

import grafioschtrader.dto.SpinOffPreviewDto.Decision;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Decision of the tenant for one securities account of the spin-off preview. The decision covers all targets of the
 * account together, because booking only some of them would break the preservation of the parent's cost.
 *
 * @param idSecurityaccount the securities account
 * @param decision          book the legs or skip the account
 * @param withholdings      tax the bank withheld on targets taxed as a distribution, only with {@code BOOK}
 */
@Schema(description = "Decision for one securities account of the spin-off preview with the withheld tax per target")
public record SpinOffDecisionDto(Integer idSecurityaccount, Decision decision, List<Withholding> withholdings) {

  /**
   * Tax withheld on the allotment of one target.
   *
   * @param idSecuritycurrency the target security
   * @param taxAmount          the withheld amount in the currency of the cash account, at least 0
   */
  @Schema(description = "Tax withheld on the allotment of one target, in the currency of the cash account")
  public record Withholding(Integer idSecuritycurrency, Double taxAmount) {
  }
}
