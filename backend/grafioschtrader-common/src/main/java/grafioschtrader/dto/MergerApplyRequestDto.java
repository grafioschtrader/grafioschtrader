package grafioschtrader.dto;

import java.util.List;

import grafioschtrader.dto.MergerPreviewDto.Decision;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Body of applying a merger. The plan version of the preview the tenant confirmed lets the server refuse the booking
 * when anything that feeds the amounts changed in the meantime.
 *
 * @param planVersion the plan version of the confirmed preview
 * @param decisions   one decision per securities account of the preview
 */
@Schema(description = "Plan version of the confirmed merger preview and one decision per securities account")
public record MergerApplyRequestDto(String planVersion, List<AccountDecision> decisions) {

  /**
   * Decision of the tenant for one securities account of the merger preview.
   *
   * @param idSecurityaccount the securities account
   * @param decision          book the bookings, connect the own ones, or skip the account
   */
  @Schema(description = "Decision for one securities account of the merger preview")
  public record AccountDecision(Integer idSecurityaccount, Decision decision) {
  }
}
