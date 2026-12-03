package grafioschtrader.dto;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Market-value allocation of every target of a spin-off, from the first day on which the parent and all targets have a
 * close and every exchange rate to the parent currency is known.
 *
 * @param priceDate   the common closing-price day, null without one
 * @param parentClose the parent close on that day in the share basis of the ex-date, null without a common day
 * @param targets     one proposal per requested target, in the order of the request
 */
@Schema(description = "Market-value allocation of each spin-off target based on the first common closing-price day")
public record SpinOffAllocationProposalDto(
    @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate priceDate, Double parentClose,
    List<TargetProposal> targets) {

  /**
   * Proposal for one target.
   *
   * @param idSecurityNew      the target security
   * @param childClose         its close on the common day in the share basis of the ex-date, null without one
   * @param fxChildToParent    the exchange rate from the target currency to the parent currency on that day
   * @param proposedAllocation the share of the parent's cost by market value, null without a common day
   */
  public record TargetProposal(Integer idSecurityNew, Double childClose, Double fxChildToParent,
      Double proposedAllocation) {
  }
}
