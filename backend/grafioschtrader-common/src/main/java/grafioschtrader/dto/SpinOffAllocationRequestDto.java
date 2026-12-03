package grafioschtrader.dto;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonFormat;

import grafiosch.BaseConstants;
import io.swagger.v3.oas.annotations.media.Schema;

/**
 * Request for a market-value allocation of the targets of a spin-off.
 *
 * @param idSecurityOld the parent security
 * @param actionDate    the ex-date
 * @param targets       the saved target securities with their ratios
 */
@Schema(description = "Parent, ex-date and saved targets with ratios for which an allocation is proposed")
public record SpinOffAllocationRequestDto(Integer idSecurityOld,
    @JsonFormat(pattern = BaseConstants.STANDARD_DATE_FORMAT) LocalDate actionDate, List<Target> targets) {

  /**
   * One saved target security with its ratio.
   *
   * @param idSecurityNew the target security
   * @param fromFactor    parent units
   * @param toFactor      target units per fromFactor parent units
   */
  public record Target(Integer idSecurityNew, Integer fromFactor, Integer toFactor) {
  }
}
